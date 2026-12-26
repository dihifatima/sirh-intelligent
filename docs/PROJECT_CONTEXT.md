# SIRH Intelligent — Complete Project Context (Backend, ML/AI & Full-Stack Architecture)

> **Project**: SIRH Intelligent — Skills Search & Explainable Candidate–Job Matching  
> **Context**: Collaborative DevOps Project — EMSI 2026–2027  
> **Purpose of this document**: Single-file technical reference detailing the complete system architecture, database schema, Spring Boot backend logic, FastAPI + Docling + OpenRouter ML/AI pipeline, and Next.js BFF integration.

> **Current backend guide:** The Java backend is now organized by feature. See the [backend README](../backend/README.md) for the active V2 package layout and endpoint summary. Earlier implementation-stage details below provide historical context.

---

## 1. System Overview & High-Level Architecture

**SIRH Intelligent** is a three-tier recruitment intelligence platform designed around **evidence-grounded, explainable matching**. Rather than relying on opaque black-box scoring or unverified LLM summaries, the platform enforces a strict separation of responsibilities:

- **PostgreSQL + `pgvector`** stores candidate records, raw Docling layout blocks, structured CV profiles, and 4,096-dimensional dense embeddings per CV passage.
- **FastAPI AI Service (`ai-service/`)** is completely **stateless** (no database). It parses PDFs locally with **Docling**, calls **OpenRouter** for structured classification (`deepseek/deepseek-v4.1-flash-1017`), dense embeddings (`qwen/qwen3-embedding-8b`), query requirement extraction, and per-candidate verification, and applies strict deterministic Python guardrails before returning results.
- **Spring Boot Backend (`backend/`)** is the **system of record and orchestrator**. It manages authentication (JWT + rate limiting), PDF upload validation, SHA-256 deduplication, async CV processing jobs, transactional persistence, pgvector similarity retrieval, verification orchestration, and final ranking/pagination.
- **Next.js Frontend (`frontend/`)** provides the counselor ("Conseiller") and candidate UI plus a **Backend-for-Frontend (BFF)** proxy layer with stateless AES-256-GCM encrypted session cookies and CSRF protection.

### System Topology

```mermaid
flowchart TB
    Browser["Browser (React 19 / Next.js UI)"]
    NextBFF["Next.js 16 BFF / API Routes\n(Port 3000)\nAES-256-GCM Cookie + CSRF Proxy"]
    Spring["Spring Boot 3.5.7 Backend\n(Java 21, Port 18080)\nJWT Auth · Job Queue · Orchestrator"]
    PG[("PostgreSQL 16 + pgvector 0.8.7\n(Port 5434 -> 5432)\nCandidates · JSONB · vector(4096)")]
    FastAPI["FastAPI AI Service\n(Python 3.13, Port 8000)\nStateless CV & Verification Engine"]
    Docling["Docling (Local)\nPDF Layout & Table Parser"]
    OpenRouter["OpenRouter API\nDeepSeek v4.1 Flash (JSON Schema)\nQwen3 Embedding 8B (4096-dim)"]

    Browser -->|"Cookies + X-CSRF-Token"| NextBFF
    NextBFF -->|"Authorization: Bearer JWT"| Spring
    Spring -->|"JDBC / JPA / pgvector <=>"| PG
    Spring -->|"REST (cvRestClient / searchRestClient)"| FastAPI
    FastAPI --> Docling
    FastAPI -->|"HTTPS (OPENROUTER_API_KEY)"| OpenRouter
```

### Runtime Services & Ports (`docker-compose.yml`)

| Service | Tech Stack | Internal Port | Host Port | Key Environment Variables |
|---|---|---|---|---|
| `postgres` | `pgvector/pgvector:0.8.7-pg16-trixie` | `5432` | `127.0.0.1:5434` | `POSTGRES_DB`, `POSTGRES_USER`, `POSTGRES_PASSWORD` |
| `ai-service` | Python 3.13, FastAPI, Uvicorn, Docling | `8000` | `127.0.0.1:8000` | `OPENROUTER_API_KEY` (never exposed to Spring/browser) |
| `backend` | Java 21, Spring Boot 3.5.7, Flyway | `18080` | `18080` | `SPRING_DATASOURCE_*`, `AI_SERVICE_URL`, `JWT_SECRET`, `CONSEILLER_USERNAME`, `CONSEILLER_PASSWORD` |
| `frontend` | Node >=22.13, Next.js 16.4.2, React 19.3 | `3000` | `3000` | `SPRING_BOOT_URL`, `SESSION_SECRET`, `NEXT_ALLOWED_HOSTS`, `NEXT_PUBLIC_CANDIDATES_MODE=api` |

---

## 2. Database Schema & Migrations (PostgreSQL + `pgvector`)

Schema evolution is managed exclusively by **Flyway** (`spring.flyway.enabled=true`, `spring.jpa.hibernate.ddl-auto=validate`) in `backend/src/main/resources/db/migration/`.

### Migration History (`V1` – `V8`)

| Version | File | Purpose |
|---|---|---|
| `V1` | `V1__create_app_metadata.sql` | Creates `app_metadata` table for DB initialization metadata. |
| `V2` | `V2__create_candidates.sql` | Creates core relational tables: `candidates`, `candidate_events`, `candidate_skills`, `candidate_identity_sources` with strict `CHECK` constraints on types, date regexes (`YYYY`, `YYYY-MM`, `YYYY-MM-DD`), and PDF provenance (`evidence`, `source_page`, `source_block`). |
| `V3` | `V3__candidate_job_id.sql` | Adds `job_id UUID` + unique index `uq_candidates_job_id` on `candidates` for import idempotency. |
| `V4` | `V4__enable_vector_extension.sql` | Runs `CREATE EXTENSION IF NOT EXISTS vector;` to enable `pgvector`. |
| `V5` | `V5__candidate_embeddings.sql` | Legacy 768-dim table (`candidate_embeddings`) kept for historical data; never compared against new 4,096-dim vectors. |
| `V6` | `V6__create_conseiller_accounts.sql` | Creates `conseiller_accounts` (`username`, `password_hash`, `enabled`, `created_at`). |
| `V7` | `V7__cv_analysis.sql` | Creates `cv_analyses` (full `profile` & `blocks` JSONB + embedding model metadata) and `cv_passages` (per-passage text, `section`, `page_refs` JSONB, and `embedding vector(4096)`). |
| `V8` | `V8__candidate_pdf_sha256.sql` | Adds `pdf_sha256 VARCHAR(64)` (hex regex check) + partial unique index `uq_candidates_pdf_sha256` (`WHERE pdf_sha256 IS NOT NULL`) for byte-level PDF deduplication. |

