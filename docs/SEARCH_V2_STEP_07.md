# SIRH Intelligent — Hybrid Candidate Retrieval, Semantic Similarity, UNION & RRF (STEP 07)

> **Scope**: STEP 07 of the V2 Hybrid Search Architecture.  
> **Components**: FastAPI internal `POST /embed-search-v2` + Spring Boot `ma.sirh.backend.searchv2` (`HybridRetrievalCoordinator`, `HybridDbExecutor`, `SemanticRetrievalRepository`, `SearchEmbeddingV2Client`, `ReciprocalRankFusion`).  
> **Status**: Isolated internal retrieval service; existing public search endpoints, CV extraction, Flyway schema (`V1`–`V9`), local `sirh` DB, and frontend are unchanged. No STEP 08 candidate AI verification is called.

---

## 1. End-to-End Execution Flow (Zero DB Locks During Provider Calls)

```text
  [1] Entry Point 1: planAndRetrieve(query, req) ──► SearchPlanV2Client (/prepare-search-v2, 1 DeepSeek call)
      Entry Point 2: retrieve(plan, req)         ──► 0 planner calls
      Entry Point 3: retrieveWithVectors(...)    ──► 0 planner calls, 0 embedding network calls
                                │
                                ▼
  [2] Validate SearchPlanV2 & HybridRetrievalRequest
        ├── status == needs_clarification ──► CLARIFICATION_REQUIRED (0 SQL, 0 embeddings)
        ├── semantic-only & 0 mandatory hints ──► INCOMPLETE_UNAVAILABLE (0 SQL, 0 embeddings)
        └── extract positive mandatory hints ONLY (g* groups; exclude p* preference hints)
                                │
                                ▼ (STRICTLY OUTSIDE ANY DB TRANSACTION)
  [3] If mandatory hints present:
        SearchEmbeddingV2Client ──► FastAPI POST /embed-search-v2
          • Deduplicates normalized hint texts (reverse map to all originating hint IDs)
          • Prepends Qwen QUERY_INSTRUCTION exactly once per unique text
          • Calls qwen/qwen3-embedding-8b (4,096 dims) in batches of 16
          • Validates model, exact count, unique IDs, order, finite coords, positive L2 norm
                                │
                                ▼
  [4] HybridDbExecutor (@Transactional readOnly = true, isolation = REPEATABLE_READ)
        ├── (A) Step 06 SQL window [1..sqlWindow] + unresolvedOnly bucket (1 SQL query)
        ├── (B) Independent pgvector semantic window [1..semanticWindow] across ALL eligible indexed CVs (1 SQL query)
        ├── (C) Candidate-level UNION + Reciprocal Rank Fusion (default k = 60, pure deterministic)
        └── (D) Single batched Step 06 evidence lookup ONLY for semantic-only hits outside SQL window (<=1 SQL query)
                                │
                                ▼
  [5] HybridRetrievalResult (compact shortlist + coverage + pure withPage(p, s) slicing for STEP 08)
```

---

## 2. Source Eligibility, Independence & Branch Viability Rules

