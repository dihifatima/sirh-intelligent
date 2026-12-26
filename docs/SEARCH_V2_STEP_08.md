# SIRH Intelligent — STEP 08: Optimized AI Verification & Evidence-Grounded Candidate Matching

> [!IMPORTANT]
> STEP 08 is implemented as an **isolated, explicitly invoked V2 verification service** (`VerifiedSearchV2Coordinator` in Spring Boot + private `POST /verify-candidate-v2` in FastAPI). It is **not** connected to any public controller, does **not** alter legacy `POST /api/candidates/search/verified` or `/verify-candidate`, does **not** add database migrations or touch the local development database, and does **not** spend live OpenRouter credits automatically.

---

## 1. Architecture & Ownership Boundary

```mermaid
flowchart TD
    Q["Recruiter Query or Existing Step 07 Shortlist"] --> C["Spring Boot: VerifiedSearchV2Coordinator"]
    C -->|"Text query only"| H["Step 07: HybridRetrievalCoordinator (1 planner + 1 embed batch)"]
    H --> SL["Pinned Shortlist (plan, as_of, fused ranks, coverage)"]
    Q -->|"Direct shortlist handoff (0 planner/embed/SQL)"| SL
    SL -->|"Clarification / Unavailable / Empty"| OUT["Immediate Typed Result"]
    SL -->|"Selected Window (<= maxCandidatesToVerify)"| LD["Spring Boot: VerificationEvidenceLoader (1 batched read-only SQL query)"]
    LD -->|"Recheck access, deletion, revision fingerprint"| B["Atomic PaidCallBudget + Bounded Concurrency"]
    B -->|"1 candidate per call (PII stripped)"| PY["FastAPI Private: POST /verify-candidate-v2"]
    PY --> CAT["Isolated CandidateEvidenceCatalog + PII Redaction"]
    CAT --> DET["Deterministic Verifier (Step 02/03 rules & interval math)"]
    DET --> SC["AND/OR Short-Circuit & Preference Guard"]
    SC -->|"0 unresolved mandatory atoms"| GRP["3-Valued Group Evaluator & Final Status"]
    SC -->|"Unresolved decision-relevant atoms & budget > 0"| LLM["DeepSeek V4.1 Flash 1214 (1 batched call, <=1 correction)"]
    LLM --> VAL["Server-Side Literal Quote, Scope, Negation & Truncation Guardrails"]
    VAL --> GRP
    GRP -->|"Strict client validation"| RANK["Deterministic Ranking & In-Memory Pagination (withPage)"]
```

### Clear Service Responsibilities