### Entity-Relationship Diagram

```mermaid
erDiagram
    candidates ||--o| cv_analyses : "1:0..1 (CASCADE)"
    cv_analyses ||--o{ cv_passages : "1:N (CASCADE)"
    candidates ||--o{ candidate_events : "1:N (legacy/structured)"
    candidates ||--o{ candidate_skills : "1:N (legacy/structured)"
    candidates ||--o{ candidate_identity_sources : "1:N (legacy/structured)"
    candidates ||--o| candidate_embeddings : "1:0..1 (legacy 768d)"

    candidates {
        bigint id PK
        uuid job_id UK
        varchar pdf_sha256 UK
        text full_name
        text email
        text phone
        text city
        timestamptz created_at
    }

    cv_analyses {
        bigint candidate_id PK,FK
        jsonb profile
        jsonb blocks
        text embedding_model
        int embedding_dimensions "CHECK (= 4096)"
        timestamptz created_at
    }

    cv_passages {
        bigint id PK
        bigint candidate_id FK
        int ordinal "UNIQUE(candidate_id, ordinal)"
        text section "experience|project|skills"
        text text
        jsonb page_refs
        vector_4096 embedding
    }

    conseiller_accounts {
        bigint id PK
        varchar username UK
        varchar password_hash
        boolean enabled
        timestamptz created_at
    }
```

---

## 3. Backend Logic (`backend/` — Spring Boot / Java 21)

### 3.1 Security, Authentication & Rate Limiting

#### Security Filter Chain (`SecurityConfig.java`)
- **Stateless REST API**: CSRF disabled, `SessionCreationPolicy.STATELESS`, `server.forward-headers-strategy=none`.
- **Public endpoints** (`permitAll`):
  - `GET /api/health`
  - `GET /api/ai/health`
  - `POST /api/auth/login`
- **Protected endpoints**: Every other endpoint requires a valid Bearer JWT with authority `SCOPE_conseiller`. Unauthorized requests receive `401`; insufficient scope receives `403`.
- **JWT Cryptographic Config**:
  - Algorithm: **HMAC-SHA256 (`HS256`)** via Nimbus (`NimbusJwtEncoder` / `NimbusJwtDecoder`).
  - Secret key: `JWT_SECRET` must be at least **32 UTF-8 bytes**. If `CONSEILLER_USERNAME` is configured, `JWT_SECRET` is strictly required at startup (fails fast otherwise).
  - Strict validation: `JwtIssuerValidator("sirh-backend")` + `JwtTimestampValidator(Duration.ZERO)` (zero clock-skew tolerance).

#### Account Bootstrapping & Login (`ConseillerAuthService.java`)
- Implements `ApplicationRunner`: on startup, if `CONSEILLER_USERNAME` and `CONSEILLER_PASSWORD` are set, validates password length **≥ 12 characters**, then inserts or updates the BCrypt hash in `conseiller_accounts`.
- **Timing-attack mitigation**: Initializes a random `dummyHash` at construction time. During `login(username, password)`:
  - Rejects `null`, usernames > 100 chars, or passwords > 1,024 chars.
  - Queries `SELECT password_hash FROM conseiller_accounts WHERE username = ? AND enabled = true`.
  - Always runs `passwords.matches(suppliedPassword, accounts.size() == 1 ? accounts.getFirst() : dummyHash)` so missing accounts consume comparable BCrypt CPU time.
  - On success, issues a JWT (`issuer="sirh-backend"`, `sub=username`, `scope="conseiller"`, default `exp = now + 3600s`, configurable 60–86,400s).

#### Brute-Force Protection (`LoginRateLimiter.java` & `AuthController.java`)
- Process-local synchronized sliding-window limiter (`maxAttempts=5`, `windowSeconds=300`, `maxEntries=10000`).
- Tracks two independent buckets per attempt:
  1. `ip:<remoteAddr>` — strictly uses `servletRequest.getRemoteAddr()`, **never trusting `X-Forwarded-For`**.
  2. `user:<sha256(lowercase(trimmed_username))>` — avoids storing raw usernames in memory.
- If either bucket hits `maxAttempts`, or if the bounded map capacity (`maxEntries`) would be exceeded (fail-closed protection against memory exhaustion), returns **`429 Too Many Requests`** with `Retry-After` header and `Cache-Control: no-store`.
- On successful login, resets the username bucket (`recordSuccess`) while keeping IP failure state intact.

---

### 3.2 REST API Endpoints

