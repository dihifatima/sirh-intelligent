# SIRH Intelligent — Dynamic SQL Filtering Engine (STEP 06)

> **Scope**: STEP 06 of the V2 Hybrid Search Architecture.  
> **Package**: `ma.sirh.backend.searchv2` (Spring Boot / Java 21 / PostgreSQL 16 + `pgvector`).  
> **Status**: Isolated internal retrieval service; existing public endpoints, `CandidateSearchService`, `VerifiedSearchService`, CV ingestion, Flyway migrations (`V1`–`V9`), and frontend are unchanged.

---

## 1. Architecture & Public Internal Interface

```text
  [Optional query string] ──► SearchPlanV2Client (1 FastAPI /prepare-search-v2 call, outside DB tx)
                                      │
                                      ▼
  [Validated SearchPlanV2] ─► SqlRetrievalCoordinator
                                ├── status == needs_clarification ──► CLARIFICATION_REQUIRED (0 SQL)
                                ├── all required atoms semantic    ──► DEFERRED_TO_SEMANTIC (0 SQL)
                                └── structured ready plan          ──► SqlPlanCompiler
                                                                            │ (parameterized SQL + :p0..:pN)
                                                                            ▼
                                                                       SqlRetrievalRepository
                                                                       (@Transactional readOnly, REPEATABLE_READ)
                                                                            │ (1 SQL query per page)
                                                                            ▼
                                                                       SqlRetrievalResult
                                                                       (sqlHits + unresolvedOnly buckets)
```

### Entry Points (`SqlRetrievalCoordinator`)
- `retrieve(SearchPlanV2 plan, SqlRetrievalRequest request)` — Plan-only entry point. Runs completely offline with **zero** FastAPI or network calls.
- `planAndRetrieve(String query, SqlRetrievalRequest request)` — Optional text entry point. Calls `SearchPlanV2Client.prepareSearchV2(query)` **once outside any DB transaction**, then executes `retrieve(plan, request)`.
- `SqlRetrievalRequest(LocalDate asOf, int hitPage, int hitSize, int unresolvedPage, int unresolvedSize)` — Requires an explicit `asOf` reference date (never uses `LocalDate.now()` implicitly) and enforces `1 <= size <= 100`.

---

## 2. Three-State Boolean Policy & Evidence Semantics

| State | Code | Meaning |
|---|---|---|
| `SUPPORTED` | `S` | Reliable, current structured facts establish the structured condition at its requested scope. |
| `UNKNOWN` | `U` | Evidence is absent, stale, conflicting, wrong scope, outside structured coverage, or requires STEP 07/08 verification. Preserves `SqlReasonCode` and `positiveSignal`. |
| `CONTRADICTED` | `C` | Reliable, current, unambiguous canonical fact directly contradicts an explicitly required condition under the narrow hard-filter policy. |

### Kleene 3-Valued Aggregation (No SQL `NULL` Truthiness)
- **AND**: `C` if any input is `C`; `S` if all are `S`; otherwise `U`.
- **OR**: `S` if any input is `S`; `C` if all are `C`; otherwise `U`.
- **Branch scoping**: Any `shared_activity_constraint` whose `atom_ids` belong to a branch is evaluated inside that branch before branch aggregation; bound atoms cannot contribute a positive signal unless the shared activity witness succeeds.
- **Contradicted branch isolation**: A `CONTRADICTED` branch contributes **zero** positive signal or rank credit (`branch_state <> 'C'`).
- **Narrow Hard-Filter Policy**: Currently enabled **only** for approved, unambiguous, non-conflicting canonical `cv_residences` (`city_key` / `country_key` not starting with `raw:`) on a current `cv_fact_sets` row (`schema_version='cv_v2.1'`, `normalization_version='1'`, `rules_version='1'`, `projection_version='1'`). Missing `cv_fact_sets`, stale versions, residence conflict issues, `raw:` cities, work cities, and school cities always yield `UNKNOWN`.

---

## 3. Step 05 Plan → V9 PostgreSQL Predicate Mapping

