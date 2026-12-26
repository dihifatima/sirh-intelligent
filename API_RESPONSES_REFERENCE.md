# SIRH Intelligent — Complete API Response Reference (Spring Boot & FastAPI)

This document catalogs the exact JSON response structures, status codes, and variant payloads returned by every endpoint in the **Spring Boot backend** (`http://127.0.0.1:18080`) and the **Python FastAPI AI service** (`http://127.0.0.1:8000`), grounded directly in the current codebase.

---

## Endpoint Index

### Spring Boot Backend (`http://127.0.0.1:18080`)

| Method | Path | Auth | Generation | Purpose |
|---|---|---|---|---|
| `GET` | `/api/health` | Public | Core | Backend liveness check |
| `GET` | `/api/ai/health` | Public | Core | FastAPI reachability check |
| `POST` | `/api/auth/login` | Public | Core | Conseiller JWT authentication |
| `POST` | `/api/cv/jobs` | Bearer JWT | **V2 (default)** | Upload PDF CV & enqueue async V2 analysis |
| `GET` | `/api/cv/jobs/{id}` | Bearer JWT | **V2 (default)** | Poll CV ingestion job & return `extraction_v2` directly in `result` |
| `GET` | `/api/candidates` | Bearer JWT | **V2** | Paginated candidate summaries |
| `GET` | `/api/candidates/{id}` | Bearer JWT | **V2 (default)** | Full candidate details + `extraction_v2` directly in `analysis` |
| `POST` | `/api/candidates/search/v2` | Bearer JWT | **V2 (default)** | Full hybrid search (Step 05 + 06 SQL + 07 pgvector + 08 verification) |
| `POST` | `/api/candidates/search/verified` | Bearer JWT | **V2 (default)** | Alias delegating directly to V2 hybrid search (`VerifiedSearchV2Result`) |
| `POST` | `/api/candidates/search` | Bearer JWT | Keyword | Structured keyword search over V9 tables |
| `POST` | `/api/candidates/match` | Bearer JWT | Retired (`410`) | Replaced by verified search |
| `POST` | `/api/candidates/search/semantic` | Bearer JWT | Retired (`410`) | Replaced by verified search |

### Python FastAPI AI Service (`http://127.0.0.1:8000`)

| Method | Path | Generation | Purpose |
|---|---|---|---|
| `GET` | `/health` | Core | AI service liveness check |
| `POST` | `/analyze-pdf` | **V2 (default)** | Docling extraction + DeepSeek V2 profile + Step 03 normalization + Qwen embeddings |
| `POST` | `/prepare-search-v2` | **V2 (Step 05)** | Natural-language recruiter query → validated `SearchPlanV2` |
| `POST` | `/embed-search-v2` | **V2 (Step 07)** | Batch Qwen3 8B 4096-dim unit embeddings for semantic hints |
| `POST` | `/verify-candidate-v2` | **V2 (Step 08)** | Single-candidate deterministic-first + selective DeepSeek verification |
| `POST` | `/prepare-search` | Legacy V1 | Legacy requirement extraction + single query vector |
| `POST` | `/verify-candidate` | Legacy V1 | Legacy single-candidate exhaustive LLM verification |

---

# PART 1 — Spring Boot Backend Endpoints (`18080`)

## 1.1 `GET /api/health`

- **HTTP `200 OK`** (`HealthResponse`):
```json
{
  "status": "UP"
}
```

## 1.2 `GET /api/ai/health`

- **HTTP `200 OK`** when FastAPI is reachable, **`503 Service Unavailable`** otherwise (`AiHealthResponse`):
```json
{
  "status": "UP",
  "detail": "Service IA disponible"
}
```
*(When down: `"status": "DOWN"`, `"detail": "..."`.)*

## 1.3 `POST /api/auth/login`

- **HTTP `200 OK`**:
```json
{
  "accessToken": "<HS256-JWT>",
  "tokenType": "Bearer",
  "expiresIn": 3600
}
```
- **HTTP `401 Unauthorized`**:
```json
{
  "error": "Identifiants invalides"
}
```
- **HTTP `429 Too Many Requests`** (includes `Retry-After` header in seconds):
```json
{
  "error": "Trop de tentatives. Réessayez plus tard."
}
```

---

## 1.4 `POST /api/cv/jobs` (PDF Upload)

Accepts `multipart/form-data` with field `file` (PDF, max 10 MiB).

### Variant A — New PDF accepted or already in-flight (`202 Accepted`)
```json
{
  "jobId": "c1f8a2b0-9e4d-4c2b-8f1a-1234567890ab",
  "alreadyProcessing": false
}
```
*(If an identical PDF SHA-256 is already queued/running, returns the same `jobId` with `"alreadyProcessing": true`.)*

### Variant B — Exact PDF SHA-256 already imported in DB (`200 OK`)
```json
{
  "candidateId": 4,
  "alreadyImported": true
}
```

### Error Responses
- `400 Bad Request`: `{"error": "Signature PDF invalide"}`
- `413 Payload Too Large`: `{"error": "PDF supérieur à 10 Mo"}`
- `415 Unsupported Media Type`: `{"error": "Fichier PDF requis"}`
- `429 Too Many Requests`: `{"error": "File d'attente IA pleine"}` or `{"error": "Stockage temporaire des jobs saturé"}`

---