| Method | Path | Auth | Controller | Behavior |
|---|---|---|---|---|
| `GET` | `/api/health` | Public | `HealthController` | Returns `{"status": "UP"}`. |
| `GET` | `/api/ai/health` | Public | `AiHealthController` | Probes FastAPI `GET /health` (3s timeout); returns `UP`/`DOWN` + French status message. |
| `POST` | `/api/auth/login` | Public | `AuthController` | Rate-limited login; returns `{accessToken, tokenType: "Bearer", expiresIn}`. |
| `POST` | `/api/cv/jobs` | `SCOPE_conseiller` | `CvJobController` | Accepts multipart `file` (PDF ≤ 10 MiB). Returns `200` if already imported, `202` with `jobId` if queued/reused, `429` if queue full. |
| `GET` | `/api/cv/jobs/{id}` | `SCOPE_conseiller` | `CvJobController` | Polls job status: `{jobId, status, result, error, candidateId}`. |
| `GET` | `/api/candidates` | `SCOPE_conseiller` | `CandidateController` | Paginated list of `CandidateSummary` (`page >= 0`, `1 <= size <= 100`). |
| `GET` | `/api/candidates/{id}` | `SCOPE_conseiller` | `CandidateController` | Returns full `CandidateProfile` (identity proofs, skills, chronological events, and `cv_analyses.profile` JSONB). |
| `POST` | `/api/candidates/search/verified` | `SCOPE_conseiller` | `CandidateController` | **Primary AI search**: pgvector cosine retrieval + per-candidate evidence verification. |
| `POST` | `/api/candidates/search` | `SCOPE_conseiller` | `CandidateController` | Structured SQL keyword/skill/city search with deterministic rule explanations. |
| `POST` | `/api/candidates/match` | `SCOPE_conseiller` | `CandidateController` | **Deprecated** — returns `410 Gone` directing clients to `/api/candidates/search/verified`. |
| `POST` | `/api/candidates/search/semantic` | `SCOPE_conseiller` | `CandidateController` | **Deprecated** — returns `410 Gone` directing clients to `/api/candidates/search/verified`. |

---

### 3.3 HTTP Client Timeouts (`AiServiceConfig.java`)

Spring Boot configures three distinct `RestClient` beans pointing to `AI_SERVICE_URL`:

1. `aiRestClient`: connect = `3s`, read = `3s` — fast health probes (`AiHealthService`).
2. `cvRestClient`: connect = `3s`, read = `600s` (`AI_SERVICE_CV_TIMEOUT_MS`) — long-running Docling PDF parsing + OpenRouter extraction + embedding (`CvJobService`).
3. `searchRestClient`: connect = `3s`, read = `180s` (`AI_SERVICE_SEARCH_TIMEOUT_MS`) — query requirement extraction + per-candidate verification calls (`VerifiedSearchService`).

---

### 3.4 Async CV Ingestion Pipeline (`CvJobController` → `CvJobService` → `CandidateImportService`)

#### Step 1: Request Validation (`CvJobController.java`)
1. Checks multipart `file.getSize() <= 10 MiB` (and Spring multipart limits `10MB` file / `11MB` request). Returns `413` if exceeded.
2. Enforces `Content-Type == application/pdf` (`415` otherwise).
3. Reads bytes, re-verifies length `<= 10 MiB`, and checks the **PDF magic signature** (`bytes[0..4] == "%PDF-"`). Returns `400` if invalid.

#### Step 2: Deduplication & Bounded Async Queue (`CvJobService.java`)
`submit(byte[] pdf)` is `synchronized` and executes:
1. Computes **SHA-256 hex digest** of the raw uploaded PDF bytes.
2. **Database deduplication**: Checks `candidates.findByPdfSha256(hash)`. If found, returns immediately with `200 OK` `{candidateId, alreadyImported: true}` — **zero AI credits spent**.
3. **In-flight deduplication**: Checks `activeByHash.get(hash)`. If an active (`PENDING`/`RUNNING`) job exists for the same PDF bytes, returns `202 Accepted` `{jobId, alreadyProcessing: true}`.
4. **Bounded memory eviction**: Maintains at most `MAX_STORED_JOBS = 100` jobs in `ConcurrentHashMap<UUID, Job>` ordered by a `ConcurrentLinkedDeque`. Evicts oldest terminal (`SUCCEEDED`/`FAILED`) jobs when full; rejects with `429` if all 100 slots are still active.
5. **Single-worker execution**: Submits to a `ThreadPoolExecutor(1, 1, ..., new ArrayBlockingQueue<>(8))` — processes 1 CV at a time with up to 8 waiting in queue (rejects overflow with `429 Too Many Requests`).
6. **Worker (`process`)**:
   - Marks `job.status = "RUNNING"`.
   - Sends `POST /analyze-pdf` (multipart `file=cv.pdf`) to FastAPI via `cvRestClient`.
   - Calls `CandidateImportService.save(job.id, job.pdfSha256, result)` transactionally.
   - Stores only `result.path("profile")` in `job.result` (deliberately strips the thousands of embedding floats from the polling API response).
   - Marks `job.status = "SUCCEEDED"`, or catches timeout/HTTP/persistence exceptions and maps them to clean French `job.error` messages with `job.status = "FAILED"`.
   - Always removes `(pdfSha256, jobId)` from `activeByHash` in `finally`.

#### Step 3: Strict Validation & Transactional Persistence (`CandidateImportService.java`)
Annotated with `@Transactional`, `save(jobId, pdfSha256, response)` acts as a defensive boundary against malformed AI output:
1. **Idempotency**: If `repository.findByJobId(jobId)` already exists, returns existing `candidateId`.
2. **Contract validation**:
   - Validates `pdfSha256` matches `[0-9a-f]{64}`.
   - Requires `profile` (object with `sections` and `identity_block_ids` arrays), `blocks` (array), and non-empty `passages` (array).
   - Enforces exact embedding contract: `embedding_model == "qwen/qwen3-embedding-8b"` and `embedding_dimensions == 4096`.
   - Validates every Docling block has unique integer `id >= 1`, string `text`, and array `pages`.
   - Verifies every `identity_block_ids` entry points to an existing Docling block ID.