| Step 05 Criterion | V9 Tables & Columns | SQL Outcome & Safeguards |
|---|---|---|
| Fact coverage | `cv_fact_sets` (`schema_version`, `normalization_version`, `rules_version`, `projection_version`, `issues`) | Missing → `UNKNOWN (MISSING_FACTS)`; old version → `UNKNOWN (STALE_FACTS)`; residence/location issue → `UNKNOWN (CONFLICT)` on residence only without poisoning unrelated atoms. |
| `residence` | `cv_residences` (`city_key`, `country_key`) | Exact canonical equality. Never falls back to `cv_activities.work_city_key` or `cv_education`. |
| `role` (`practical_capability`) | `cv_roles` (`origin`, `role_key`, `normalized_text`, `role_family`) | Never final `SUPPORTED` from title alone; returns `UNKNOWN (ROLE_SIGNAL_ONLY)` with `positiveSignal = true` so Full Stack (`backend_compatible`) candidates enter `sqlHits` for later verification. |
| `role` (`exact_declared_title`) | `cv_roles` (`origin='declared_title'`, `assertion_level='declared'`) | Exact case-insensitive match on `normalized_text` → `SUPPORTED`; derived signals cannot satisfy. |
| `skill` (positive) | `cv_skill_occurrences` + `cv_activities` | Exact canonical equality (`=`, never `LIKE`), excludes `needs_review=TRUE` and non-null `claim_flag`. `allow_declared=false` requires activity join on `(candidate_id, activity_id, activity_kind)`. Version/seniority qualifiers emit `UNKNOWN + positiveSignal` (`VERSION_VERIFICATION_REQUIRED` / `SENIORITY_VERIFICATION_REQUIRED`). |
| `skill` (`polarity='exclude'`) | `cv_skill_occurrences` | Missing facts never prove absence (`UNKNOWN`, `NEGATIVE_ABSENCE_UNPROVEN`, `positiveSignal=false`); positive presence yields `UNKNOWN (CONFLICT)` for verification. |
| `shared_activity_constraints` | Single `cv_activities a` alias + correlated `EXISTS` per bound skill | Requires all bound skills on the **same** `(candidate_id, activity_id, activity_kind)`. Returns `witnessActivityIds` or `NO_SHARED_ACTIVITY`. |
| `experience_duration` | `cv_activities` (+ `cv_skill_occurrences` when subject-scoped) | Dedicated PostgreSQL 16 `daterange` + `range_agg` + `generate_series` CTE computes exact Step 03 `guaranteedMonths` (full calendar months in merged inner spans) and `knownPossibleMonths` (touched months in merged outer spans) capped at explicit `:asOf`. Future-only = `0/0`; reversed/incomplete = `possibleMonths=null` (`DURATION_REVIEW`). General lower bounds (`>=`, `>`) reach `SUPPORTED` when `guaranteed` meets threshold; **subject-scoped** durations stay `UNKNOWN` with `positiveSignal=true` and `SKILL_TIME_UNPROVEN` (job window ≠ continuous skill use). |
| `language` | `cv_languages` (`language_code`, `cefr_level`, `descriptive_level`, `has_conflict`) | Explicit CEFR rank `A1=1..C2=6` with `>=` or `=`. `"Courant"` (`cefr_level IS NULL`) → `DESCRIPTIVE_LANGUAGE_REVIEW`; `has_conflict=TRUE` → `CONFLICT`. |
| `education` | `cv_education` (`qualification_label`) | Single-row match with escaped `LIKE ... ESCAPE '\'`. *Contract gap noted*: Step 05 `EducationCondition` currently carries `qualification_label` and `field_text` without a separate structured `institution` field; institution-specific matching remains deferred until Step 05 adds an optional field. |
| `certification` | `cv_certifications` (`label`) | Queries `cv_certifications` exclusively (skills never satisfy). *Contract gap noted*: Step 05 `CertificationCondition` carries `certification_label` without a separate structured `issuer` field; issuer-bound filtering remains deferred until Step 05 adds an optional field. |
| `semantic_capability` | None (`cv_passages` deferred to STEP 07) | Yields `UNKNOWN (SEMANTIC_ONLY, positiveSignal=false)`. If all required atoms are semantic-only, returns `DEFERRED_TO_SEMANTIC` with **0 SQL queries**. |

---

## 4. Parameterized SQL Structure Example (Placeholders Only)

Every query compiles into a **single parameterized read-only PostgreSQL statement** (`executedStatementCount = 1`) using numeric aliases (`a_0`, `dur_0`, `rg_0`) and typed JDBC parameters (`:p0`, `:p1`, …):