## 1.5 `GET /api/cv/jobs/{id}` (Poll CV Analysis Job)

Returns `CvJobResponse(jobId, status, result, error, candidateId)`.
> Note: `result` holds `profile` from FastAPI `/analyze-pdf` (embeddings and raw passages are persisted in PostgreSQL and **omitted** from this JSON response).

### Variant A — `PENDING` or `RUNNING` (`200 OK`)
```json
{
  "jobId": "c1f8a2b0-9e4d-4c2b-8f1a-1234567890ab",
  "status": "RUNNING",
  "result": null,
  "error": null,
  "candidateId": null
}
```

### Variant B — `SUCCEEDED` (`200 OK`, returns `extraction_v2` directly in `result`)
```json
{
  "jobId": "c1f8a2b0-9e4d-4c2b-8f1a-1234567890ab",
  "status": "SUCCEEDED",
  "result": {
    "schema_version": "cv_v2.1",
    "model": "deepseek/deepseek-v4.1-flash-1214",
    "draft": { "...ProfileDraftV2 (see Section 2.2)..." },
    "normalized": { "...NormalizedProfileV1 (see Section 2.2)..." }
  },
  "error": null,
  "candidateId": 4
}
```

### Variant C — `FAILED` (`200 OK`)
```json
{
  "jobId": "c1f8a2b0-9e4d-4c2b-8f1a-1234567890ab",
  "status": "FAILED",
  "result": null,
  "error": "Délai d'extraction FastAPI dépassé",
  "candidateId": null
}
```

### Variant D — Unknown Job (`404 Not Found`)
```json
{
  "error": "Job introuvable"
}
```

---

## 1.6 `GET /api/candidates?page=0&size=20`

- **HTTP `200 OK`** (`CandidatePage`):
```json
{
  "content": [
    {
      "id": 4,
      "name": "DIHI FATIMA",
      "city": "Marrakech",
      "eventCount": 5
    }
  ],
  "page": 0,
  "size": 20,
  "totalElements": 2,
  "totalPages": 1
}
```
- **HTTP `400 Bad Request`**: `{"error": "Pagination invalide"}`

---

## 1.7 `GET /api/candidates/{id}`

- **HTTP `200 OK`** (`CandidateProfile`, projected from V9 tables + stored `cv_analyses.profile`):
```json
{
  "id": 4,
  "name": "DIHI FATIMA",
  "email": "example@example.invalid",
  "phone": null,
  "city": "Marrakech",
  "identitySources": [
    {
      "fieldName": "CITY",
      "evidence": "Marrakech",
      "sourcePage": 1,
      "sourceBlock": 2
    }
  ],
  "skills": [
    {
      "name": "Java",
      "evidence": "Java",
      "sourcePage": 1,
      "sourceBlock": 5
    }
  ],
  "events": [
    {
      "type": "EXPERIENCE",
      "title": "Développeuse Java",
      "organization": "ABC",
      "startDate": "2025-04",
      "endDate": "2025-06",
      "description": null,
      "evidence": "Développeuse Java",
      "sourcePage": 1,
      "sourceBlock": 12
    }
  ],
  "analysis": {
    "schema_version": "cv_v2.1",
    "model": "deepseek/deepseek-v4.1-flash-1214",
    "draft": { "..." },
    "normalized": { "..." }
  }
}
```
- **HTTP `404 Not Found`**: Empty body if candidate does not exist.

---

## 1.8 `POST /api/candidates/search/v2` & `POST /api/candidates/search/verified` (V2 Hybrid Search — Default)

Executes **Step 05** (`/prepare-search-v2`) → **Step 06** (PostgreSQL V9 SQL filtering) + **Step 07** (`/embed-search-v2` + `pgvector` cosine similarity + RRF fusion) → **Step 08** (batched evidence load + deterministic rules + selective `/verify-candidate-v2`).

Returns `VerifiedSearchV2Result`. There are **5 possible `overallStatus` outcomes**:

