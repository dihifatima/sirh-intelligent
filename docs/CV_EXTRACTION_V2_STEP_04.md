# SIRH Intelligent — V2 Relational Persistence & Migration (STEP 04)

> **Scope**: STEP 04 of the V2 Hybrid Search Architecture.  
> **Flyway Migration**: `V9__v2_normalized_facts.sql` (Path A — targeted forward migration preserving `V1`–`V8` immutably).  
> **Projection Version**: `projection_version = "1"` (consuming `schema_version = "cv_v2.1"`, `normalization_version = "1"`, `rules_version = "1"`).

---

## 1. Entity-Relationship Diagram (Active V2 Schema)

```mermaid
erDiagram
    candidates ||--o| cv_analyses : "1:0..1 (ON DELETE CASCADE)"
    cv_analyses ||--o{ cv_passages : "1:N 4096-dim pgvector (CASCADE)"
    cv_analyses ||--o| cv_fact_sets : "1:0..1 normalized V2 (CASCADE)"

    cv_fact_sets ||--o| cv_residences : "1:0..1 approved residence (CASCADE)"
    cv_fact_sets ||--o{ cv_roles : "1:N titles & derived signals (CASCADE)"
    cv_fact_sets ||--o{ cv_activities : "1:N experiences & projects (CASCADE)"
    cv_fact_sets ||--o{ cv_skill_facts : "1:N canonical skills (CASCADE)"
    cv_fact_sets ||--o{ cv_languages : "1:N language occurrences (CASCADE)"
    cv_fact_sets ||--o{ cv_education : "1:N education entries (CASCADE)"
    cv_fact_sets ||--o{ cv_certifications : "1:N certifications (CASCADE)"

    cv_skill_facts ||--o{ cv_skill_occurrences : "FK (candidate_id, canonical_key)"
    cv_activities ||--o{ cv_skill_occurrences : "FK (candidate_id, activity_id, activity_kind)"

    candidates {
        bigint id PK
        uuid job_id UK
        varchar pdf_sha256 UK
        text full_name
        text email
        text phone
        text city "approved residence only"
    }

    cv_analyses {
        bigint candidate_id PK,FK
        jsonb profile "legacy + extraction_v2"
        jsonb blocks "raw Docling blocks"
        text embedding_model
        int embedding_dimensions "4096"
    }

    cv_passages {
        bigint id PK
        bigint candidate_id FK
        int ordinal
        text section
        text text
        jsonb page_refs
        vector_4096 embedding
    }

    cv_fact_sets {
        bigint candidate_id PK,FK
        varchar schema_version "cv_v2.1"
        text extraction_model
        varchar normalization_version "1"
        varchar rules_version "1"
        varchar projection_version "1"
        char_64 source_fingerprint "SHA-256(draft+normalized)"
        jsonb issues
    }

    cv_residences {
        bigint candidate_id PK,FK
        text city_key
        text city_display
        text city_pointer
        int city_block_id
        text country_key
        text country_display
    }

    cv_roles {
        bigint id PK
        bigint candidate_id FK
        varchar record_id
        varchar origin "declared_title|derived_signal"
        text role_key
        text normalized_text
        varchar role_family
        varchar rule_id
        varchar assertion_level "declared|retrieval_signal_only"
        text evidence_pointer
        int evidence_block_id
    }

    cv_activities {
        bigint candidate_id PK,FK
        varchar activity_id PK
        int section_index
        varchar activity_kind "experience|project"
        varchar relationship "employment|internship|apprenticeship|freelance|unknown"
        varchar contract_type "cdi|cdd|permanent|fixed_term"
        varchar work_schedule "full_time|part_time"
        text work_city_key
        varchar project_category "academic|personal|open_source|professional|unknown"
        text organization_or_project_name
        text position_text
        varchar date_range_status "bounded|ongoing|incomplete|invalid"
        varchar start_state
        varchar start_value
        varchar start_precision
        date start_earliest_day
        date start_latest_day
        varchar end_state
        varchar end_value
        varchar end_precision
        date end_earliest_day
        date end_latest_day
    }

    cv_skill_facts {
        bigint candidate_id PK,FK
        text canonical_key PK
        text display_name
        boolean known_alias
        boolean declared
        boolean needs_review
        jsonb contexts
    }

    cv_skill_occurrences {
        bigint id PK
        bigint candidate_id FK
        text canonical_key FK
        varchar context "declared_skill|employment|internship|apprenticeship|freelance|unknown_experience|project"
        varchar activity_id FK "NULL iff declared_skill"
        varchar activity_kind FK "experience|project"
        text evidence_pointer
        int evidence_block_id
        boolean needs_review
        varchar claim_flag "negated|aspirational_or_learning"
    }

    cv_languages {
        bigint id PK
        bigint candidate_id FK
        varchar occurrence_id
        text language_code
        text display_name
        boolean known_code
        varchar cefr_level "A1..C2 or NULL"
        text descriptive_level
        boolean has_conflict
        text name_pointer
        int name_block_id
    }

    cv_education {
        bigint id PK
        bigint candidate_id FK
        varchar record_id
        int section_index
        text qualification_label
        text institution_text
        text dates_raw
        jsonb evidence_refs
    }

    cv_certifications {
        bigint id PK
        bigint candidate_id FK
        varchar record_id
        int section_index
        text label
        text issuer_text
        text date_raw
        jsonb evidence_refs
    }
```

