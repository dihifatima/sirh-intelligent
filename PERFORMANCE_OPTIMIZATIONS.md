# SIRH Intelligent — Response Time & Performance Optimizations

> **Scope:** Latency analysis and end-to-end optimizations implemented across **FastAPI (`ai-service`)**, **Spring Boot (`backend`)**, **PostgreSQL / `pgvector`**, and **Next.js (`frontend`)** without sacrificing V2 evidence accuracy or determinism.

---

## 1. Root-Cause Diagnosis — Why Searches Originally Took 11s–15s+

Before optimization, a single `POST /api/candidates/search/v2` request executed **4 strictly sequential network stages**, with most latency coming from repeated TLS handshakes, low verification concurrency, and serial Stage 1 HTTP calls:

| Stage | Before Optimization | Primary Bottleneck |
|---|---|---|
| **1. Query Planning** (`POST /prepare-search-v2`) | **2.5s – 5.0s** | Brand-new `httpx.Client()` opened on every call (fresh DNS + TCP + TLS handshake to `openrouter.ai`); no caching on repeat/paginated queries; undated practical-experience clarification retries doubled cost to ~5s. |
| **2. Hint Embeddings** (`POST /embed-search-v2`) | **0.8s – 2.0s** | Brand-new `httpx.Client()` TLS handshake; no caching. |
| **3. Remote Supabase DB** (`eu-west-2`) | **0.6s – 1.8s** | 4–6 sequential SQL queries over internet RTT (~60–120ms each) plus transferring `profile` + `blocks` JSONB. |
| **4. Candidate Verification** (`POST /verify-candidate-v2` × N) | **5.0s – 12.0s+** | **`DEFAULT_MAX_CONCURRENCY = 2`** forced 6–10 candidates into 3–5 sequential DeepSeek waves (~2.5s each); **Stage 1 deterministic checks ran serially** (up to 20 one-by-one HTTP POSTs); every AI verification call created another fresh TLS connection. |
| **Total End-to-End** | **~11s – 15s+** *(up to 20s)* | Dominated by Stage 4 concurrency (`2`) + repeated TLS handshakes + uncached planning/embedding. |

### Before vs. After Architecture Flow

```mermaid
flowchart LR
    subgraph BEFORE["Before (~12–15s+)"]
      B1["Plan (new TLS)<br/>~3.0s"] --> B2["Embed (new TLS)<br/>~1.2s"] --> B3["DB Queries<br/>~1.0s"] --> B4["Stage 1 Serial x20<br/>~0.4s"] --> B5["Stage 2 AI (conc=2, new TLS)<br/>3-5 waves = 7.5-12s"]
    end

    subgraph AFTER["After (~5–7s cold | ~2–4s warm cache)"]
      A1["Plan (pooled TLS / 5m TTL cache)<br/>~2.5s (0ms hit)"] --> A2["Embed (reused TLS / 5m TTL cache)<br/>~0.8s (0ms hit)"] --> A3["DB Snapshot + Batched Load<br/>~0.9s"] --> A4["Stage 1 Parallel (4-6 threads)<br/>~0.08s"] --> A5["Stage 2 AI (conc=6, pooled TLS)<br/>1-2 waves = ~2.5s"]
    end
```

---

## 2. AI Service Optimizations (`ai-service/`)

### 2.1 Shared Keep-Alive HTTP Connection Pool
- **Files:** `ai-service/app/core/llm_client.py`, `ai-service/app/core/embedding_client.py`
- **Problem:** Every call to `openrouter_completion()` and `openrouter_embeddings()` created and tore down a brand-new `httpx.Client()`, paying DNS + TCP + TLS handshake overhead (~200–400ms) on every planner, embedding, and candidate verification call (up to 12 handshakes per search).
- **Fix:** Introduced a single shared, thread-safe pooled client (`get_openrouter_http_client()`) shared across **both** chat completions and embeddings:
  - `max_connections = 32`
  - `max_keepalive_connections = 16`
  - `keepalive_expiry = 60.0s`
  - Automatic test-safe bypass when `httpx.Client` is monkeypatched in unit tests.
- **Impact:** The TLS connection opened by `/prepare-search-v2` is immediately reused by `/embed-search-v2` and all concurrent `/verify-candidate-v2` workers (**saves ~1.5–3.0s per search**).

### 2.2 Thread-Safe In-Memory TTL + LRU Cache for Planning & Embeddings
- **File:** `ai-service/app/api/search_routes.py`
- **What is cached:**
  - `POST /prepare-search-v2` keyed by `(query, clarifications_tuple, force_ready, model)`.
  - `POST /embed-search-v2` keyed by `tuple((hint.id, hint.text))`.