3. **Database writes**:
   - Saves `Candidate` (`jobId`, `pdfSha256`, `fullName`, `email`, `phone`, `city` from `profile.location`).
   - Inserts full `profile` and `blocks` JSONB + embedding metadata into `cv_analyses`.
   - Iterates `passages` (ordered by `ordinal = 0, 1, ...`):
     - Validates `section ∈ {"experience", "project", "skills"}`.
     - Validates every `page_refs` item references a real `block_id` and has a `pages` array.
     - Validates every `embedding` has exactly 4,096 finite numbers and formats as pgvector literal `"[v0,v1,...]"`.
     - Inserts into `cv_passages`.

---

### 3.5 Verified Search Orchestration (`VerifiedSearchService.java`)

`POST /api/candidates/search/verified` implements a **two-stage Retrieval + Evidence Verification pipeline**:

1. **Input Validation**: `query` must be 1–1,500 non-blank characters; `page >= 0`, `1 <= size <= 100`.
2. **Stage A — Query Preparation**: Calls FastAPI `POST /prepare-search` with `{"query": query}`.
   - If `needs_clarification == true`: immediately returns `searchStatus = "needs_clarification"`, `clarification` message, and empty `content`/`excludedCandidates` (does **not** touch PostgreSQL or verify any CVs).
   - Otherwise, validates `embedding_model == "qwen/qwen3-embedding-8b"`, `embedding_dimensions == 4096`, finite 4,096-dim `query_embedding`, unique requirement IDs, valid `importance` (`mandatory` or `preference`), and at least one `mandatory` requirement.
3. **Stage B — Exact pgvector Cosine Retrieval**:
   Executes an exact vector scan across all indexed passages in PostgreSQL:
   ```sql
   SELECT c.id, c.full_name, c.city, a.profile::text AS profile,
          a.blocks::text AS blocks, ranked.similarity
   FROM (SELECT candidate_id,
                MAX(1 - (embedding <=> CAST(? AS vector))) AS similarity
         FROM cv_passages GROUP BY candidate_id) ranked
   JOIN cv_analyses a ON a.candidate_id = ranked.candidate_id
   JOIN candidates c ON c.id = ranked.candidate_id
   WHERE a.embedding_model = ? AND a.embedding_dimensions = 4096
   ORDER BY ranked.similarity DESC, c.id
   ```
   *Note*: `embedding <=> query_vector` is pgvector's cosine distance, so `1 - distance` yields cosine similarity. Taking `MAX(...)` per candidate scores each candidate by their strongest matching passage. **All ready CVs are scanned and verified before pagination** (no approximate top-K cutoff that could hide a valid candidate).
4. **Stage C — Per-Candidate Verification**:
   For each candidate row:
   - Extracts only the Docling blocks whose IDs appear in `profile.identity_block_ids` to send as `identity_blocks`.
   - Calls FastAPI `POST /verify-candidate` with `{requirements, profile, identity_blocks, as_of: LocalDate.now()}`.
   - Strictly validates that `assessments` has one unique verdict per requirement and each `status ∈ {"satisfied", "not_established", "uncertain"}`.
   - **Acceptance & Final Status Rule**:
     - `accepted = true` iff **ALL `mandatory` requirements** have `status == "satisfied"`.
     - `finalStatus`:
       - `"matched"` if `accepted`
       - `"needs_review"` if not accepted, and **no** mandatory requirement is `"not_established"` (i.e., remaining ones are `"uncertain"`)
       - `"partial_match"` if at least one mandatory requirement is `"satisfied"` (and at least one is `"not_established"`)
       - `"not_matched"` if zero mandatory requirements are `"satisfied"` and at least one is `"not_established"`
   - Accepted candidates go into `matched`; all others go into `excludedCandidates` (returned in full for explainability/transparency).
5. **Stage D — Deterministic Ranking & Pagination**:
   Accepted (`matched`) candidates are sorted by:
   1. Number of satisfied `preference` requirements (**descending**)
   2. `semanticSimilarity` (**descending**)
   3. `candidate.id` (**ascending**, deterministic tie-breaker)
   
   Slices `content` for `(page, size)` and returns `searchStatus` (`"matches_found"` or `"no_verified_match"`), `noMatch`, `asOf`, `totalElements`, `totalPages`, `content`, and `excludedCandidates`.

---

### 3.6 Structured SQL Keyword Search (`CandidateSearchService.java`)

`POST /api/candidates/search` offers a non-AI SQL filter over the relational `candidates`, `candidate_skills`, and `candidate_events` tables:
- Tokenizes `query` respecting double-quoted phrases (`"([^"]+)"|(\S+)`).
- Applies case-insensitive exact filters for `city` and each entry in `requiredSkills` (max 30).
- Applies escaped `LIKE` (`!` escape char) across `candidate_skills.name`, `candidate_events.title`, and `candidate_events.description` for every query term (AND semantics).
- Returns paginated `CandidateSearchResult` entries with deterministic French explanation strings (`reasons`).

---

## 4. ML / AI Service Logic (`ai-service/` — Python 3.13 / FastAPI)

The AI service (`ai-service/app/`) implements an **evidence-grounded CV pipeline** adapted from `cv-mvp`. Every LLM output is constrained by **OpenRouter Strict JSON Schema**, validated with **Pydantic v2 (`extra='forbid'`)**, and checked by **deterministic Python rules** to prevent hallucinations, invented facts, or unsupported verdicts.

### 4.1 Models & Inference Configuration (`pipeline.py`)

| Role | Provider & Model | Configuration |
|---|---|---|
| **PDF Layout & Table Extraction** | Local **Docling** (`docling>=2.150.1`) | `do_ocr=False`, `enable_remote_services=False`, `max_num_pages=10`, `max_file_size=20 MiB`. |
| **LLM Classification, Query Parsing & Verification** | OpenRouter: `deepseek/deepseek-v4.1-flash-1017` | `temperature=0`, `stream=False`, `max_tokens=4096`, `reasoning.enabled=False`, `response_format.type="json_schema"` (`strict=True`), `provider.require_parameters=True`. |
| **Dense Embeddings** | OpenRouter: `qwen/qwen3-embedding-8b` | `encoding_format="float"`, **4,096 dimensions**, batch size **16**, L2 unit-normalized (`unit_vector`). |