| Layer | Component | Responsibility |
|---|---|---|
| **Spring Boot** | [VerifiedSearchV2Coordinator.java](file:///C:/Users/LENOVO/Desktop/sirh-intelligent/backend/src/main/java/ma/sirh/backend/searchv2/VerifiedSearchV2Coordinator.java) | Orchestration, plan/shortlist validation, pinned `as_of`, atomic `PaidCallBudget`, bounded concurrency, deadline, deterministic ranking, in-memory pagination (`withPage`), coverage & telemetry reporting. |
| **Spring Boot** | [VerificationEvidenceLoader.java](file:///C:/Users/LENOVO/Desktop/sirh-intelligent/backend/src/main/java/ma/sirh/backend/searchv2/VerificationEvidenceLoader.java) | Single batched read-only SQL query (`WHERE c.id = ANY(:ids)`) strictly before network I/O; rechecks authorization, deletion, V2 projection version, and revision fingerprint freshness. |
| **Spring Boot** | [CandidateVerifierV2Client.java](file:///C:/Users/LENOVO/Desktop/sirh-intelligent/backend/src/main/java/ma/sirh/backend/searchv2/CandidateVerifierV2Client.java) | Private HTTP client to FastAPI `POST /verify-candidate-v2`; strips scalar `email`/`phone`, validates strict response invariants, and isolates per-candidate HTTP/timeout errors as `technical_error`. |
| **FastAPI** | [verification_models.py](file:///C:/Users/LENOVO/Desktop/sirh-intelligent/ai-service/app/search_v2/verification_models.py) | Strict Pydantic v2 wire contracts (`VerifyCandidateV2Request` / `VerifyCandidateV2Response`) and OpenRouter LLM schema (`ModelVerificationDraftV2`). |
| **FastAPI** | [evidence_catalog.py](file:///C:/Users/LENOVO/Desktop/sirh-intelligent/ai-service/app/search_v2/evidence_catalog.py) | Isolated per-candidate catalog from complete saved sections + blocks, PII contact clause redaction, and bounded payload selection with explicit `evidence_truncated` / `omitted_evidence_ids` tracking. |
| **FastAPI** | [deterministic_verifier.py](file:///C:/Users/LENOVO/Desktop/sirh-intelligent/ai-service/app/search_v2/deterministic_verifier.py) | Pure Python evaluation reusing Step 02 residence approval and Step 03 aliases + `calculate_experience()` calendar-month bounds. |
| **FastAPI** | [group_evaluator.py](file:///C:/Users/LENOVO/Desktop/sirh-intelligent/ai-service/app/search_v2/group_evaluator.py) | Exact 3-valued Kleene AND/OR evaluation, per-activity shared-activity constraint witnesses, smart OR/dead-branch short-circuiting, and preference call guards. |
| **FastAPI** | [ai_verifier.py](file:///C:/Users/LENOVO/Desktop/sirh-intelligent/ai-service/app/search_v2/ai_verifier.py) | Selective DeepSeek V4.1 Flash (`deepseek/deepseek-v4.1-flash-1214`) batching, strict JSON/ID/quote/scope/negation validation, and zero blind retries on provider errors. |

---

## 2. Passing an Existing Step 07 Result Directly to Verification

`VerifiedSearchV2Coordinator` exposes three explicit entry points:

1. **Direct Step 07 shortlist handoff (zero planner, embedding, or SQL retrieval calls):**
   ```java
   // Optional: capture fingerprints at shortlist time to detect CV revisions before verification
   Map<Long, String> fps = evidenceLoader.captureFingerprints(
       shortlist.allFusedItems().stream().map(HybridRetrievalResult.HybridCandidateEntry::candidateId).toList());

   VerificationV2Request verifyReq = VerificationV2Request.defaults()
       .withBudget(20, 10, 2, true)
       .withAccessAndFreshness(authorizedCandidateIds, fps)
       .withPage(0, 20);

   VerifiedSearchV2Result result = verifiedSearchV2Coordinator.verifyShortlist(shortlist, verifyReq);

   // Pure in-memory pagination (0 DB, 0 Python, 0 OpenRouter calls)
   VerifiedSearchV2Result page2 = result.withPage(1, 20);
   ```
2. **End-to-end from a natural-language query:**
   ```java
   VerifiedSearchV2Result result = verifiedSearchV2Coordinator.searchAndVerify(query, retrievalReq, verifyReq);
   ```
3. **Offline deterministic end-to-end with precomputed 4096-dim vectors:**
   ```java
   VerifiedSearchV2Result result = verifiedSearchV2Coordinator.verifyPlanWithVectors(plan, retrievalReq, vectors, verifyReq);
   ```

---

## 3. Exact Wire Contracts

### 3.1 Private FastAPI Endpoint: `POST /verify-candidate-v2`

**Request (`VerifyCandidateV2Request`, `extra="forbid"`):**
```json
{
  "candidate_id": 102,
  "plan": { "...validated SearchPlanV2 (status=ready)..." },
  "as_of": "2025-01-01",
  "profile": { "...saved cv_analyses.profile with scalar email/phone nulled..." },
  "blocks": [ { "id": 1, "text": "...", "pages": [1], "docling_ref": "#/texts/1" } ],
  "facts_reliable": true,
  "facts_missing": false,
  "sql_atom_hints": { "r1": { "state": "SUPPORTED", "reason_code": null, "evidence_refs": [] } },
  "semantic_hint": { "section": "project", "winning_hint_id": "h1", "winning_atom_ids": ["r4"], "block_ids": [2] },
  "allow_ai": true,
  "max_paid_attempts": 2,
  "max_evidence_chars": 12000,
  "correction_feedback": null
}
```

**Response (`VerifyCandidateV2Response`, `extra="forbid"`):**
- `schema_version`: `"verification.v2"`
- `prompt_version`: `"2026-12-26.v1"`
- `verification_model`: `"deepseek/deepseek-v4.1-flash-1214"` (or `null` when `paid_model_attempts == 0`)
- `candidate_id`, `as_of` (validated strictly against the request by Spring Boot)
- `operational_status`: `"completed" | "deferred_budget" | "technical_error" | "stale_revision" | "not_found" | "unauthorized" | "unprocessed"`
- `final_status`: `"matched" | "needs_review" | "partial_match" | "not_matched" | "incomplete"` when `operational_status == "completed"`, else **`null`** (operational errors never masquerade as candidate mismatches)
- `atom_results[]`: `atom_id`, `kind`, `verdict`, `decision_method`, `reason_code`, `explanation`, `evidence[]` (`evidence_id`, `section`, `activity_id`, `activity_kind`, `relationship`, `block_ids`, `pages`, `draft_pointer`, `quote`), `duration_audit`, `witness_activity_ids`
- `shared_activity_results[]`, `required_group_results[]`, `preference_group_results[]`
- `evidence_truncated`, `omitted_evidence_ids`
- `paid_model_attempts` (`0..2`), `correction_attempts` (`0..1`), `retryable_validation_failure`, `sanitized_retry_feedback`, `error_category`, `error_message`, `usage`, `elapsed_ms`

### 3.2 Strict LLM Output Schema (`ModelVerificationDraftV2`)

Sent to OpenRouter with `model="deepseek/deepseek-v4.1-flash-1214"`, `temperature=0`, `stream=False`, `reasoning={"enabled": False}`, `strict=True`, `extra="forbid"`:
```json
{
  "assessments": [
    {
      "criterion_id": "r3",
      "status": "satisfied | not_established | uncertain",
      "reason": "Concise evidence-backed sentence in query_language",
      "demonstrated_action": "Optional short action label or null",
      "evidence": [
        { "evidence_id": "s0", "quote": "Exact verbatim substring from supplied evidence" }
      ]
    }
  ]
}
```
The model **never** outputs page numbers, block IDs, activity IDs, durations, rankings, or final candidate verdicts. All provenance metadata is attached server-side from `CandidateEvidenceCatalog`.

---

## 4. Deterministic Verification Rules & Supported/Deferred Patterns

| Criterion | Deterministic Rule (0 Paid Calls) | Deferred / Selective AI Pattern |
|---|---|---|
| **Residence** | Uses Step 02 approved current residence + Step 03 canonical city/country keys; rejects workplace, school, and birthplace; strips email/phone/street addresses; conflicting statements remain `uncertain`. | Never overrides Step 02 rejection via LLM. |
| **Language** | Non-conflicting explicit CEFR evaluated against `ordered_allowed_cefr` (`gte`/`eq`). Conflicts (`has_conflict=true`) stay `uncertain` (never picks max). Descriptive labels (`"Courant"`) stay `uncertain` for CEFR queries (never converted to B2/C1). | Missing normalized projection with non-CEFR descriptive query routes safely. |
| **Skills** | Exact Step 03 canonical key matching (never substring: Java != JavaScript, C != C++, React != React Native). Literal quote preserved (`"Postgres"` supports `postgresql`). Respects `allowed_contexts`, `claim_flag="negated"`, `needs_review`. | Version/seniority qualifiers, missing projections, or narrative mentions not extracted in `technologies`. |
| **Roles** | `exact_declared_title` matches declared titles only (rejects `retrieval_signal_only`). `practical_capability` never passes from a title or RRF score alone; fails immediately if no experience/project sections exist. | `practical_capability` with experience/project sections routes to selective AI review. |
| **Durations** | Reuses Step 03 `calculate_experience()` with pinned `as_of`, exact relationship/project-category scope, overlap merging, and strict vs inclusive comparators (`>=`, `>`, `<=`, `<`). Missing end is never ongoing. Boundary ambiguity stays `uncertain` with 0 AI calls. Subject-specific duration never approves an incidental mention in a generic job window (`duration_subject_window_limitation`). | Never delegated to DeepSeek for month counting. |
| **Shared Activity** | Evaluated strictly per candidate activity across `allowed_activity_kinds`. Requires at least one common activity witness satisfying all linked atoms. | Jointly re-evaluated after any selective AI step completes. |
| **Education & Certs** | Validates qualification + field on the same education entry (no automatic degree equivalence) and certificate + issuer on the same certification entry (an AWS skill cannot combine with another vendor's certificate). | Unprojected narrative sections only; citations from `skills` are rejected server-side. |
| **Semantic Capability** | Never satisfied deterministically; returns `not_established` (`no_candidate_evidence`) if CV has no narrative sections. | Routed to selective DeepSeek review batched with other unresolved atoms for the same candidate. |

---

## 5. Completed Evidence Truth Table & Status Separation

| Left | Right | `AND` | `OR` | Candidate Status (2 Mandatory Groups) |
|---|---|---|---|---|
| `satisfied` | `satisfied` | `satisfied` | `satisfied` | `matched` |
| `satisfied` | `uncertain` | `uncertain` | `satisfied` | `needs_review` |
| `satisfied` | `not_established` | `not_established` | `satisfied` | `partial_match` |
| `uncertain` | `satisfied` | `uncertain` | `satisfied` | `needs_review` |
| `uncertain` | `uncertain` | `uncertain` | `uncertain` | `needs_review` |
| `uncertain` | `not_established` | `not_established` | `uncertain` | `not_matched` |
| `not_established` | `satisfied` | `not_established` | `satisfied` | `partial_match` |
| `not_established` | `uncertain` | `not_established` | `uncertain` | `not_matched` |
| `not_established` | `not_established` | `not_established` | `not_established` | `not_matched` |

Operational states (`deferred_budget`, `technical_error`, `stale_revision`, `not_found`, `unauthorized`, `unprocessed`) are stored in `operational_status` with `final_status = null` and are **never** converted into `not_established` or `not_matched`.

---

## 6. Budgets, Concurrency, Ranking & Error Handling

- **Configurable defaults (`VerificationV2Request`, tunable per call):**
  - `maxCandidatesToVerify = 20` (1..100)
  - `maxPaidModelCalls = 10` (0..100), enforced atomically across workers via `PaidCallBudget` (`AtomicInteger`)
  - `maxConcurrency = 2` (1..8), bounded `ExecutorService` (never `parallelStream()`)
  - `allowCorrectionRetry = true` (at most 1 sanitized correction retry on structural/citation failure, strictly within remaining paid-call budget)
  - `maxEvidenceChars = 12000` (500..40000); omitted relevant sections set `evidence_truncated = true` and prevent whole-CV `not_established` conclusions
  - `deadlineMs = 60000` (1000..180000), aligned with `ai.service.search-timeout-ms=180000`
- **No blind provider retries:** Timeouts, HTTP 429, refusals, HTTP 5xx, transport failures, and `finish_reason="length"` abort immediately for that candidate (`technical_error`), preserving all sibling candidates' results.
- **Deterministic match ranking:** `satisfiedPreferenceGroups DESC`, then Step 07 `fusedPosition ASC`, then `candidateId ASC`.

---

## 7. Copy-Ready Windows PowerShell Offline Tests & Demonstration

### Python Unit Tests, Route Tests & Golden Contract Verification
```powershell
cd C:\Users\LENOVO\Desktop\sirh-intelligent\ai-service
.\.venv\Scripts\python.exe -m unittest discover -s tests -p "test_*.py" -v
.\.venv\Scripts\python.exe scripts\demo_search_v2_step08.py --check-golden
```

### Python Offline Demonstration
```powershell
cd C:\Users\LENOVO\Desktop\sirh-intelligent
.\ai-service\.venv\Scripts\python.exe ai-service\scripts\demo_search_v2_step08.py
```

### Java Unit, Contract & Real PostgreSQL + pgvector End-to-End Integration Tests
```powershell
cd C:\Users\LENOVO\Desktop\sirh-intelligent
docker run -d --name sirh-step08-test-pg -e POSTGRES_USER=sirh -e POSTGRES_PASSWORD=sirh_step08_test_pw -e POSTGRES_DB=sirh_candidates_test pgvector/pgvector:pg16
Start-Sleep -Seconds 3
docker run --rm --network container:sirh-step08-test-pg -e CANDIDATE_TEST_DATABASE_URL=jdbc:postgresql://127.0.0.1:5432/sirh_candidates_test -e POSTGRES_PASSWORD=sirh_step08_test_pw -v "${PWD}:/repo" -w /repo/backend sirh-backend-check:latest mvn -B test
docker rm -f sirh-step08-test-pg
```