- **Shared eligibility CTEs (`SqlPlanCompiler.buildEligibilityCtesForSemantic`)**: Both SQL and semantic retrieval reuse the exact same STEP 06 eligibility logic (`overall_req_st <> 'C'`) and optional `visibleCandidateIds` access filter (`H31`) **before** assigning ranks or applying windows.
- **Independent populations**: Semantic search scans **all** eligible indexed `cv_passages` (`experience`, `project`, `skills`, `lower(embedding_model) = 'qwen/qwen3-embedding-8b'`, `embedding_dimensions = 4096`, `vector_norm(embedding) > 0`), completely independent of SQL hits, SQL window depth, or `unresolvedOnly`.
- **Hard contradictions only**: A reliable, current, non-conflicting canonical residence mismatch (e.g. approved `rabat` against Marrakech-only) removes the candidate before semantic ranking, allowing the next eligible candidate to fill the window. Missing `cv_fact_sets`, `UNKNOWN` city, stale projections, conflicted residence, or weak skills never block semantic discovery.
- **Per-candidate branch viability**: Each mandatory hint is bound to `(group_id, branch_index)`. If a candidate's branch is `CONTRADICTED` (`ec.rb_g_b_st = 'C'`), hints belonging solely to that branch are ignored for that candidate; shared hint text attached to a viable branch keeps its viable association.
- **Passage collapse & deduplication**: `SELECT DISTINCT ON (cp.candidate_id)` collapses all passages and viable hints to **one** semantic entry per candidate using `max(1.0 - (p.embedding <=> hv.qvec))` with deterministic tie-breakers (`hint_idx ASC, passage_ordinal ASC, passage_id ASC`). Candidates are then ranked by `similarity DESC, candidate_id ASC` before applying `semanticWindow`. Negative cosine values are preserved faithfully without zero clamping or arbitrary cutoffs.
- **Single-source caveat**: Taking the maximum similarity across mandatory hints captures strong semantic relevance for candidate recall; it does **not** prove satisfaction of an AND expression or any structured atom (deferred to STEP 08 verification).

---

## 3. Reciprocal Rank Fusion (RRF), Tie Policy & Pagination

For every candidate in the **UNION** of deduplicated SQL window IDs (`1..sqlWindow`) and semantic window IDs (`1..semanticWindow`):

```text
sqlContribution      = (sqlRank == null)      ? 0.0 : 1.0 / (k + sqlRank)
semanticContribution = (semanticRank == null) ? 0.0 : 1.0 / (k + semanticRank)
rrfScore             = sqlContribution + semanticContribution
```

- Default constant: `k = 60` (configurable `1..10,000`).
- Default windows: `sqlWindow = 100`, `semanticWindow = 100` (configurable `1..1,000`, decoupled from page size `1..100`).
- Deterministic sort: `rrfScore DESC` (full IEEE-754 `double` precision), tie-break `candidateId ASC`.
- Pure pagination: `result.withPage(newPage, newSize)` slices `allFusedItems` in memory with **zero** planner, embedding, or DB calls.
- `unresolvedOnly` (candidates with zero SQL signals and no semantic hit) stays separately discoverable via `result.unresolvedOnly()` and is never given a fabricated SQL rank in RRF.

### Worked Sanitized Ranking Example (`F01` / Acceptance Story)

| Candidate ID | SQL Rank | Semantic Rank | Winning Hint / Passage | RRF Score (`k=60`) | Unresolved Atoms | Fused Position |
|---:|---:|---:|---|---:|---|---:|
| `101` | `1` | `3` | `h2` (`g3[0]`) / passage `#1` | `0.032266458496` (`1/61 + 1/63`) | `r1, r3` | `1` |
| `103` | `3` | `1` | `h2` (`g3[0]`) / passage `#2` | `0.032266458496` (`1/63 + 1/61`) | `r1, r3` | `2` |
| `102` | `2` | `null` | *(no compatible passage)* | `0.016129032258` (`1/62`) | `r1, r3` | `3` |
| `104` | `null` | `2` | `h2` (`g3[0]`) / passage `#1` | `0.016129032258` (`1/62`) | `r1, r2, r3` | `4` |

*(Tie between `101` and `103`, and between `102` and `104`, is broken deterministically by ascending `candidateId`. RRF is a retrieval priority, never a match percentage.)*

---

## 4. Coverage, Source Modes & Failure Semantics