### Variant A — `MATCHES_FOUND` (`200 OK`)
```json
{
  "schemaVersion": "verification.v2",
  "referenceDate": "2026-12-26",
  "overallStatus": "MATCHES_FOUND",
  "plan": { "...SearchPlanV2 (see Section 2.3)..." },
  "clarification": null,
  "diagnosticMessage": null,
  "retrievalCoverage": {
    "sqlSourceTotal": 2,
    "sqlWindowSize": 100,
    "sqlWindowReturned": 2,
    "sqlTruncated": false,
    "semanticSourceTotal": 2,
    "semanticWindowSize": 100,
    "semanticWindowReturned": 2,
    "semanticTruncated": false,
    "candidatesWithoutCompatiblePassages": 0,
    "unionSize": 2,
    "rrfK": 60
  },
  "verificationCoverage": {
    "shortlistSize": 2,
    "selectedForVerification": 2,
    "inspectedCount": 2,
    "fullyEvaluatedCount": 2,
    "deterministicOnlyCount": 0,
    "modelAssistedCount": 2,
    "matchedCount": 1,
    "needsReviewCount": 0,
    "partialMatchCount": 1,
    "notMatchedCount": 0,
    "incompleteCount": 0,
    "failedCount": 0,
    "deferredBudgetCount": 0,
    "staleOrMissingCount": 0,
    "unauthorizedCount": 0,
    "unprocessedCount": 0,
    "verificationComplete": true,
    "preferenceCoverageUniform": true
  },
  "telemetry": {
    "plannerCalls": 1,
    "embeddingBatchCalls": 1,
    "dbEvidenceBatchQueries": 1,
    "pythonVerificationRequests": 4,
    "paidVerificationAttempts": 2,
    "correctionAttempts": 0,
    "timeouts": 0,
    "promptTokens": 1240,
    "completionTokens": 310,
    "totalTokens": 1550,
    "elapsedMs": 4210
  },
  "matchedPage": {
    "items": [
      {
        "candidateId": 4,
        "candidateName": "DIHI FATIMA",
        "candidateCity": "Marrakech",
        "fusedPosition": 1,
        "rrfScore": 0.03278688524590164,
        "sqlRank": 1,
        "semanticRank": 1,
        "retrievedBySql": true,
        "retrievedBySemantic": true,
        "operationalStatus": "completed",
        "finalStatus": "matched",
        "assessmentComplete": true,
        "satisfiedRequiredGroups": 1,
        "totalRequiredGroups": 1,
        "satisfiedPreferenceGroups": 1,
        "assessedPreferenceGroups": 1,
        "totalPreferenceGroups": 1,
        "evidenceTruncated": false,
        "omittedEvidenceIds": [],
        "paidModelAttempts": 1,
        "correctionAttempts": 0,
        "errorCategory": null,
        "errorMessage": null,
        "atomResults": [
          {
            "atom_id": "r1",
            "kind": "role",
            "verdict": "satisfied",
            "decision_method": "model_assisted",
            "reason_code": "model_grounded_satisfied",
            "explanation": "Le candidat documente le développement d'API backend REST avec Spring Boot.",
            "evidence": [
              {
                "evidence_id": "s1",
                "section": "experience",
                "activity_id": "exp_s1",
                "activity_kind": "experience",
                "relationship": "employment",
                "block_ids": [12, 13, 14],
                "pages": [1],
                "draft_pointer": null,
                "quote": "Développement d'une API REST avec Spring Boot"
              }
            ],
            "duration_audit": null,
            "witness_activity_ids": ["exp_s1"]
          },
          {
            "atom_id": "r2",
            "kind": "skill",
            "verdict": "satisfied",
            "decision_method": "deterministic",
            "reason_code": "declared_skill_match",
            "explanation": "Spring Boot est établi par des preuves conformes au périmètre demandé.",
            "evidence": [
              {
                "evidence_id": "s7",
                "section": "skills",
                "activity_id": null,
                "activity_kind": null,
                "relationship": null,
                "block_ids": [33],
                "pages": [1],
                "draft_pointer": "/sections/7/declared_skills/1",
                "quote": "Spring Boot"
              }
            ],
            "duration_audit": null,
            "witness_activity_ids": []
          }
        ],
        "sharedActivityResults": [],
        "requiredGroupResults": [
          {
            "group_id": "g1",
            "preference": false,
            "verdict": "satisfied",
            "complete": true,
            "assessed": true,
            "branches": [
              {
                "branch_index": 0,
                "atom_ids": ["r1", "r2", "r3"],
                "verdict": "satisfied",
                "complete": true,
                "skipped": false
              }
            ]
          }
        ],
        "preferenceGroupResults": [
          {
            "group_id": "p1",
            "preference": true,
            "verdict": "satisfied",
            "complete": true,
            "assessed": true,
            "branches": [
              {
                "branch_index": 0,
                "atom_ids": ["r4"],
                "verdict": "satisfied",
                "complete": true,
                "skipped": false
              }
            ]
          }
        ]
      }
    ],
    "page": 0,
    "size": 20,
    "totalElements": 1,
    "totalPages": 1,
    "hasNext": false,
    "nextPage": null
  },
  "allMatched": [ "...same VerifiedCandidateEntry items as matchedPage before slicing..." ],
  "needsReview": [ "...VerifiedCandidateEntry with finalStatus='needs_review'..." ],
  "partialMatches": [ "...VerifiedCandidateEntry with finalStatus='partial_match'..." ],
  "notMatched": [ "...VerifiedCandidateEntry with finalStatus='not_matched'..." ],
  "incomplete": [ "...VerifiedCandidateEntry with operationalStatus='completed' & finalStatus='incomplete'..." ],
  "operationalIssues": [ "...VerifiedCandidateEntry with operationalStatus in deferred_budget|technical_error|stale_revision|not_found|unauthorized and finalStatus=null..." ],
  "unprocessedCandidateIds": [ "...shortlist candidate IDs beyond maxCandidatesToVerify..." ]
}
```

### Variant B — `NO_VERIFIED_MATCH_IN_WINDOW` (`200 OK`)
Same structure as Variant A, with `"overallStatus": "NO_VERIFIED_MATCH_IN_WINDOW"`, empty `matchedPage.items` / `allMatched`, and non-matching / uncertain / failed candidates placed in `needsReview`, `partialMatches`, `notMatched`, `incomplete`, or `operationalIssues`. Check `retrievalCoverage.sqlTruncated` and `retrievalCoverage.semanticTruncated` — never interpret this as corpus-wide exclusion when truncated.