- **Properties:**
  - Bounded LRU (`128` entries), configurable TTL via `SEARCH_V2_CACHE_TTL_SECONDS` (default **`300s` / 5 minutes**, `0` disables).
  - Caches **only successful responses** (never errors) and returns `copy.deepcopy(...)` to guarantee immutability.
  - Logs `cache=hit|miss` + `elapsed_ms` for every request.
- **Impact:** Repeat searches, page refreshes, and identical queries drop planning + embedding latency from **~3.5–5.0s down to `0 ms`**.

### 2.3 LLM Reasoning Disabled + Strict Single-Completion Design
- **Files:** `ai-service/app/core/llm_client.py`, `ai-service/app/search/planning/prompts.py`, `ai-service/app/search/planning/compiler.py`
- **Optimizations:**
  - Explicit `"reasoning": {"enabled": False}`, `"temperature": 0`, `"stream": False`, and `"strict": True` JSON Schema on `deepseek/deepseek-v4.1-flash-1214` — eliminates slow chain-of-thought reasoning latency.
  - Fixed the undated practical-experience clarification failure (e.g. *"avec expérience pratique"* without months/years) in `prompts.py` + deterministic downgrade in `compiler.py`, preventing wasted Attempt 2 corrective retries (~2.5s saved per affected query).
  - Deduplicates identical hint texts before calling Qwen embeddings (`embed_search_hints_v2`) and batches up to 16 texts per OpenRouter embedding request, with bounded exponential backoff + `Retry-After` on `429/502/503/504`.

### 2.4 Zero-LLM Deterministic Fast Paths
- **Deterministic-First Verification (`ai-service/app/search/verification/deterministic.py` & `group_evaluator.py`):**
  - Resolves structured criteria (residence, declared skills, CEFR languages, exact titles, and bounded calendar-month durations) purely in Python with **0 LLM calls**.
  - Three-valued AND/OR short-circuit routing skips OR alternatives once one branch succeeds and skips remaining criteria once a mandatory group is deterministically `not_established`.
- **Zero-LLM LinkedIn V2 Ingestion (`ai-service/app/cv/linkedin_mapper.py`):**
  - Converts Apify LinkedIn JSON straight into `ProfileDraftV2` + Step 03 normalization in Python with **0 DeepSeek calls per profile** (only 1 Qwen embedding call per profile).

---

## 3. Spring Boot Backend Optimizations (`backend/`)

### 3.1 Verification Concurrency Increased (`2` → `6`)
- **File:** `backend/src/main/java/ma/sirh/backend/search/v2/verification/VerificationV2Request.java`
- **Change:** Raised `DEFAULT_MAX_CONCURRENCY` from `2` to **`6`** (within `MAX_CONCURRENCY_LIMIT = 8`), backed by a race-free atomic `PaidCallBudget` and per-request deadline guard.
- **Impact:** When 6 candidates require DeepSeek verification (~2.5s each), execution drops from **3 sequential waves (~7.5s)** to **1 parallel wave (~2.5s)** — **saving 5–8 seconds** on multi-candidate searches.

### 3.2 Parallel Stage 1 Deterministic Pass
- **File:** `backend/src/main/java/ma/sirh/backend/search/v2/verification/VerificationExecutor.java`
- **Problem:** Stage 1 (`allowAi=false`) previously ran a sequential `for` loop sending up to 20 full candidate payloads to FastAPI one-by-one before Stage 2 could begin.
- **Fix:** Dispatches Stage 1 across a bounded thread pool (`Math.min(Math.max(maxConcurrency, 4), entries.size())`) while collecting futures in **exact Step 07 fused rank order**, preserving deterministic ordering and `needsAiQueue` priority.
- **Impact:** Reduces 10–20 sequential localhost HTTP round-trips into 2–3 fast parallel batches.

### 3.3 Zero N+1 Database Queries & Zero Transactions Held Over Network I/O
- **Files:** `HybridDbExecutor.java`, `VerificationEvidenceLoader.java`, `EnrichmentService.java`
- **Optimizations:**
  - All OpenRouter planning and embedding calls execute **strictly outside** any PostgreSQL transaction.
  - SQL filtering and `pgvector` semantic retrieval share a single read-only `REPEATABLE_READ` snapshot (`HybridDbExecutor`).
  - `VerificationEvidenceLoader` fetches all selected candidates' `profile`, `blocks`, and `cv_fact_sets` in **one batched SQL query** (`WHERE c.id = ANY(:ids)`) strictly before calling FastAPI.
  - In `EnrichmentService`, email validation and duplicate checks (`findByProviderProfileId` + `findByPdfSha256`) run **before** calling `POST /ingest-linkedin-v2`, avoiding wasted embedding latency and credits on skipped/duplicate LinkedIn profiles.