```sql
WITH reliable_facts AS MATERIALIZED (
  SELECT fs.candidate_id,
         (fs.schema_version = :p0 AND fs.normalization_version = :p1
          AND fs.rules_version = :p2 AND fs.projection_version = :p3) AS is_current,
         EXISTS (SELECT 1 FROM jsonb_array_elements(fs.issues) AS iss(elem)
                 WHERE lower(COALESCE(iss.elem->>'code', '')) LIKE '%residence%'
                    OR lower(COALESCE(iss.elem->>'code', '')) LIKE '%location%') AS has_res_issue
  FROM cv_fact_sets fs
),
dur_0_raw AS (
  SELECT a.candidate_id, a.activity_id, ...,
         daterange(a.start_earliest_day, LEAST(eff_end_late, :p4), '[]') AS outer_span,
         daterange(a.start_latest_day, LEAST(eff_end_early, :p4), '[]') AS inner_span
  FROM cv_activities a
  JOIN reliable_facts rf ON rf.candidate_id = a.candidate_id AND rf.is_current = TRUE
  WHERE (a.activity_kind = 'experience' AND a.relationship IN (:p5))
    AND EXISTS (SELECT 1 FROM cv_skill_occurrences so
                WHERE so.candidate_id = a.candidate_id AND so.activity_id = a.activity_id
                  AND so.activity_kind = a.activity_kind AND so.canonical_key = :p6
                  AND (so.claim_flag IS NULL OR so.claim_flag <> 'negated'))
),
dur_0_ranges AS ( ... range_agg(inner_span) ... range_agg(outer_span) ... ),
dur_0 AS MATERIALIZED ( ... unnest(...) CROSS JOIN LATERAL generate_series(...) ... ),
atom_eval AS MATERIALIZED ( SELECT c.id AS candidate_id, ... FROM candidates c LEFT JOIN reliable_facts rf ... LEFT JOIN dur_0 d_0 ... ),
branch_eval AS MATERIALIZED ( SELECT ae.*, <3-state AND per branch> FROM atom_eval ae ),
group_eval AS MATERIALIZED ( SELECT be.*, <3-state OR per group> FROM branch_eval be ),
scored AS ( SELECT ge.*, <global 3-state required AND>, supp_mand_cnt, sig_mand_cnt, supp_pref_cnt FROM group_eval ge WHERE <overall_req_st> <> 'C' ),
bucketed AS ( SELECT s.*, CASE WHEN (s.supp_mand_cnt > 0 OR s.sig_mand_cnt > 0) THEN 'HIT' ELSE 'UNRESOLVED' END AS bucket FROM scored s ),
ranked AS (
  SELECT b.*, COUNT(*) OVER (PARTITION BY b.bucket) AS bucket_total,
         ROW_NUMBER() OVER (PARTITION BY b.bucket ORDER BY b.supp_mand_cnt DESC, b.sig_mand_cnt DESC, b.supp_pref_cnt DESC, b.candidate_id ASC) AS bucket_rank
  FROM bucketed b
),
totals AS ( SELECT COALESCE(MAX(bucket_total) FILTER (WHERE bucket = 'HIT'), 0) AS hit_total,
                   COALESCE(MAX(bucket_total) FILTER (WHERE bucket = 'UNRESOLVED'), 0) AS unres_total FROM ranked )
SELECT t.hit_total, t.unres_total, r.*
FROM totals t
LEFT JOIN ranked r ON (
  (r.bucket = 'HIT' AND r.bucket_rank BETWEEN :pHitStart AND :pHitEnd)
  OR (r.bucket = 'UNRESOLVED' AND r.bucket_rank BETWEEN :pUnresStart AND :pUnresEnd)
)
ORDER BY (CASE WHEN r.bucket = 'HIT' THEN 0 ELSE 1 END), r.bucket_rank ASC
```

---

## 5. Worked Anchor Query Result (`Q01`) & Bucket Ordering

Deterministic ordering within each bucket:
`supportedMandatoryGroups DESC`, `signaledViableMandatoryGroups DESC`, `supportedPreferenceGroups DESC`, `candidateId ASC`.

On the synthetic integration cohort (`asOf = 2025-01-01`):
- **`sqlHits` (ordered)**:
  1. `Ideal Java Marrakech` — `2` supported (`g2` Marrakech, `g4` French C1), `2` signaled viable (`g1` `ROLE_SIGNAL_ONLY`, `g3` Java 36m `SKILL_TIME_UNPROVEN`), `1` preference (`p1` Docker).
  2. `Kotlin Marrakech NoDocker` — `2` supported (`g2` Marrakech, `g4` French B2), `2` signaled viable (`g1` `backend_compatible`, `g3` Kotlin 30m `SKILL_TIME_UNPROVEN`), `0` preferences.
  3. `Salma Exemple` (`fixture_salma_v2.json`) — `1` supported (`g2` Marrakech), `1` signaled viable (`g1` Full Stack `backend_compatible`), `1` preference (`p1` Docker); French `"Courant"` stays `DESCRIPTIVE_LANGUAGE_REVIEW` and Java internship stays `WRONG_SCOPE`.