- `SourceMode`: `HYBRID` (both SQL and semantic ran), `SQL_ONLY` (legitimate structured-only query with 0 mandatory hints; 0 embedding calls), `SEMANTIC_ONLY` (all mandatory atoms semantic-only; skips SQL hits), `NONE` (clarification or incomplete-unavailable).
- `CoverageInfo`: Reports `sqlSourceTotal`, `sqlWindowSize`, `sqlWindowReturned`, `sqlTruncated`, `semanticSourceTotal`, `semanticWindowSize`, `semanticWindowReturned`, `semanticTruncated`, `candidatesWithoutCompatiblePassages`, `unionSize`, and `rrfK`. Bounded union size is never labeled as verified matches or full-corpus recall.
- **Fail-closed error handling**: Missing/corrupt embeddings, wrong model, wrong dimension, zero-norm vector, provider 429/5xx/timeout, or DB failure raise controlled `SemanticSearchException` (`502`/`503`/`500`) without silently degrading, falling back to legacy search, or logging query text/vectors/PII.

---

## 5. Measured Performance (`EXPLAIN (ANALYZE, BUFFERS)`)

Isolated PostgreSQL 16 + `pgvector 0.8.7` (`40` synthetic candidates, `120` 4,096-dim passages, `2` mandatory hints, mocked zero-latency vectors):
- **pgvector semantic query**: Planning `5.097 ms` | Execution **`7.263 ms`** (`EXPLAIN (ANALYZE, BUFFERS)`).
- **End-to-end DB snapshot**: `sqlMs = 9 ms`, `semMs = 23 ms`, `fuseMs = 6 ms`, total SQL statements = **`3`** (`1` SQL window + `1` pgvector semantic + `1` batched Step 06 evidence lookup — constant `O(1)`, zero N+1).

---

## 6. Copy-Ready Windows PowerShell Verification & Offline Demo Commands

```powershell
cd C:\Users\LENOVO\Desktop\sirh-intelligent

# 1. Python AI-service tests (120 tests, including POST /embed-search-v2 H14/H23/H24/H25/H34/H36)
Set-Location ai-service
.\.venv\Scripts\python.exe -m unittest discover -s tests -v
Set-Location ..

# 2. Fast offline Java RRF & client unit tests (all 10 numerical F01-F10 + H01/H02/H07/H23/H25/H26/H27/H28/H35/H36)
docker run --rm --dns 8.8.8.8 --dns 1.1.1.1 -v "${PWD}:/repo" -w /repo/backend sirh-backend-check:latest mvn -B test "-Dtest=HybridFusionAndClientUnitTest"

# 3. Full real PostgreSQL 16 + pgvector offline demo & acceptance suite (isolated DB, zero API credits)
$pw = (Get-Content .env | Where-Object { $_ -match '^POSTGRES_PASSWORD=' }) -replace '^POSTGRES_PASSWORD=',''
docker run -d --name sirh-step07-demo-pg --network sirh-intelligent_default -e POSTGRES_DB=sirh_candidates_test -e POSTGRES_USER=sirh -e POSTGRES_PASSWORD=$pw pgvector/pgvector:0.8.7-pg16-trixie
Start-Sleep -Seconds 3

docker run --rm --network sirh-intelligent_default --dns 8.8.8.8 --dns 1.1.1.1 -e CANDIDATE_TEST_DATABASE_URL=jdbc:postgresql://sirh-step07-demo-pg:5432/sirh_candidates_test -v "${PWD}:/repo" -w /repo/backend sirh-backend-check:latest mvn -B test "-Dtest=HybridRetrievalPostgresIntegrationTest"

docker rm -f sirh-step07-demo-pg
```

---

## 7. STEP 08 Handoff Contract

`HybridRetrievalResult` passes forward to STEP 08:
- The validated `SearchPlanV2` (`plan`) and explicit `referenceDate` (`asOf`),
- Ranked `HybridCandidateEntry` shortlist with `position`, `rrfScore`, `sqlRank`, `semanticRank`, `sqlEvidence` (atom states, duration metrics, reason codes), `semanticEvidence` (winning hint, criterion IDs, passage ID/ordinal/section/page_refs, raw cosine), and `unresolvedAtomIds`,
- Separate `unresolvedOnly` bucket and `coverage` metadata.

STEP 08 will load complete CV evidence sections for top shortlisted candidates and run deterministic + selective AI verification without re-running the planner or re-embedding the query.