### Variant C — `CLARIFICATION_REQUIRED` (`200 OK`)
Zero DB reads, zero embeddings, zero verification calls:
```json
{
  "schemaVersion": "verification.v2",
  "referenceDate": "2026-12-26",
  "overallStatus": "CLARIFICATION_REQUIRED",
  "plan": { "...SearchPlanV2 with status='needs_clarification'..." },
  "clarification": {
    "reason_code": "ambiguous_experience_scope",
    "question": "Pour « 2 ans de Java », souhaitez-vous uniquement une expérience salariée, ou les stages et projets comptent-ils aussi ?",
    "options": [
      "Expérience salariée uniquement",
      "Expérience salariée et stages",
      "Expérience salariée et projets"
    ]
  },
  "diagnosticMessage": null,
  "retrievalCoverage": { "...all zeros..." },
  "verificationCoverage": { "...all zeros, verificationComplete=true..." },
  "telemetry": { "plannerCalls": 1, "embeddingBatchCalls": 0, "...rest 0..." },
  "matchedPage": { "items": [], "page": 0, "size": 20, "totalElements": 0, "totalPages": 0, "hasNext": false, "nextPage": null },
  "allMatched": [],
  "needsReview": [],
  "partialMatches": [],
  "notMatched": [],
  "incomplete": [],
  "operationalIssues": [],
  "unprocessedCandidateIds": []
}
```

### Variant D — `RETRIEVAL_UNAVAILABLE` (`200 OK`)
Returned when the plan is purely semantic with no usable mandatory `semantic_hints` (so retrieval cannot run). Includes non-null `diagnosticMessage`.

### Variant E — `EMPTY_SHORTLIST` (`200 OK`)
Returned when Step 06 SQL and Step 07 `pgvector` both find 0 eligible candidates (`unionSize: 0`).

### Error Responses
- `400 Bad Request`: `{"error": "Question requise (1 à 1500 caractères)"}` (or invalid budget/pagination bounds)
- `401 Unauthorized`: missing/invalid JWT
- `502 Bad Gateway`: `{"error": "La préparation IA V2 de la recherche a échoué"}` or embedding error
- `503 Service Unavailable`: `{"error": "Service d'analyse CV indisponible"}`

---

## 1.9 Historical V1 Search Responses

The verified search route now uses the V2 contract in section 1.8. This historical response is no longer served.

### Variant A — `matches_found` or `no_verified_match` (`200 OK`)
```json
{
  "query": "Java developer with Spring Boot",
  "requirements": [
    {
      "id": "r1",
      "source_text": "Java developer",
      "criterion": "Java development experience",
      "kind": "experience",
      "importance": "mandatory",
      "evidence_scope": "practical_activity",
      "minimum_months": null,
      "applies_to": null,
      "subject": "Java",
      "experience_scope": "unspecified"
    }
  ],
  "page": 0,
  "size": 20,
  "searchStatus": "matches_found",
  "clarification": null,
  "noMatch": false,
  "asOf": "2026-12-26",
  "totalElements": 1,
  "totalPages": 1,
  "content": [
    {
      "id": 4,
      "name": "DIHI FATIMA",
      "city": "Marrakech",
      "semanticSimilarity": 0.7812,
      "requirements": [
        {
          "requirement_id": "r1",
          "status": "satisfied",
          "reason": "...",
          "supporting_passages": [
            {
              "evidence_id": "s1",
              "quote": "...",
              "section": "experience",
              "text": "...",
              "page_refs": [{ "block_ids": [12], "pages": [1] }]
            }
          ],
          "computed_duration_months": null
        }
      ],
      "finalStatus": "matched"
    }
  ],
  "excludedCandidates": []
}
```

### Variant B — `needs_clarification` (`200 OK`)
```json
{
  "query": "2 years Java",
  "requirements": [ "..." ],
  "page": 0,
  "size": 20,
  "searchStatus": "needs_clarification",
  "clarification": "Should projects count toward \"2 years Java\", or only professional employment?",
  "noMatch": null,
  "totalElements": 0,
  "totalPages": 0,
  "content": [],
  "excludedCandidates": []
}
```

---

## 1.10 `POST /api/candidates/search` (Keyword Search)

- **HTTP `200 OK`** (`CandidateSearchPage`):
```json
{
  "content": [
    {
      "id": 4,
      "name": "DIHI FATIMA",
      "city": "Marrakech",
      "matchingSkills": ["Java", "Spring Boot"],
      "explanations": ["Compétence trouvée : Java"]
    }
  ],
  "page": 0,
  "size": 20,
  "totalElements": 1,
  "totalPages": 1
}
```

## 1.11 Retired Endpoints (`410 Gone`)
- `POST /api/candidates/match` → `410`: `{"error": "Utilisez /api/candidates/search/verified"}`
- `POST /api/candidates/search/semantic` → `410`: `{"error": "Utilisez /api/candidates/search/verified"}`

---

# PART 2 — Python FastAPI AI Service Endpoints (`8000`)

## 2.1 `GET /health`

- **HTTP `200 OK`**:
```json
{
  "status": "UP"
}
```

---

## 2.2 `POST /analyze-pdf`

Accepts `multipart/form-data` with field `file` (PDF, max 10 MiB).