**Security & Reliability Rules in OpenRouter Client**:
- `trust_env=False`, `follow_redirects=False`, timeout `180s` (connect `20s`), **no automatic network retries** (avoids double-billing or cascading timeouts).
- Never echoes provider error response bodies or CV text into `PipelineError` / HTTP 502 responses (prevents leaking PII or secrets).
- Refusals (`message.refusal`) or `finish_reason == "content_filter"` or `finish_reason == "length"` are treated as hard failures — **a failed provider call is never silently reported as a candidate no-match**.

---

### 4.2 Pipeline 1: PDF Analysis & Indexing (`POST /analyze-pdf`)

Executed inside a `tempfile.TemporaryDirectory` that is automatically deleted after the request completes.

```mermaid
sequenceDiagram
    autonumber
    participant C as Conseiller / Next.js
    participant B as Spring Boot (CvJobService)
    participant AI as FastAPI (/analyze-pdf)
    participant D as Docling (Local)
    participant OR as OpenRouter (DeepSeek + Qwen3)
    participant DB as PostgreSQL + pgvector

    C->>B: POST /api/cv/jobs (PDF multipart)
    B->>B: Validate ≤10MiB, application/pdf, %PDF-
    B->>DB: Check SHA-256 (candidates.pdf_sha256)
    alt Already imported
        B-->>C: 200 OK {candidateId, alreadyImported: true}
    else New PDF
        B-->>C: 202 Accepted {jobId}
        B->>AI: POST /analyze-pdf (async single worker)
        AI->>D: read_pdf() → Layout + Tables → blocks[]
        AI->>OR: DeepSeek: classify blocks → ProfileDraft (up to 2 tries)
        AI->>AI: validate_profile(): verify verbatim identity & disjoint IDs
        AI->>AI: build_passages(): pack experience/project/skills ≤1600 chars
        AI->>OR: Qwen3-Embedding-8B: embed passages (batches of 16)
        AI->>AI: Validate 4096-dim & L2-normalize vectors
        AI-->>B: {profile, blocks, passages+embeddings, model, dims}
        B->>DB: Transactional save (candidates, cv_analyses, cv_passages)
        C->>B: GET /api/cv/jobs/{jobId} (polling)
        B-->>C: 200 OK {status: "SUCCEEDED", candidateId, result: profile}
    end
```

#### Detailed Sub-Steps in `pipeline.py`

1. **HTTP Boundary Validation (`api.py`)**:
   - Checks `content_type == "application/pdf"`, `.pdf` filename suffix, size `<= 10 MiB`, and `b"%PDF-"` within first 1,024 bytes.
2. **PDF Parsing (`read_pdf`)**:
   - Iterates `doc.iterate_items()` from Docling.
   - `TableItem` elements are exported via `item.export_to_markdown(doc=doc)`; text items use `item.text`.
   - Assigns sequential 1-based block IDs (`id`), sorted page numbers (`pages`), and Docling internal pointer (`docling_ref = item.self_ref`).
   - Fails if 0 blocks extracted (e.g., scanned PDF without OCR) or if total extracted characters exceed **24,000 characters** (no silent truncation).
3. **LLM Section Classification (`extract_profile`)**:
   - Prompts `deepseek/deepseek-v4.1-flash-1017` to treat block text as **untrusted data** (prompt-injection defense) and return a strict `ProfileDraft`:
     - `name`, `email`, `phone` (nullable strings copied verbatim from identity blocks)
     - `identity_block_ids`: list of block IDs for contact/header info
     - `sections`: list of `{kind, block_ids}` where `kind ∈ {summary, experience, project, skills, education, languages, other}` (preferring one group per job or project).
   - **Self-Correction Loop**: Up to **2 attempts**. If Pydantic schema validation or `validate_profile` fails on attempt 1, appends the assistant's raw output + validation error message (truncated to 1,200 chars) and asks the model to fix the JSON.
4. **Deterministic Profile Grounding (`validate_profile`)**:
   - Rejects any reference to a nonexistent block ID.
   - Rejects duplicate block assignment (identity and all sections must be strictly disjoint).
   - **Identity Grounding Check**: For `name`, `email`, and `phone`, strips whitespace & casefolds both value and concatenated `identity_block_ids` text. If the value is **not literally present**, sets it to `None` and records a warning.
   - Sorts block IDs within each section, concatenates their original texts (`"\n".join`), and records sorted unique `pages`.
   - Any blocks left unassigned by the LLM are preserved in a trailing `kind="other"` section with a warning (they are never lost, and never embedded).
5. **Passage Chunking (`build_passages`)**:
   - Only embeds `SEARCH_SECTIONS = {'experience', 'project', 'skills'}` (education, summary, languages, identity, and `other` are kept in `cv_analyses.profile` for verification, but do **not** pollute semantic passage retrieval).
   - Packs blocks per section into chunks of at most **`1,600` characters** using `split_text` (breaks on spaces when possible at `>= limit/2`).
   - Preserves exact provenance per passage in `page_refs`: `[{block_id, pages, docling_ref}]`.
   - Fails if zero passages are produced.
6. **Embedding & Normalization (`embed_texts`, `openrouter_embeddings`, `unit_vector`)**:
   - Sends passages in batches of **16** to `qwen/qwen3-embedding-8b`.
   - Validates returned model name (case-insensitive match to `qwen/qwen3-embedding-8b`), exact count, unique in-range `index` fields (restores exact input order), `len(vector) == 4096`, numeric types, finite values, and non-zero L2 norm.
   - Converts every vector to a **unit vector** (`v / hypot(*vector)`) so dot product equals cosine similarity.

---

### 4.3 Pipeline 2: Query Understanding & Embedding (`POST /prepare-search`)

