# SIRH Spring Boot backend

Java 21, Spring Boot, PostgreSQL, and pgvector. Spring owns authenticated
candidate APIs and persistence. The Python `ai-service` performs CV analysis
and OpenRouter model calls; Java does not call a model provider.

From the repository root, set `POSTGRES_PASSWORD`, `JWT_SECRET`,
`CONSEILLER_PASSWORD`, and `OPENROUTER_API_KEY` in `.env`, then run:

```powershell
docker compose up --build
```

The existing conseiller login (`POST /api/auth/login`) issues a JWT. Candidate
and CV routes require `Authorization: Bearer <token>`. Health and login routes
are public.

## CV import

Flyway applies V1–V9 from `db/migration`, including on an existing V8 database.
AI V2 is enabled by default. Set `AI_V2_ENABLED=false` to use the legacy import
and search paths. Historical `AI_V2_FLYWAY_LOCATIONS` settings can be removed.

`POST /api/cv/jobs` accepts a PDF multipart field named `file` (10 MiB maximum).
An accepted upload returns HTTP 202 with a `jobId`. Poll `GET /api/cv/jobs/{jobId}`
for `PENDING`, `RUNNING`, `SUCCEEDED`, `NEEDS_REVIEW`, or `FAILED`.
A duplicate PDF reuses an active job or returns the previously indexed candidate.
V2 keeps its job state in `ai_v2.cv_jobs` and releases the PDF when processing ends.

The backend calls Python `POST /v2/analyze-pdf`. A successful import stores the
analysis and passage vectors in `public`, and the structured profile, experience
vectors and normalized entities in the `ai_v2` schema. Sourced skills, career
events and identity proofs are also available via `GET /api/candidates/{id}`.
The V5 `candidate_embeddings` table contains historical 768-dimensional vectors.
New Qwen 4,096-dimensional vectors are stored in `ai_v2` and `cv_passages`.

Existing analyses can be reindexed from their source blocks. Set
`AI_V2_BACKFILL_BATCH` to a small positive number to enable this periodic work.
The default `0` disables backfill. To inspect the job and profile tables, use:

```sql
SELECT id, state, candidate_id, reason FROM ai_v2.cv_jobs ORDER BY created_at DESC LIMIT 10;
SELECT candidate_id, pipeline_version, indexed_at FROM ai_v2.profiles ORDER BY indexed_at DESC LIMIT 10;
```

## Verified search

`POST /api/candidates/search/verified` accepts:

```json
{"query":"Java developer with Spring Boot","page":0,"size":20}
```

V2 uses structured filters, keyword and vector retrieval, and evidence-based
reranking. `AI_V2_HYDE_ENABLED=true` enables the optional hypothesis retrieval.
A matching decision requires evidence for all mandatory criteria and a calibrated
`AI_V2_MATCH_THRESHOLD`. Without a threshold, those profiles are presented for
review. Calibrate with the evaluation data before setting a production threshold.

The legacy route uses passage vectors and verifies each candidate individually.
An unavailable verification places that profile in `excludedCandidates` with
`needs_review`, while other verified matches remain available. Preparation and
retrieval failures still surface as API errors.

The former `/api/candidates/match` and `/api/candidates/search/semantic` routes
return HTTP 410. `/api/candidates/search` remains available for keyword search.

## Local tests

The controller tests use mock HTTP responses. Database-backed tests require
a separate PostgreSQL test database with Flyway and pgvector. Set
`CANDIDATE_TEST_DATABASE_URL` and `POSTGRES_PASSWORD`, then run `mvn test` with
Java 21 or later. Set `AI_V2_TEST_DATABASE_URL` to a separate test database named
`sirh_ai_final` to include the V2 migration, persistence, and search test. No test
should call OpenRouter.