- **HTTP `200 OK`** (V2 mode: `CV_EXTRACTION_VERSION=v2`):
```json
{
  "profile": {
    "name": "Salma Exemple",
    "email": "salma@example.invalid",
    "phone": null,
    "location": "Marrakech",
    "identity_block_ids": [1, 2, 3],
    "sections": [
      {
        "kind": "experience",
        "block_ids": [4, 5, 6],
        "text": "ABC — Casablanca — Stage — Développeuse Java\nJuin 2025 – Septembre 2025\n...",
        "pages": [1]
      }
    ],
    "warnings": [
      "1 unclassified blocks preserved as other; not embedded."
    ],
    "extraction_v2": {
      "schema_version": "cv_v2.1",
      "model": "deepseek/deepseek-v4.1-flash-1214",
      "draft": {
        "name": { "text": "Salma Exemple", "block_id": 1 },
        "email": { "text": "salma@example.invalid", "block_id": 3 },
        "phone": null,
        "residence_city": { "text": "Marrakech", "block_id": 2 },
        "residence_country": { "text": "Maroc", "block_id": 2 },
        "declared_titles": [
          { "text": "Développeuse Full Stack", "block_id": 2 }
        ],
        "identity_block_ids": [1, 2, 3],
        "sections": [
          {
            "kind": "experience",
            "block_ids": [4, 5, 6],
            "experience": {
              "company": { "text": "ABC", "block_id": 4 },
              "position": { "text": "Développeuse Java", "block_id": 4 },
              "employment_type_raw": { "text": "Stage", "block_id": 4 },
              "work_city": { "text": "Casablanca", "block_id": 4 },
              "start_raw": { "text": "Juin 2025", "block_id": 5 },
              "end_raw": { "text": "Septembre 2025", "block_id": 5 },
              "technologies": [
                { "text": "Spring Boot", "block_id": 6 },
                { "text": "PostgreSQL", "block_id": 6 }
              ],
              "responsibilities": [
                { "text": "Développement d'une API REST", "block_id": 6 }
              ]
            },
            "project": null,
            "declared_skills": [],
            "languages": [],
            "education": [],
            "certifications": []
          }
        ]
      },
      "normalized": {
        "version": "1",
        "rules_version": "1",
        "residence": {
          "city_key": "marrakech",
          "city_display": "Marrakech",
          "city_ref": { "json_pointer": "/residence_city", "block_id": 2 },
          "country_key": "MA",
          "country_display": "Maroc",
          "country_ref": { "json_pointer": "/residence_country", "block_id": 2 }
        },
        "titles": [
          {
            "id": "title_0",
            "normalized_text": "développeur full stack",
            "role_family": "fullstack",
            "evidence_ref": { "json_pointer": "/declared_titles/0", "block_id": 2 },
            "derived_signals": [
              {
                "signal": "backend_compatible",
                "rule_id": "role_fullstack_to_backend_v1",
                "assertion_level": "retrieval_signal_only",
                "supporting_refs": [{ "json_pointer": "/declared_titles/0", "block_id": 2 }]
              }
            ]
          }
        ],
        "experiences": [
          {
            "id": "exp_s0",
            "section_index": 0,
            "relationship": "internship",
            "contract_type": null,
            "work_schedule": null,
            "company_ref": { "json_pointer": "/sections/0/experience/company", "block_id": 4 },
            "position_ref": { "json_pointer": "/sections/0/experience/position", "block_id": 4 },
            "employment_type_ref": { "json_pointer": "/sections/0/experience/employment_type_raw", "block_id": 4 },
            "work_city_key": "casablanca",
            "work_city_display": "Casablanca",
            "work_city_ref": { "json_pointer": "/sections/0/experience/work_city", "block_id": 4 },
            "date_range": {
              "status": "bounded",
              "start": { "state": "exact", "value": "2025-06", "precision": "month", "evidence_ref": { "json_pointer": "/sections/0/experience/start_raw", "block_id": 5 } },
              "end": { "state": "exact", "value": "2025-09", "precision": "month", "evidence_ref": { "json_pointer": "/sections/0/experience/end_raw", "block_id": 5 } },
              "issue_codes": []
            },
            "skill_keys": ["postgresql", "spring_boot"],
            "skill_refs": [ "..." ],
            "responsibility_refs": [ "..." ]
          }
        ],
        "projects": [
          {
            "id": "proj_s1",
            "section_index": 1,
            "category": "academic",
            "name_ref": { "json_pointer": "/sections/1/project/name", "block_id": 7 },
            "project_type_ref": { "json_pointer": "/sections/1/project/project_type_raw", "block_id": 7 },
            "date_range": { "status": "incomplete", "start": { "state": "unknown", "value": null, "precision": null, "evidence_ref": null }, "end": { "state": "unknown", "value": null, "precision": null, "evidence_ref": null }, "issue_codes": ["missing_start_date", "missing_end_date"] },
            "skill_keys": ["java", "react"],
            "skill_refs": [ "..." ],
            "activity_refs": [ "..." ]
          }
        ],
        "skills": [
          {
            "canonical_key": "spring_boot",
            "display_name": "Spring Boot",
            "known_alias": true,
            "declared": false,
            "contexts": ["internship"],
            "activity_ids": ["exp_s0"],
            "needs_review": false,
            "occurrences": [
              {
                "context": "internship",
                "activity_id": "exp_s0",
                "evidence_ref": { "json_pointer": "/sections/0/experience/technologies/0", "block_id": 6 },
                "needs_review": false,
                "claim_flag": null
              }
            ]
          }
        ],
        "languages": [
          {
            "code": "fr",
            "display_name": "Français",
            "known_code": true,
            "cefr_levels": [],
            "descriptive_levels": ["Courant"],
            "has_conflict": false,
            "occurrences": [
              {
                "id": "lang_s3_0",
                "cefr_level": null,
                "descriptive_level": "Courant",
                "name_ref": { "json_pointer": "/sections/3/languages/0/name", "block_id": 10 },
                "level_ref": { "json_pointer": "/sections/3/languages/0/level_raw", "block_id": 10 }
              }
            ]
          }
        ],
        "education": [
          {
            "id": "edu_s4_0",
            "section_index": 4,
            "qualification_label": null,
            "qualification_ref": { "json_pointer": "/sections/4/education/0/qualification", "block_id": 11 },
            "institution_ref": { "json_pointer": "/sections/4/education/0/institution", "block_id": 11 },
            "dates_ref": { "json_pointer": "/sections/4/education/0/dates_raw", "block_id": 11 }
          }
        ],
        "certifications": [],
        "issues": []
      }
    }
  },
  "blocks": [
    {
      "id": 1,
      "text": "Salma Exemple",
      "pages": [1],
      "docling_ref": "#/texts/0"
    }
  ],
  "passages": [
    {
      "section": "experience",
      "text": "ABC — Casablanca — Stage — Développeuse Java\n...",
      "page_refs": [
        { "block_id": 4, "pages": [1], "docling_ref": "#/texts/3" }
      ],
      "embedding": [0.0123, -0.0456, "...4096 floats (L2 unit vector)..."]
    }
  ],
  "embedding_model": "qwen/qwen3-embedding-8b",
  "embedding_dimensions": 4096
}
```
- **Error responses:** `413` (PDF > 10 MiB), `415` (not PDF), `422` (invalid `%PDF-` header), `500` (invalid `CV_EXTRACTION_VERSION` / `CV_V2_*` config), `502` (validation or OpenRouter error).