### 3.4 Per-Stage Millisecond Telemetry Logs
- **Files:** `HybridRetrievalCoordinator.java`, `VerifiedSearchV2Coordinator.java`, `VerificationExecutor.java`
- **What is logged on every V2 search:**
  ```text
  search_v2_retrieval status=OK planner_ms=2410 embed_ms=890 db_ms=640 (sql_ms=210 semantic_ms=340 fusion_ms=2) union_size=8
  search_v2_verify    status=MATCHED db_evidence_ms=180 stage1_ms=42 stage2_ms=2580 candidates=8 ai_candidates=4 paid_calls=4 concurrency=6 upstream_retrieval_ms=3950
  search_v2_total     status=MATCHED retrieval_ms=3950 verify_total_ms=2805 total_ms=6755
  ```
- Makes every future bottleneck immediately visible down to the exact millisecond per stage.

---

## 4. Frontend Perceived-Performance Optimizations (`frontend/`)

Even an optimized 4–7s AI search or 15–45s PDF/LinkedIn ingestion feels sluggish behind a frozen spinner. We replaced static placeholders with **stage-aware, 60fps GPU-composited loading experiences** (all honoring `prefers-reduced-motion: reduce`):

| Route | Component & Styles | UX Techniques Used |
|---|---|---|
| **`/app/recherche`** | `frontend/src/features/search-api.tsx` + `talents.css` | Instant client-side keyword extraction (`Repérés: Spring Boot · PostgreSQL…` within 150ms), bespoke animated CV-scanner SVG, 4-step live pipeline rail (*Lecture → Exploration → Preuves → Classement*), asymptotic top progress bar, live tabular timer, clickable rotating tips, and staggered scanning skeleton cards. |
| **`/app/enrichir`** | `frontend/src/features/enrichment.tsx` + `import-cv.css` | Bespoke LinkedIn radar-collector SVG, real-state-aware 4-step rail reacting to `QUEUED` / `RUNNING` / `foundProfiles`, live context pills (`Reprise gratuite · 0 $`, `N trouvés`), clickable LinkedIn tips, and live preview cards. |
| **`/app/importer-cv`** | `frontend/src/features/import-cv-api.tsx` + `import-cv.css` | Full-width visual theater: animated PDF sheet with sweeping Docling optical scan beam lighting up sections → flowing conduit (`SHA-256` / `Docling` / `Schéma V2` / `4096-d`) → candidate dossier card assembling step by step, plus 4-step milestone rail and clickable tips. |

---

## 5. Summary of Expected Speedups

| Scenario | Before | After |
|---|---|---|
| **Cold V2 search (6–8 candidates needing AI)** | **12s – 18s** | **~5s – 7s** |
| **Warm V2 search (cached plan + hint embeddings)** | **12s – 18s** | **~2.5s – 4s** |
| **Purely deterministic V2 search (residence / skills / CEFR)** | **5s – 8s** | **~3.5s cold / ~0.8s cached** |
| **LinkedIn Apify profile ingestion (per profile)** | N/A (would have needed LLM) | **0 LLM calls** (1 Qwen embedding batch only) |
| **Duplicate / skipped LinkedIn profiles in replay** | Wasted embed calls | **0 FastAPI / OpenRouter calls** |

---

## 6. Future Scaling Options (When Candidate Volume Grows)

1. **`halfvec(4096)` HNSW Index on `cv_passages`:** Once `cv_passages` grows past ~10,000+ rows, add `CREATE INDEX idx_cv_passages_hnsw ON cv_passages USING hnsw ((embedding::halfvec(4096)) halfvec_cosine_ops);` to keep semantic vector retrieval under ~20ms.
2. **Batch Deterministic Endpoint (`POST /verify-candidates-deterministic-batch`):** If `maxCandidatesToVerify` is increased to 50–100, collapsing Stage 1 into a single HTTP request removes remaining localhost JSON serialization overhead.
3. **Database Co-Location & HikariCP Pool Tuning:** Deploy Spring Boot in the same cloud region as Supabase (`eu-west-2`) to cut DB RTT from ~80ms to <2ms, and cap `spring.datasource.hikari.maximum-pool-size=5` on free-tier PostgreSQL plans.
4. **Streaming Results (SSE):** Stream Stage 1 deterministic matches to `/app/recherche` immediately while Stage 2 AI verifications complete in the background.
