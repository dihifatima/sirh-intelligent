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

`POST /api/cv/jobs` accepts a PDF multipart field named `file` (10 MiB maximum).
For a new PDF it returns HTTP 202 with `jobId` and `alreadyProcessing: false`.
Uploading identical bytes while that job is pending or running returns the same
`jobId` with `alreadyProcessing: true`, without another AI call. Poll
`GET /api/cv/jobs/{jobId}` for
`PENDING`, `RUNNING`, `SUCCEEDED`, or `FAILED`. A successful job includes a
Spring numeric `candidateId` and the extracted profile. Jobs are kept in memory
and do not survive a backend restart.

Spring computes SHA-256 over the original PDF bytes before queuing work. Flyway
V8 stores the hash on the candidate with a unique index. Uploading a PDF that
has already completed returns HTTP 200 with `candidateId` and
`alreadyImported: true`; a failed job can be retried. Earlier candidates have
no stored PDF bytes, so their hash remains null and they cannot be recognized
as duplicates until re-imported. An in-progress job is tracked in the single
Spring process; its deduplication state does not survive a restart.

The backend calls Python `POST /analyze-pdf`. Flyway V7 stores the grounded
profile and source blocks in `cv_analyses` and 4,096-dimensional Qwen3
Embedding 8B passage vectors in `cv_passages`. V5's 768-dimensional local
vectors remain historical and are not compared with the new vectors.
`GET /api/candidates/{id}` includes the CV sections in `analysis`. The old
event and skill lists are retained for historical candidates; the new CV
sections are not converted into invented dated events.

## Verified search

`POST /api/candidates/search/verified` accepts:

```json
{"query":"Java developer with Spring Boot","page":0,"size":20}
```

Spring calls Python to extract requirements and embed the query, calculates
exact cosine similarity over saved passages, then asks Python to verify each
candidate against the complete stored profile. Only candidates satisfying
every mandatory requirement are returned in `content`. `noMatch` is `true`
when none qualify; a query that needs clarification returns
`searchStatus: "needs_clarification"`. Results are paginated after verification.
Cosine similarity is not a match percentage.

The former local-model `/api/candidates/match` and
`/api/candidates/search/semantic` routes return HTTP 410. Frontend clients
using them must move to the verified route. The keyword `/api/candidates/search`
route remains available for historical event/skill data.

The search can make one verification request per stored CV, so latency and
OpenRouter cost grow with collection size. Test API contracts and response
times before importing real CVs. Previously imported candidates lack the new
Docling passages and must be re-imported from their original PDFs to enter
verified search.

## Local tests

The controller tests use mock HTTP responses. Database-backed tests require
a separate PostgreSQL test database with Flyway and pgvector. Set
`CANDIDATE_TEST_DATABASE_URL` and `POSTGRES_PASSWORD`, then run `mvn test` with
Java 21 or later. No test should call OpenRouter.