- **`unresolvedOnly` (preserved for STEP 07 semantic recovery)**:
  - `Nadia Exemple` (`fixture_counterexample_v2.json`) — 3-year Python CDI + Java academic project yields **`0` qualifying Java employment activities** (`WRONG_SCOPE`), no Marrakech residence (`MISSING_FACTS`).
  - `No Fact Set` — missing `cv_fact_sets` (`MISSING_FACTS`), never hard-excluded.
- **Excluded (`overallRequiredState = CONTRADICTED`)**:
  - `Rabat Contradicted` — approved canonical `rabat` contradicts required canonical `marrakech` on a current, non-conflicting `cv_fact_sets` row.

---

## 6. Execution Plan Summary & Future Index Notes

Measured via `EXPLAIN (ANALYZE, BUFFERS)` on isolated PostgreSQL 16 (`n = 50` synthetic candidates, 1 SQL statement per page):
- **Selective skill + location (`Marrakech AND Java`)**: Planning `3.446 ms` | Execution `1.660 ms` (materialized CTEs prevent correlated `EXISTS` re-expansion).
- **Grouped anchor plan (`Q01`, 2 duration CTEs + 4 required + 1 preference group)**: Planning `5.215 ms` | Execution `5.554 ms`.
- **Tiny-table note**: At `n = 50`, PostgreSQL appropriately uses sequential/hash scans on small tables; adding `AS MATERIALIZED` on `reliable_facts`, `dur_*`, `atom_eval`, `branch_eval`, and `group_eval` eliminated 135×–281× CTE re-expansion overhead.
- **Future index recommendations (for evaluation at larger scale, NOT added in STEP 06)**:
  - Partial index `cv_skill_occurrences(candidate_id, activity_id, activity_kind, canonical_key) WHERE needs_review = FALSE AND claim_flag IS NULL` for subject-scoped activity joins and shared-activity checks.
  - Composite index `cv_languages(candidate_id, language_code, cefr_level) WHERE has_conflict = FALSE`.

---

## 7. Copy-Ready Windows PowerShell Commands (Offline, Zero API Credits)

### 1. Run STEP 06 unit tests (truth table, malformed plans, semantic deferral, SQL injection safety, error propagation)
```powershell
cd C:\Users\LENOVO\Desktop\sirh-intelligent
docker run --rm --dns 8.8.8.8 --dns 1.1.1.1 -v "${PWD}:/repo" -w /repo/backend sirh-backend-check:latest mvn -B test "-Dtest=SqlRetrievalUnitTest,SearchPlanV2ClientTest"
```

### 2. Run the full real PostgreSQL 16 integration & offline anchor-query demonstration (isolated DB, never touches local `sirh`)
```powershell
cd C:\Users\LENOVO\Desktop\sirh-intelligent
$pw = (Get-Content .env | Where-Object { $_ -match '^POSTGRES_PASSWORD=' }) -replace '^POSTGRES_PASSWORD=',''
docker run -d --name sirh-step06-demo-pg --network sirh-intelligent_default -e POSTGRES_DB=sirh_candidates_test -e POSTGRES_USER=sirh -e POSTGRES_PASSWORD=$pw pgvector/pgvector:0.8.7-pg16-trixie
Start-Sleep -Seconds 3

docker run --rm --network sirh-intelligent_default --dns 8.8.8.8 --dns 1.1.1.1 -e CANDIDATE_TEST_DATABASE_URL=jdbc:postgresql://sirh-step06-demo-pg:5432/sirh_candidates_test -v "${PWD}:/repo" -w /repo/backend sirh-backend-check:latest mvn -B test "-Dtest=SqlRetrievalPostgresIntegrationTest"

docker rm -f sirh-step06-demo-pg
```

---

## 8. STEP 07 Integration Boundary

STEP 06 emits `SqlRetrievalResult` with:
- `plan` (carried forward unchanged for STEP 07 semantic hints and STEP 08 verification),
- `sqlHits` (ordered candidate IDs with `sqlRank` + structured group/atom states + duration metrics),
- `unresolvedOnly` (non-contradicted candidates with 0 SQL signals, separately pageable for semantic recovery), and
- `deferredSemanticHints` (branch-scoped positive hints from STEP 05).

STEP 07 will combine `sqlHits` and `unresolvedOnly` with `cv_passages` (`pgvector`) semantic retrieval via union/RRF without re-running the STEP 05 planner or re-evaluating SQL hard filters.
