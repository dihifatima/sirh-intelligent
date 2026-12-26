# SIRH Spring Boot backend

Java 21, Spring Boot 3.5, PostgreSQL, and pgvector. The backend owns authentication, candidate data, ingestion jobs, and search orchestration. The stateless FastAPI service owns CV extraction, embeddings, search planning, and candidate verification.

## Source layout

All production packages live under [ma.sirh.backend](src/main/java/ma/sirh/backend). Tests follow the same feature boundaries.

| Package | Responsibility |
| --- | --- |
| auth | Counselor login, JWT security, rate limiting |
| candidate | Candidate entity, repository, listing/detail endpoints and read models |
| ingestion | PDF jobs, shared candidate import, fact validation and transactional fact writes |
| enrichment | Apify client, LinkedIn ingestion, run orchestration and run ledger |
| search | Search endpoints and structured keyword matching |
| search.v2.planning | Search plan wire records, plan validation, FastAPI planning client |
| search.v2.retrieval | SQL and duration compilation, semantic retrieval, hybrid ranking and RRF |
| search.v2.verification | Evidence loading, verification execution, budgets and result assembly |
| health | Backend and AI health endpoints |
| config | HTTP client configuration |
| shared | Embedding and V2 fact projection contracts |

### Main workflows

- PDF import: CvJobController → CvJobService → FastAPI /analyze-pdf → CandidateImportService → CvFactPersistenceService → PostgreSQL.
- LinkedIn enrichment: EnrichmentController → EnrichmentService → Apify → LinkedInProfileIngestor → EnrichmentWriter → the shared CandidateImportService.
- V2 search: SearchController → VerifiedSearchV2Coordinator → HybridRetrievalCoordinator → VerificationEvidenceLoader → VerificationExecutor → VerificationResultAssembler.

CriterionSqlCompiler compiles individual structured criteria. DurationSqlCompiler builds experience-duration CTEs, and SqlPlanCompiler assembles the parameterized query. SearchPlanValidator validates the returned plan separately from serialization.

## Run locally

From the repository root, configure the variables listed in [.env.example](../.env.example), then run:

```powershell
docker compose up --build
```

Spring is exposed at http://127.0.0.1:18080. Flyway applies V1 through V10 at startup.

## API

Health and login routes are public. All candidate, CV and enrichment routes require a counselor JWT in the Authorization header.

| Method | Route | Purpose |
| --- | --- | --- |
| GET | /api/health | Backend health |
| GET | /api/ai/health | AI service health |
| POST | /api/auth/login | Counselor authentication |
| POST | /api/cv/jobs | Submit a PDF (up to 10 MiB) |
| GET | /api/cv/jobs/{id} | Poll analysis job |
| GET | /api/candidates | Paginated talent list |
| GET | /api/candidates/{id} | Candidate profile with evidence |
| POST | /api/candidates/search | Structured keyword search |
| POST | /api/candidates/search/v2 | V2 verified hybrid search |
| POST | /api/candidates/search/verified | Alias of V2 search |
| POST | /api/enrichment/runs | Start LinkedIn collection |
| GET | /api/enrichment/runs | Recent runs |
| GET | /api/enrichment/runs/{id} | Run status |
| POST | /api/enrichment/runs/{id}/replay | Replay a saved run |
| POST | /api/enrichment/runs/replay | Replay an existing Apify run ID |

The retired /api/candidates/match and /api/candidates/search/semantic routes return HTTP 410.

### Ingestion

PDF files are validated and deduplicated by SHA-256 before entering a bounded in-memory job queue. Identical pending PDFs reuse a job and completed PDFs reuse the stored candidate. The same transaction stores candidate identity, the full profile, evidence blocks, 4096-dimensional passage embeddings and normalized V2 facts. LinkedIn ingestion also writes source provenance in its enclosing transaction.

For V2 candidates, the detail endpoint exposes extraction metadata, draft evidence and normalized facts under analysis; earlier profiles use the stored legacy profile.

### V2 verified search

```json
{"query":"Java developer with Spring Boot","page":0,"size":20}
```

FastAPI builds a typed search plan and embeds semantic hints. Spring retrieves candidates through normalized SQL facts and pgvector, fuses ranks using RRF, loads evidence in a bounded batch, and verifies candidates against mandatory criteria. The response includes overallStatus, matchedPage, retrievalCoverage, verificationCoverage, telemetry, and the other candidate outcomes. Clarification and provider failures have explicit statuses.

See the [API response reference](../API_RESPONSES_REFERENCE.md) and [V2 verification architecture](../docs/SEARCH_V2_STEP_08.md) for more detail.

## Tests

Use a separate PostgreSQL 16 test database with pgvector enabled. From backend/, set CANDIDATE_TEST_DATABASE_URL and POSTGRES_PASSWORD, then run:

```powershell
mvn test
```

The suite includes controller and security tests, contract tests, PostgreSQL integration tests for CV persistence and V2 SQL/hybrid/verification, and offline enrichment tests. Model and Apify calls are mocked.