---

## 2.3 `POST /prepare-search-v2` (Step 05 Query Planning)

Request: `{"query": "..."}` (1–1500 non-blank characters).

### Variant A — `status: "ready"` (`200 OK`, `SearchPlanV2`)
```json
{
  "schema_version": "search_plan.v2",
  "planner_model": "deepseek/deepseek-v4.1-flash-1214",
  "prompt_version": "2026-12-25.v1",
  "normalization_rules_version": "1",
  "query_language": "fr",
  "original_query": "Je cherche un développeur backend basé à Marrakech, avec au moins deux ans d'expérience salariée en Java ou en Kotlin. Français B2 minimum. Docker serait un plus.",
  "status": "ready",
  "clarification": null,
  "required_groups": [
    { "id": "g1", "any_of": [{ "all_of": ["r1"] }] },
    { "id": "g2", "any_of": [{ "all_of": ["r2"] }] },
    { "id": "g3", "any_of": [{ "all_of": ["r3"] }, { "all_of": ["r4"] }] },
    { "id": "g4", "any_of": [{ "all_of": ["r5"] }] }
  ],
  "preference_groups": [
    { "id": "p1", "any_of": [{ "all_of": ["r6"] }] }
  ],
  "atoms": [
    {
      "id": "r1",
      "kind": "role",
      "polarity": "positive",
      "source_spans": [{ "text": "développeur backend", "start": 14, "end": 33 }],
      "evidence_policy": "practical_activity",
      "retrieval_mode": "hybrid_structured_and_semantic",
      "v9_target": "cv_roles",
      "condition": {
        "type": "role",
        "normalized_text": "développeur backend",
        "role_family": "backend",
        "match_mode": "practical_capability",
        "allowed_role_signals": ["backend_compatible"],
        "seniority_text": null,
        "requires_activity_evidence": true
      }
    }
  ],
  "shared_activity_constraints": [
    {
      "id": "sa1",
      "atom_ids": ["r1", "r2"],
      "allowed_activity_kinds": ["project"],
      "source_spans": [{ "text": "même projet", "start": 30, "end": 41 }]
    }
  ],
  "semantic_hints": [
    {
      "id": "h1",
      "text": "développeur backend",
      "atom_ids": ["r1"],
      "group_id": "g1",
      "branch_index": 0
    }
  ]
}
```

#### All 8 Discriminated `atoms[].condition` Shapes
1. **`residence`**: `{ "type": "residence", "city_key": "marrakech", "city_display": "Marrakech", "country_key": null, "country_display": null }`
2. **`role`**: `{ "type": "role", "normalized_text": "...", "role_family": "backend|frontend|fullstack|...|null", "match_mode": "practical_capability|exact_declared_title", "allowed_role_signals": ["..."], "seniority_text": null, "requires_activity_evidence": true }`
3. **`skill`**: `{ "type": "skill", "canonical_key": "spring_boot", "display_name": "Spring Boot", "known_alias": true, "allow_declared": true, "allowed_contexts": ["declared_skill", "employment", ...], "version_constraint": null, "seniority_text": null, "requires_verification": false }`
4. **`experience_duration`**: `{ "type": "experience_duration", "subject_skill_key": "java|null", "subject_display": "Java|null", "subject_known_alias": true|null, "comparison": "gte|gt|lte|lt", "months": 24, "allowed_relationships": ["employment"], "allowed_project_categories": [], "exclude_ambiguous_unknown": true, "activity_window_note": "associated_activity_window" }`
5. **`language`**: `{ "type": "language", "language_code": "fr", "display_name": "Français", "known_code": true, "cefr_level": "B2|null", "cefr_comparison": "gte|eq|null", "ordered_allowed_cefr": ["B2","C1","C2"], "descriptive_level": null }`
6. **`education`**: `{ "type": "education", "qualification_label": "Master", "field_text": "informatique|null", "no_automatic_equivalence": true }`
7. **`certification`**: `{ "type": "certification", "certification_label": "AWS Solutions Architect", "requires_explicit_credential": true }`
8. **`semantic_capability`**: `{ "type": "semantic_capability", "capability_text": "systèmes distribués", "seniority_text": null }`