Handled by `extract_requirements(query)` in `verification.py` and `embed_query(query)` in `pipeline.py`.

#### The `Requirement` Schema
Every recruiter query is decomposed into independently verifiable atomic requirements:

| Field | Type / Allowed Values | Meaning |
|---|---|---|
| `id` | `str` | Unique non-empty identifier (e.g., `r1`, `r2`). |
| `source_text` | `str` | Exact substring copied verbatim from the user query. |
| `criterion` | `str` | Human-readable criterion description. |
| `kind` | `capability`, `skill`, `professional_experience`, `duration`, `experience`, `language`, `qualification`, `location` | Semantic category of the requirement. |
| `importance` | `mandatory`, `preference` | Explicit criteria are `mandatory`; only wording like "preferred"/"ideally"/"a plus" makes `preference`. |
| `evidence_scope` | `declared_skill`, `practical_activity`, `professional_work`, `explicit_language`, `credential`, `explicit_location` | Minimum strength of CV evidence required to satisfy the criterion. |
| `minimum_months` | `int \| None` | Minimum duration in months (only for `experience` or legacy `duration`). |
| `applies_to` | `str \| None` | Legacy link from `duration` to another requirement ID. |
| `subject` | `str \| None` | Named technology/activity (for `experience`) or canonical place name (for `location`). |
| `experience_scope` | `professional_only`, `projects_allowed`, `unspecified`, `None` | Controls whether projects/internships count toward an `experience` requirement. |

#### Extraction, Normalization, Retry & Ambiguity Resolution (`extract_requirements`)

1. **LLM Extraction (`QUERY_PROMPT`)**: Instructs the LLM to extract explicit criteria without inventing durations, proficiency levels, qualifications, or employment constraints the recruiter never asked for.
2. **Five Deterministic Post-LLM Normalizers** (run before validation):
   - `_normalize_location_requirements`: Converts location phrases (`from`, `based in`, `à Marrakech`, `originally from`, etc.) mistakenly tagged as skills into `kind="location"`, `evidence_scope="explicit_location"`, and normalizes aliases (e.g., `marrackech` / `marrakesh` → `Marrakech`).
   - `_normalize_subject_fields` & `_ground_subject`: Strips generic filler words (`developer`, `experience`, `years`, `with`, etc.) and verifies the remaining subject terms exist verbatim and contiguously (gap ≤ 32 chars, only connectors `and`/`et`/`with`/`avec`) inside the original query.
   - `_normalize_web_development_role`: Ensures `"web developer"` / `"développeur web"` becomes `kind="capability"`, `evidence_scope="practical_activity"` (an activity verified via implemented web apps/APIs, not a literal technology named `"Web"`).
   - `_normalize_developer_roles`: Unless the query uses explicit skill wording (`skills`, `compétences`, `maîtrise`) without experience/duration words, upgrades developer/engineer roles tagged as `skill` into `capability` + `practical_activity` (so a skills bullet alone cannot satisfy "Java developer").
   - `_normalize_explicit_skill_requests`: Conversely, if the query explicitly asks for skills (`skills`/`compétences`) with no experience or duration words, downgrades `experience` (`minimum_months=None`, `unspecified`) into `skill` + `declared_skill` (where a skills list IS sufficient).
3. **Strict Validation (`_validate_query_draft`)**:
   - Checks unique IDs, exact `source_text in query`, positive `minimum_months`, no dropped duration numbers from the query, valid `applies_to` references, grounded `subject` for `experience` and `location`, and scope-to-kind consistency:
     - `experience` + `professional_only` → `professional_work`; else `practical_activity`.
     - `capability` → `practical_activity`; `professional_experience`/`duration` → `professional_work`; `language` → `explicit_language`; `qualification` → `credential`; `location` → `explicit_location`.
4. **Automatic Single Recheck (`QUERY_RETRY`)**:
   - Triggered if `needs_clarification == True` OR validation failed.
   - If the retry fails validation: preserves `first_valid` if attempt 1 was valid; otherwise returns a graceful French clarification request instead of crashing.
5. **Post-Validation Guardrails (Hallucination & Ambiguity Traps)**:
   - **No invented employment/project scope**: If the LLM set `professional_only` without employment words in the query (`professional`, `employment`, `emploi`, `salarié`, `paid`, etc.), or `projects_allowed` without `project`/`projet`, resets `experience_scope = "unspecified"`.
   - **Duration scope clarification**: If an `experience` requirement has `minimum_months != None` AND `experience_scope == "unspecified"`, sets `needs_clarification = True` asking the recruiter (in French or English matching the query) whether projects should count or only professional employment.
   - **Location `"from <City>"` clarification**: If a `location` requirement starts with `"from"`, sets `needs_clarification = True` asking *"Do you mean currently based in `<City>`, or originally from `<City>`?"* (does not silently equate origin with current residence).
   - **Mandatory check**: If only preferences were extracted, asks for at least one required qualification/activity.
6. **Asymmetric Query Embedding (`embed_query`)**:
   - Only runs when `needs_clarification == False`.
   - Wraps the query with Qwen3's instruction prompt:
     ```text
     Instruct: Given a recruitment search request, retrieve CV passages describing relevant professional experience, projects and technical skills.
     Query: <query>
     ```
   - Embeds via `qwen/qwen3-embedding-8b` into a 4,096-dim unit vector.

---

### 4.4 Pipeline 3: Evidence-Grounded Candidate Verification (`POST /verify-candidate`)