---

## 2. Step 03 → Relational Mapping & Ownership Invariants

| Table | Source in `cv_analyses.profile.extraction_v2` | Key Constraints & Guarantees |
|---|---|---|
| `cv_fact_sets` | `schema_version`, `model`, `normalized.{version,rules_version,issues}` | 1:1 with `cv_analyses`; deterministic `source_fingerprint` = SHA-256 of canonical `(draft, normalized)` JSON. |
| `cv_residences` | `normalized.residence` (strictly gated on `profile.location != null`) | Never promotes unapproved draft residence; work and school cities stay separate. |
| `cv_roles` | `normalized.titles[*]` & `normalized.titles[*].derived_signals[*]` | `origin='declared_title'` (`assertion_level='declared'`) vs `origin='derived_signal'` (`assertion_level='retrieval_signal_only'`, non-null `rule_id`). |
| `cv_activities` | `normalized.experiences[*]` + `normalized.projects[*]` | Composite PK `(candidate_id, activity_id)` + `UNIQUE (candidate_id, activity_id, activity_kind)` scopes reused local IDs (`exp_s0`, `proj_s1`) to their candidate. Stores conservative plausible day bounds (`start_earliest_day..start_latest_day`, `end_earliest_day..end_latest_day`) while keeping `ongoing` as `end_state='ongoing'` with `NULL` end dates (never storing today's date or summed months). |
| `cv_skill_facts` | `normalized.skills[*]` | Composite PK `(candidate_id, canonical_key)`; preserves both canonical aliases (`java`, `spring_boot`) and unknown literal skills (`raw:...`). |
| `cv_skill_occurrences` | `normalized.skills[*].occurrences[*]` | Composite FK `(candidate_id, canonical_key)` → `cv_skill_facts` AND composite FK `(candidate_id, activity_id, activity_kind)` → `cv_activities`. Enforces `declared_skill ⇒ activity_id IS NULL`, `project ⇒ activity_kind='project'`, experience contexts ⇒ `activity_kind='experience'`. Uses PostgreSQL 16 `UNIQUE NULLS NOT DISTINCT` to prevent duplicate `declared_skill` rows while allowing multiple independent observations. |
| `cv_languages` | `normalized.languages[*].occurrences[*]` | Preserves explicit CEFR `A1–C2` separately from `descriptive_level` (`"Courant"` stays `cefr_level IS NULL`); keeps conflicting rows (`has_conflict=true`). |
| `cv_education` | `normalized.education[*]` | Resolves `institution_text` and `dates_raw` from candidate's own `draft` refs without inferring degree equivalence. |
| `cv_certifications` | `normalized.certifications[*]` | Preserves `label`, `issuer_text`, `date_raw`, and `evidence_refs` without inferring certifications from skills. |

### Obsolete Tables Retired vs. Retained
- **Dropped in `V9__v2_normalized_facts.sql`**: `candidate_events`, `candidate_skills`, `candidate_identity_sources`, `candidate_embeddings` (obsolete 768-dim table). Legacy JPA entities (`CandidateEvent`, `CandidateSkill`, `CandidateIdentitySource`) were removed; `CandidateQueryService` and `CandidateSearchService` now read from the V2 tables while preserving all public REST DTOs.
- **Retained**: `candidates`, `cv_analyses`, `cv_passages` (4,096-dim `pgvector`), `conseiller_accounts`, `app_metadata`.

---

## 3. Focused Index Rationale

| Index | Access Pattern Served |
|---|---|
| `idx_cv_residences_city_key`, `idx_cv_residences_country_key` | Future SQL city/country filtering on approved residence. |
| `idx_cv_roles_candidate`, `idx_cv_roles_key_origin`, `idx_cv_roles_family` | Candidate detail lookup and role/signal filtering (`backend_compatible`, `full_stack`). |
| `idx_cv_activities_kind_rel`, `idx_cv_activities_work_city`, `idx_cv_activities_date_status` | Filtering confirmed `employment` vs `internship` vs `project`, work city lookup, and bounded/ongoing activity scans. |
| `idx_cv_skill_facts_key_candidate`, `idx_cv_skill_facts_display_lower` | Fast candidate lookup by canonical skill key or case-insensitive display name (`CandidateSearchService`). |
| `idx_cv_skill_occ_key_ctx_cand`, `idx_cv_skill_occ_cand_activity` | Context-scoped skill filtering (e.g., `canonical_key='java' AND context='employment'`) and activity-to-skill joins. |
| `idx_cv_languages_code_cefr`, `idx_cv_languages_candidate` | Language code + explicit CEFR filtering and candidate detail lookup. |
| `idx_cv_education_candidate`, `idx_cv_certifications_candidate`, `idx_cv_certifications_label_lower` | Candidate detail projection and certification label search. |

---

## 4. Transactional Persistence Boundary (`CandidateImportService` + `CvFactPersistenceService`)

- `CandidateImportService.save(jobId, pdfSha256, response)` remains the single `@Transactional` boundary:
  1. Inserts `candidates` (`saveAndFlush`), `cv_analyses`, and `cv_passages` (4,096 finite floats).
  2. Calls `CvFactPersistenceService.persistIfV2(candidateId, profile, blockIds)` in the **same transaction**.
  3. **Deliberate V1 vs. Broken V2**: If `profile.extraction_v2` is absent, basic V1 import succeeds with 0 `cv_fact_sets` rows. If `profile.extraction_v2` is present, `schema_version`, `model`, `draft`, and `normalized` are strictly required and every `json_pointer` + `block_id` is verified against the candidate's own `draft` and `blocks` before writing. Any failure rolls back the entire transaction atomically.

---

## 5. Operations: Routine Startup vs. One-Time Local Cleanup

### Routine Local Startup (V2 Selected for Local Acceptance)

```powershell
cd C:\Users\LENOVO\Desktop\sirh-intelligent
$env:CV_EXTRACTION_VERSION = "v2"
$env:CV_V2_MODEL = "deepseek/deepseek-v4.1-flash-1214"
$env:CV_V2_MAX_TOKENS = "16384"
docker compose up -d --build postgres ai-service backend
```

*(Default in `docker-compose.yml` remains `CV_EXTRACTION_VERSION=v1` unless explicitly set.)*

### One-Time Local V1 Data Cleanup (Development Only — NOT in Flyway or Startup)

Deletes **only** confirmed V1 candidates (and cascades their `cv_analyses` and `cv_passages`) without touching `conseiller_accounts`:

```powershell
cd C:\Users\LENOVO\Desktop\sirh-intelligent
docker compose exec -T postgres psql -U sirh -d sirh -c "DELETE FROM candidates WHERE id IN (SELECT candidate_id FROM cv_analyses WHERE NOT jsonb_exists(profile, 'extraction_v2'));"
```

> **Recovery note**: Deleted local development rows cannot be recovered by rolling back the application; restoring them requires a prior PostgreSQL backup.

### Re-initializing the Counselor Account After Any Full Local Reset

If you ever reset the local database completely, `ConseillerAuthService` (`ApplicationRunner`) automatically creates or syncs the counselor account on Spring Boot startup whenever `CONSEILLER_USERNAME` (default `conseiller`) and `CONSEILLER_PASSWORD` (≥ 12 characters, set in `.env`) are configured — never embed credentials in SQL scripts or Git.

---

## 6. Verification & Diagnostic Commands

```powershell
# 1. Verify cross-language Step 03 contract fixtures (zero drift)
cd C:\Users\LENOVO\Desktop\sirh-intelligent
.\ai-service\.venv\Scripts\python.exe ai-service\scripts\generate_step04_contract_fixtures.py --check

# 2. Run all Python AI-service tests (99 tests)
cd C:\Users\LENOVO\Desktop\sirh-intelligent\ai-service
.\.venv\Scripts\python.exe -m unittest discover -s tests -p "test_*.py" -v

# 3. Run read-only SQL diagnostics against local sirh DB
cd C:\Users\LENOVO\Desktop\sirh-intelligent
Get-Content database\verify_v2_facts.sql | docker compose exec -T postgres psql -U sirh -d sirh
```