### Variant B — `status: "needs_clarification"` (`200 OK`)
```json
{
  "schema_version": "search_plan.v2",
  "planner_model": "deepseek/deepseek-v4.1-flash-1214",
  "prompt_version": "2026-12-25.v1",
  "normalization_rules_version": "1",
  "query_language": "fr",
  "original_query": "Je cherche quelqu'un avec 2 ans de Java.",
  "status": "needs_clarification",
  "clarification": {
    "reason_code": "ambiguous_experience_scope",
    "question": "Pour « 2 ans de Java », souhaitez-vous uniquement une expérience salariée, ou les stages et projets comptent-ils aussi ?",
    "options": [
      "Expérience salariée uniquement",
      "Expérience salariée et stages",
      "Expérience salariée et projets"
    ]
  },
  "required_groups": [],
  "preference_groups": [],
  "atoms": [],
  "shared_activity_constraints": [],
  "semantic_hints": []
}
```
- **Error responses:** `422` (blank/invalid query), `500` (invalid `SEARCH_V2_*` config), `502` (OpenRouter or validation failure).

---

## 2.4 `POST /embed-search-v2` (Step 07 Semantic Hint Embeddings)

Request: `{"hints": [{"id": "h1", "text": "..."}]}` (1–32 unique IDs).

- **HTTP `200 OK`**:
```json
{
  "embedding_model": "qwen/qwen3-embedding-8b",
  "embedding_dimensions": 4096,
  "unique_embedded_count": 2,
  "provider_batch_count": 1,
  "embeddings": [
    {
      "id": "h1",
      "embedding": [0.0123, -0.0456, "...4096 floats (L2 unit vector)..."]
    },
    {
      "id": "h2",
      "embedding": [0.0789, 0.0012, "...4096 floats (L2 unit vector)..."]
    }
  ]
}
```
- **Error responses:** `422` (duplicate/empty hints), `502` (OpenRouter embedding failure).

---

## 2.5 `POST /verify-candidate-v2` (Step 08 Single-Candidate Verification)

Request: `VerifyCandidateV2Request` (`candidate_id`, `plan`, `as_of` (`"YYYY-MM-DD"`), `profile`, `blocks`, `facts_reliable`, `facts_missing`, `sql_atom_hints`, `semantic_hint`, `allow_ai`, `max_paid_attempts`, `max_evidence_chars`, `correction_feedback`).

Returns `VerifyCandidateV2Response` (`200 OK` for completed, deferred, or per-candidate technical errors so Spring preserves deterministic results and telemetry):

### Variant A — `operational_status: "completed"` (`200 OK`)
`final_status` is one of `"matched"`, `"needs_review"`, `"partial_match"`, `"not_matched"`, or `"incomplete"`:
```json
{
  "schema_version": "verification.v2",
  "prompt_version": "2026-12-26.v1",
  "verification_model": "deepseek/deepseek-v4.1-flash-1214",
  "candidate_id": 102,
  "as_of": "2025-01-01",
  "operational_status": "completed",
  "final_status": "matched",
  "assessment_complete": true,
  "needs_ai_review": false,
  "pending_ai_atom_ids": [],
  "satisfied_required_groups": 4,
  "total_required_groups": 4,
  "satisfied_preference_groups": 1,
  "assessed_preference_groups": 1,
  "total_preference_groups": 1,
  "atom_results": [
    {
      "atom_id": "r1",
      "kind": "experience_duration",
      "verdict": "uncertain",
      "decision_method": "deterministic",
      "reason_code": "duration_boundary_ambiguous",
      "explanation": "Durée incertaine : 2 mois garantis et 4 mois possibles pour un seuil gte 3 mois.",
      "evidence": [
        {
          "evidence_id": "s0",
          "section": "experience",
          "activity_id": "exp_s0",
          "activity_kind": "experience",
          "relationship": "internship",
          "block_ids": [4, 5, 6],
          "pages": [1],
          "draft_pointer": null,
          "quote": "ABC — Casablanca — Stage — Développeuse Java"
        }
      ],
      "duration_audit": {
        "as_of": "2025-12-31",
        "guaranteed_months": 2,
        "known_possible_months": 4,
        "possible_months": 4,
        "completeness": "complete",
        "comparison": "gte",
        "threshold_months": 3,
        "included_activity_ids": ["exp_s0"],
        "unresolved_activity_ids": [],
        "excluded_activity_ids": [],
        "subject_limitation": null
      },
      "witness_activity_ids": ["exp_s0"]
    }
  ],
  "shared_activity_results": [
    {
      "constraint_id": "sa1",
      "atom_ids": ["r1", "r2"],
      "verdict": "satisfied",
      "reason_code": "shared_activity_witness_found",
      "witness_activity_ids": ["proj_s0"],
      "explanation": "Les critères liés sont tous établis sur la même activité (proj_s0)."
    }
  ],
  "required_group_results": [ "..." ],
  "preference_group_results": [ "..." ],
  "evidence_truncated": false,
  "omitted_evidence_ids": [],
  "paid_model_attempts": 1,
  "correction_attempts": 0,
  "retryable_validation_failure": false,
  "sanitized_retry_feedback": null,
  "error_category": null,
  "error_message": null,
  "usage": {
    "prompt_tokens": 512,
    "completion_tokens": 148,
    "total_tokens": 660
  },
  "elapsed_ms": 1820
}
```
*(When resolved purely by deterministic rules: `"verification_model": null`, `"paid_model_attempts": 0`, `"usage": {}`.)*