```mermaid
sequenceDiagram
    autonumber
    participant C as Conseiller / Next.js
    participant B as Spring Boot (VerifiedSearchService)
    participant DB as PostgreSQL + pgvector
    participant AI as FastAPI (verification.py)
    participant OR as OpenRouter (DeepSeek + Qwen3)

    C->>B: POST /api/candidates/search/verified {query, page, size}
    B->>AI: POST /prepare-search {query}
    AI->>OR: DeepSeek: extract_requirements() (+ normalizers & retry)
    alt needs_clarification == true
        AI-->>B: {needs_clarification: true, clarification, requirements}
        B-->>C: 200 OK {searchStatus: "needs_clarification"}
    else Ready to search
        AI->>OR: Qwen3-Embedding-8B: embed_query()
        AI-->>B: {requirements, query_embedding[4096]}
        B->>DB: Exact cosine scan: MAX(1 - (embedding <=> query_vec)) per candidate
        DB-->>B: All ready candidates ordered by similarity DESC
        loop For every candidate
            B->>AI: POST /verify-candidate {requirements, profile, identity_blocks, as_of}
            AI->>AI: build_evidence_catalog(full sections + relevant identity blocks)
            AI->>OR: DeepSeek: VERIFY_PROMPT → CandidateDraft (quotes + verdicts)
            AI->>AI: Deterministic Guardrails (literal quotes, scopes, internships, math duration)
            AI-->>B: {assessments[], final_status}
        end
        B->>B: Partition matched vs excluded, sort (prefs DESC, sim DESC, id ASC), paginate
        B-->>C: 200 OK {searchStatus, content[], excludedCandidates[]}
    end
```

#### Step-by-Step Verification Logic (`verify_candidate` in `verification.py`)

1. **Evidence Catalog Construction (`build_evidence_catalog`)**:
   - Builds a dictionary of **complete saved sections** (`s0`, `s1`, …) from `profile['sections']` (never relies on truncated retrieval snippets).
   - Filters `identity_blocks` to only those mentioning a requested `location` place (if any) and adds them as `i<block_id>` with `section="identity"`.
2. **LLM Assessment (`VERIFY_PROMPT` → `CandidateDraft`)**:
   - Feeds `{requirements, evidence: catalog}` to `deepseek/deepseek-v4.1-flash-1017`.
   - Must return exactly one `RequirementVerdict` (`requirement_id`, `status`, `reason`, `evidence: [{evidence_id, quote}]`) for every requirement ID.
3. **Deterministic Python Verification Guardrails** (executed on EVERY assessment):
   - **Rule 1 — Exact Literal Citation Check**: For every cited `EvidenceClaim`, verifies `claim.evidence_id` exists in `catalog` and `claim.quote` is a **non-empty literal substring** of `catalog[evidence_id]['text']`. Any hallucinated ID or paraphrased quote immediately raises `PipelineError` (HTTP 502).
   - **Rule 2 — Location Guardrails (`kind == "location"`)**:
     - Citations must contain the canonical location or known alias AND come exclusively from `identity` or `summary` sections.
     - If the query asks for origin (`originally from`, `born in`, `native of`, `originaire de`), requires an explicit origin phrase (`_explicit_origin_location`).
     - Otherwise: in `summary`, requires an explicit residence/address phrase (`based in`, `living in`, `réside à`, `ville:`, etc.); in `identity`, rejects lines containing institutional words (`university`, `school`, `employer`, `company`, `project`, etc.) unless paired with an explicit residence prefix.
     - If no citations survive filtering → downgrades status to `not_established`.
   - **Rule 3 — Experience & Internship Guardrails (`kind == "experience"`)**:
     - Restricts citations to `section == "experience"` when `experience_scope == "professional_only"`, or `("experience", "project")` otherwise.
     - Verifies the cited section text actually mentions `req.subject` (`_mentions_subject` with boundary-aware regex handling `.` and `-` and `+`/`#` for `C++`/`C#`).
     - **Internship Exclusion**: When `experience_scope == "professional_only"`, strips any citation containing `\b(stagiaire|internship|intern|stage)\b` so internships are never silently counted as full-time professional employment.
     - If no citations remain → downgrades status to `not_established`.
   - **Rule 4 — Evidence Scope Strength Check**:
     - For `practical_activity` or `professional_work`: if marked `satisfied` without at least one `experience` or `project` citation → downgrades to `not_established` (*"A skills list alone does not establish practical activity"*).
     - For `professional_work`: if marked `satisfied` without at least one `experience` citation → downgrades to `not_established` (*"Professional work needs an employment section, not a project"*).
   - **Rule 5 — Deterministic Machine-Counted Duration (`_duration_status` & `_month_ranges`)**:
     - Overrides LLM duration judgment completely whenever `kind == "duration"` or `(kind == "experience" and minimum_months is not None)`.
     - If `scope == "unspecified"` → returns `('uncertain', None)`.
     - Parses only explicit year-month pairs (`YYYY-MM` or `YYYY/MM`, exactly 2 dates per section via `_month_ranges`). Sections without parseable pairs set `missing_dates = True`.
     - Ignores intervals starting after `as_of`; clamps `end` to `as_of` (current year/month).
     - Excludes internships for `professional_only` and verifies `_mentions_subject` for `kind == "experience"`.
     - **Merges overlapping intervals** so concurrent jobs are never double-counted.
     - Computes conservative bounds because day-of-month is unknown:
       - `guaranteed = sum(max(0, end - start - 1))` (complete intervening months)
       - `possible = sum(end - start + 1)` (inclusive boundary months)
     - Decision rule:
       - `guaranteed >= minimum_months` → **`satisfied`** (returns `computed_duration_months = guaranteed`)
       - `missing_dates` OR `possible >= minimum_months` → **`uncertain`**
       - Otherwise → **`not_established`**
   - **Rule 6 — No Evidence, No Satisfaction**: If `status == "satisfied"` with empty `citations`, raises `PipelineError`.
   - **Rule 7 — Legacy Linked Duration Cross-Check**: For `kind == "duration"` with `applies_to != None`, verifies the referenced requirement is `satisfied` AND the dated `experience` job IDs are a subset of the `experience` jobs supporting `applies_to`.