### Variant B — `operational_status: "deferred_budget"` (`200 OK`)
Returned when unresolved decision-relevant atoms need AI review and `allow_ai=false` or `max_paid_attempts=0`:
- `"operational_status": "deferred_budget"`
- `"final_status": null` (never encodes budget deferral as mismatch)
- `"assessment_complete": false`, `"needs_ai_review": true`, `"pending_ai_atom_ids": ["r3", ...]`
- `"paid_model_attempts": 0`
- Already-settled deterministic atoms keep their verdicts; deferred atoms have `"verdict": null, "decision_method": "deferred_budget"`.

### Variant C — `operational_status: "technical_error"` (`200 OK`)
Returned on provider timeout, HTTP 429, refusal, 5xx, length cutoff, or citation/schema validation exhaustion:
- `"operational_status": "technical_error"`
- `"final_status": null` (never encodes technical failure as mismatch)
- `"assessment_complete": false`
- `"error_category"`: one of `provider_timeout`, `provider_rate_limit`, `provider_http_error`, `provider_refusal`, `provider_length_cutoff`, `provider_transport_error`, `invalid_model_output`, `citation_validation_failed`, `budget_exhausted_before_correction`, `invalid_candidate_data`
- `"retryable_validation_failure"`: `true` if attempt 1 failed validation while `max_paid_attempts=1` (accompanied by `"sanitized_retry_feedback"`).

### Error Responses
- `422 Unprocessable Content`: invalid request payload (unknown keys, invalid `as_of`, non-ready plan)
- `500 Internal Server Error`: invalid `SEARCH_V2_*` configuration
- `502 Bad Gateway`: unexpected `PipelineError`

---

## 2.6 Historical FastAPI Endpoints

The V1 preparation and verification routes are no longer registered in the AI service.

### `POST /prepare-search` (Legacy V1)
```json
{
  "requirements": [ "...Requirement[]..." ],
  "needs_clarification": false,
  "clarification": null,
  "embedding_model": "qwen/qwen3-embedding-8b",
  "embedding_dimensions": 4096,
  "query_embedding": [0.0123, "...4096 floats (omitted when needs_clarification=true)..."]
}
```

### `POST /verify-candidate` (Legacy V1)
```json
{
  "assessments": [
    {
      "requirement_id": "r1",
      "status": "satisfied",
      "reason": "...",
      "supporting_passages": [ "..." ],
      "computed_duration_months": null
    }
  ],
  "final_status": "matched"
}
```

---

# PART 3 — Controlled Enums & Status Reference

| Concept | Allowed Values |
|---|---|
| `SearchPlanV2.status` | `ready`, `needs_clarification` |
| `ClarificationV2.reason_code` | `ambiguous_experience_scope`, `ambiguous_location_origin_vs_residence`, `job_location_not_residence`, `unsupported_origin_criterion`, `preferences_only`, `conflicting_constraints`, `no_valid_recruitment_criteria`, `unsupported_criteria`, `unsupported_fractional_duration`, `ambiguous_duration_pooling`, `ambiguous_negation`, `complexity_limit_exceeded`, `ambiguous_query` |
| `VerifiedSearchV2Result.overallStatus` | `MATCHES_FOUND`, `NO_VERIFIED_MATCH_IN_WINDOW`, `CLARIFICATION_REQUIRED`, `RETRIEVAL_UNAVAILABLE`, `EMPTY_SHORTLIST` |
| `operationalStatus` | `completed`, `deferred_budget`, `technical_error`, `stale_revision`, `not_found`, `unauthorized`, `unprocessed` |
| `finalStatus` (only when `completed`) | `matched`, `needs_review`, `partial_match`, `not_matched`, `incomplete` |
| `AtomResult.verdict` | `satisfied`, `not_established`, `uncertain`, or `null` (when skipped/deferred/unassessed/error) |
| `AtomResult.decision_method` | `deterministic`, `model_assisted`, `skipped_short_circuit`, `unassessed_preference`, `deferred_budget`, `unresolved_no_evidence`, `technical_error` |
| `errorCategory` | `provider_timeout`, `provider_rate_limit`, `provider_http_error`, `provider_refusal`, `provider_length_cutoff`, `provider_transport_error`, `invalid_model_output`, `citation_validation_failed`, `budget_exhausted_before_correction`, `invalid_candidate_data` |
| `CvJobResponse.status` | `PENDING`, `RUNNING`, `SUCCEEDED`, `FAILED` |