4. **Final Candidate Verdict (`candidate_status`)**:
   - Evaluates only `mandatory` requirements:
     - No mandatory requirements → `needs_review`
     - All `satisfied` → **`matched`**
     - None `not_established` (some `uncertain`) → **`needs_review`**
     - Some `satisfied`, some `not_established` → **`partial_match`**
     - Zero `satisfied`, at least one `not_established` → **`not_matched`**

---

## 5. Frontend & BFF Integration (`frontend/` — Next.js 16 / React 19)

The frontend is a Next.js App Router application (`frontend/src/`) that runs in two modes controlled by `NEXT_PUBLIC_CANDIDATES_MODE`:
- **`api` mode** (production / Docker Compose): Routes all auth, CV import, talent browsing, and verified search requests through Next.js API Route Handlers to Spring Boot (`SPRING_BOOT_URL`).
- **Demo/local mode**: Uses `demo-provider.tsx`, local JSON storage (`storage.ts`), IndexedDB PDF storage (`cv-storage.ts`), and deterministic client-side rule matching (`matching.ts`) for offline demonstration.

### BFF Session & Security Architecture (`backend-session.ts`, `backend-proxy.ts`)
To support stateless serverless deployments (such as **Vercel**), the Next.js BFF stores **no server-side session map**:
1. **Login (`POST /api/auth/login`)**: Proxies credentials to Spring Boot `/api/auth/login`. Upon receiving the Spring JWT, `createSession(token, expiresIn)`:
   - Parses JWT `exp` claim and caps lifetime to `min(expiresIn, 3600, jwt.exp - 5s)`.
   - Generates a random 32-byte base64url `csrf` token.
   - Encrypts `{token, csrf, expiresAt}` using **AES-256-GCM** (key derived via `SHA-256(SESSION_SECRET)`, random 12-byte IV + 16-byte auth tag).
   - Sets two cookies:
     - `sirh_session` (`HttpOnly`, `SameSite=Lax`, `Secure` in prod) — sealed session blob.
     - `sirh_csrf` (readable by JS, `SameSite=Lax`, `Secure` in prod) — CSRF token.
2. **Proxied Requests (`proxyBackend`)**:
   - Validates `Host` header against `NEXT_ALLOWED_HOSTS` (preventing host-header attacks).
   - Decrypts and verifies expiration of `sirh_session`.
   - For mutations (`POST`/`PATCH`/`DELETE`), validates **Same-Origin** (`Origin` == request `Host`) and **constant-time CSRF comparison** (`timingSafeEqual` between `x-csrf-token` header and decrypted `session.csrf`).
   - Attaches `Authorization: Bearer <jwt>` and forwards to Spring Boot with `cache: "no-store"`.
   - Automatically clears session cookies if Spring Boot responds `401` and propagates `Retry-After` on `429`.
   - Client verified search (`verified-search-api.ts`) uses a `200,000ms` timeout to accommodate Spring's `180s` search timeout.

---

## 6. DevOps, CI/CD & Testing

### Git & Branching Workflow (`README.md`)
- `main`: stable release branch (triggers CD deployment).
- `develop`: team integration branch.
- `feature/SCRUM-xx-nom`: feature branches created from `develop`; merged via PR with 1 review.
- Commit prefixes: `feat:`, `fix:`, `chore:`, `docs:`.

### GitHub Actions Workflows (`.github/workflows/`)
- `ci-backend.yml`: Maven compile, unit/integration tests, SonarQube analysis on `backend/**` PRs.
- `ci-frontend.yml`: ESLint, TypeScript typecheck, `tsx --test` test suite, SonarQube on `frontend/**` PRs.
- `ci-ai-service.yml`: Python linting (Ruff), unit tests (`unittest` / `pytest`), SonarQube on `ai-service/**` PRs.
- `cd-deployment.yml`: Builds and pushes Docker images and deploys via Docker Compose on push to `main`.

### Automated Test Coverage
- **AI Service (`ai-service/tests/`)**: `test_api.py`, `test_skill_queries.py`, `test_web_role_verification.py` (mocked OpenRouter/Docling unit tests covering schema validation, normalizers, duration math, and error boundaries).
- **Backend (`backend/src/test/`)**: Spring Boot test + Spring Security test suites.
- **Frontend (`frontend/tests/`)**: 20+ unit & React Testing Library component tests covering auth UI, BFF session/CSRF, CV job polling, verified search presentation, career timeline, and API integration.

---

## 7. Key Architectural Invariants & Known Constraints

1. **Zero Silent Hallucination**: Every extracted identity field, citation quote, location claim, and experience duration is re-verified in Python/Java code against raw Docling source text. Provider or validation failures return explicit `502`/`503` errors — never fake `not_matched` verdicts.
2. **Exact Full-Corpus Verification**: `VerifiedSearchService` intentionally scans and verifies **all** indexed CVs before paginating results so recall is 100% and `excludedCandidates` is complete. As the CV corpus grows (hundreds/thousands of candidates), adding a configurable top-K pre-filter or parallelizing `/verify-candidate` calls will be the main scaling lever.
3. **In-Memory Job Tracking**: `CvJobService` stores up to 100 jobs in JVM memory with a single-threaded worker (`ArrayBlockingQueue(8)`). While imported candidates are persisted safely in PostgreSQL (and deduplicated by `pdf_sha256` and `job_id`), pending/running job statuses do not survive a backend restart.
4. **PDF Limits & OCR**: Uploaded PDFs are capped at **10 MiB**, **10 pages**, and **24,000 extracted characters**. Docling runs with `do_ocr=False` in the HTTP endpoint, so image-only scanned PDFs fail with `"No text found"` until OCR is explicitly enabled.
5. **External AI Data Boundary**: Extracted CV text, contact details, passages, and recruiter queries are transmitted to **OpenRouter** and its underlying model providers (`DeepSeek`, `Qwen`). The `OPENROUTER_API_KEY` remains strictly isolated inside `ai-service`.
