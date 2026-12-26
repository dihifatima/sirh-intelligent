# SIRH Intelligent — Database Schema Documentation (`V1` → `V10`)

> **Database Engine:** PostgreSQL 16 / 17 with **`pgvector`** extension  
> **Schema Management:** Flyway (`backend/src/main/resources/db/migration/V1` through `V10`)  
> **ORM Validation:** Hibernate `spring.jpa.hibernate.ddl-auto=validate`  
> **Active Tables:** 15 application tables (+ `flyway_schema_history`)

---

## 1. Architectural Overview

The SIRH Intelligent database is designed around a **three-layer V2 Hybrid Search architecture** that serves both **PDF CVs** (extracted with Docling + DeepSeek V4.1 Flash) and **LinkedIn profiles** (collected via Apify and normalized deterministically with zero LLM calls):

1. **Identity, Provenance & Auth Layer (`candidates`, `conseiller_accounts`, `enrichment_runs`)**  
   Stores deduplicated candidate identities (`job_id`, `pdf_sha256`, `provider_profile_id`), source provenance (`CV PDF` vs. `APIFY` LinkedIn), retention dates, recruiter accounts, and the Apify enrichment run ledger.
2. **Immutable Source & Vector Layer (`cv_analyses`, `cv_passages`)**  
   Preserves the exact grounded extraction snapshot (`profile` + `blocks` JSONB) and chunked searchable passages with **4096-dimensional unit embeddings** (`qwen/qwen3-embedding-8b`) for independent `pgvector` cosine similarity retrieval (`<=>`).
3. **Deterministic V2 Relational Fact Layer (`cv_fact_sets` + 8 child tables)**  
   A strictly constrained relational projection of `extraction_v2.normalized` (`cv_residences`, `cv_roles`, `cv_activities`, `cv_skill_facts`, `cv_skill_occurrences`, `cv_languages`, `cv_education`, `cv_certifications`). Every single row carries an **RFC 6901 JSON Pointer** and a **source `block_id`**, enabling deterministic SQL filtering, accurate duration arithmetic, three-state evidence evaluation (`SUPPORTED` / `UNKNOWN` / `CONTRADICTED`), and explainable AI verification without N+1 queries.

---

## 2. Entity-Relationship Diagram

```mermaid
erDiagram
    candidates ||--o| cv_analyses : "1:0..1 immutable extraction"
    cv_analyses ||--o{ cv_passages : "1:N 4096-d pgvector chunks"
    cv_analyses ||--o| cv_fact_sets : "1:0..1 V2 projection metadata"

    cv_fact_sets ||--o| cv_residences : "1:0..1 approved residence"
    cv_fact_sets ||--o{ cv_roles : "1:N declared titles & signals"
    cv_fact_sets ||--o{ cv_activities : "1:N experiences & projects"
    cv_fact_sets ||--o{ cv_skill_facts : "1:N deduplicated skills"
    cv_fact_sets ||--o{ cv_languages : "1:N explicit languages"
    cv_fact_sets ||--o{ cv_education : "1:N degrees & diplomas"
    cv_fact_sets ||--o{ cv_certifications : "1:N certifications"

    cv_skill_facts ||--o{ cv_skill_occurrences : "1:N skill provenance"
    cv_activities ||--o{ cv_skill_occurrences : "0..1:N activity-bound skills"

    conseiller_accounts {
        bigint id PK
        varchar username UK
        varchar password_hash
        boolean enabled
        timestamptz created_at
    }

    enrichment_runs {
        bigint id PK
        varchar status
        varchar provider
        text search_query
        text location
        int requested_profiles
        int found_profiles
        int imported_profiles
        int duplicate_profiles
        int skipped_profiles
        numeric cost_usd
        varchar apify_run_id
        text error
        timestamptz started_at
        timestamptz finished_at
        varchar created_by
    }

    candidates {
        bigint id PK
        uuid job_id UK
        varchar pdf_sha256 UK
        text full_name
        text email
        text phone
        text city
        varchar source
        text source_url
        varchar provider_profile_id UK
        varchar contact_status
        timestamptz retrieved_at
        date retention_until
        timestamptz created_at
    }

    cv_analyses {
        bigint candidate_id PK,FK
        jsonb profile
        jsonb blocks
        text embedding_model
        int embedding_dimensions
        timestamptz created_at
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
        varchar schema_version
        text extraction_model
        varchar normalization_version
        varchar rules_version
        varchar projection_version
        char_64 source_fingerprint
        jsonb issues
        timestamptz projected_at
    }

    cv_residences {
        bigint candidate_id PK,FK
        text city_key
        text city_display
        text city_pointer
        int city_block_id
        text country_key
        text country_display
        text country_pointer
        int country_block_id
    }

    cv_roles {
        bigint id PK
        bigint candidate_id FK
        varchar record_id
        varchar origin
        text role_key
        text normalized_text
        varchar role_family
        varchar rule_id
        varchar assertion_level
        text evidence_pointer
        int evidence_block_id
        jsonb supporting_refs
    }

    cv_activities {
        bigint candidate_id PK,FK
        varchar activity_id PK
        int section_index
        varchar activity_kind
        varchar relationship
        varchar contract_type
        varchar work_schedule
        text work_city_key
        text work_city_display
        varchar project_category
        text organization_or_project_name
        text position_text
        varchar date_range_status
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
        jsonb date_issue_codes
        jsonb evidence_refs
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
        varchar context
        varchar activity_id FK
        varchar activity_kind FK
        text evidence_pointer
        int evidence_block_id
        boolean needs_review
        varchar claim_flag
    }

    cv_languages {
        bigint id PK
        bigint candidate_id FK
        varchar occurrence_id
        text language_code
        text display_name
        boolean known_code
        varchar cefr_level
        text descriptive_level
        boolean has_conflict
        text name_pointer
        int name_block_id
        text level_pointer
        int level_block_id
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

## 3. Flyway Migration History (`V1` → `V10`)

| Version | Migration File | Purpose |
|---|---|---|
| **V1** | `V1__create_app_metadata.sql` | Creates `app_metadata` bootstrap table. |
| **V2** | `V2__create_candidates.sql` | Creates `candidates` + initial V1 tables (`candidate_events`, `candidate_skills`, `candidate_identity_sources`). |
| **V3** | `V3__candidate_job_id.sql` | Adds unique `job_id` (`UUID`) to `candidates` for idempotent async ingestion. |
| **V4** | `V4__enable_vector_extension.sql` | Enables `CREATE EXTENSION IF NOT EXISTS vector;` (`pgvector`). |
| **V5** | `V5__candidate_embeddings.sql` | Creates legacy 768-dim `candidate_embeddings` table (later retired in V9). |
| **V6** | `V6__create_conseiller_accounts.sql` | Creates `conseiller_accounts` for JWT recruiter authentication. |
| **V7** | `V7__cv_analysis.sql` | Creates `cv_analyses` (JSONB) and `cv_passages` with **`vector(4096)`** embeddings. |
| **V8** | `V8__candidate_pdf_sha256.sql` | Adds `pdf_sha256` with partial unique index for SHA-256 deduplication. |
| **V9** | `V9__v2_normalized_facts.sql` | **Drops the 4 obsolete V1 tables** (`candidate_events`, `candidate_skills`, `candidate_identity_sources`, `candidate_embeddings`) and creates the 9 V2 normalized fact tables (`cv_fact_sets` and children). |
| **V10** | `V10__candidate_source_and_enrichment.sql` | Adds LinkedIn/Apify provenance & retention columns to `candidates` and creates the `enrichment_runs` ledger. |

---

## 4. Detailed Table-by-Table Reference

### A. Core Identity, Auth & Enrichment Ledger

#### 1. `candidates`
Central registry for every candidate, whether imported from a PDF CV or enriched from LinkedIn via Apify.

| Column | Type | Constraints / Default | Purpose |
|---|---|---|---|
| `id` | `BIGINT` | `PK`, `GENERATED BY DEFAULT AS IDENTITY` | Internal candidate identifier. |
| `job_id` | `UUID` | `UNIQUE` (`uq_candidates_job_id`) | Idempotency key tying a candidate to its import job (or deterministic UUID of `apify:<urn>`). |
| `pdf_sha256` | `VARCHAR(64)` | `CHECK (~ '^[0-9a-f]{64}$')`, partial `UNIQUE` where `NOT NULL` | SHA-256 of raw PDF bytes (or `sha256("apify:" + urn)` for LinkedIn) preventing duplicate imports. |
| `full_name` | `TEXT` | Nullable | Extracted full name. |
| `email` | `TEXT` | Nullable | Real email extracted from CV or discovered by Apify (never fabricated). |
| `phone` | `TEXT` | Nullable | Phone number extracted from CV or LinkedIn. |
| `city` | `TEXT` | Nullable | Conservatively approved current residence city (`profile.location`). |
| `source` | `VARCHAR(32)` | Nullable | Provenance marker: `'APIFY'` for LinkedIn enrichment, `NULL` for PDF CV uploads. |
| `source_url` | `TEXT` | Nullable | Real LinkedIn profile URL (e.g. `https://www.linkedin.com/in/...`). |
| `provider_profile_id` | `VARCHAR(128)` | Partial `UNIQUE` where `NOT NULL` (`uq_candidates_provider_profile`) | External LinkedIn/Apify URN or URL identifier for provider deduplication. |
| `contact_status` | `VARCHAR(16)` | Nullable | `'DISCOVERED'` when a real email was found, `'MISSING'` when absent. |
| `retrieved_at` | `TIMESTAMPTZ` | Nullable | Timestamp of provider retrieval. |
| `retention_until` | `DATE` | Nullable | Data retention deadline (defaults to retrieval date + `enrichment.retention-months`). |
| `created_at` | `TIMESTAMPTZ` | `NOT NULL DEFAULT CURRENT_TIMESTAMP` | Row creation timestamp. |

---

#### 2. `conseiller_accounts`
Recruiter / counselor authentication table used by Spring Security + HS256 JWT issuance.

| Column | Type | Constraints / Default | Purpose |
|---|---|---|---|
| `id` | `BIGINT` | `PK`, `IDENTITY` | Account identifier. |
| `username` | `VARCHAR(100)` | `NOT NULL UNIQUE` | Login username (seeded from `CONSEILLER_USERNAME`). |
| `password_hash` | `VARCHAR(100)` | `NOT NULL` | BCrypt-hashed password. |
| `enabled` | `BOOLEAN` | `NOT NULL DEFAULT TRUE` | Account active flag. |
| `created_at` | `TIMESTAMPTZ` | `NOT NULL DEFAULT CURRENT_TIMESTAMP` | Account creation timestamp. |

---

#### 3. `enrichment_runs`
Audit and replay ledger for LinkedIn Apify enrichment jobs (`POST /api/enrichment/runs` and `/replay`).

| Column | Type | Constraints / Default | Purpose |
|---|---|---|---|
| `id` | `BIGINT` | `PK`, `IDENTITY` | Internal SIRH enrichment run ID. |
| `status` | `VARCHAR(16)` | `NOT NULL` | Lifecycle state: `QUEUED`, `RUNNING`, `SUCCEEDED`, `FAILED`. |
| `provider` | `VARCHAR(32)` | `NOT NULL` | `'APIFY'` (paid search) or `'APIFY_REPLAY'` (free dataset re-import). |
| `search_query` | `TEXT` | Nullable | LinkedIn search keywords (or replay label). |
| `location` | `TEXT` | Nullable | Optional LinkedIn location filter. |
| `requested_profiles` | `INTEGER` | `NOT NULL` | Requested max profile count. |
| `found_profiles` | `INTEGER` | Nullable | Profiles returned by Apify dataset. |
| `imported_profiles` | `INTEGER` | Nullable | Newly created V2 candidates in this run. |
| `duplicate_profiles` | `INTEGER` | Nullable | Profiles already present (matched by `provider_profile_id` or `pdf_sha256`). |
| `skipped_profiles` | `INTEGER` | Nullable | Profiles skipped (missing email when required, or no exploitable passages). |
| `cost_usd` | `NUMERIC(10, 4)` | Nullable | Billed Apify cost in USD (`0` for replays). |
| `apify_run_id` | `VARCHAR(64)` | Nullable | Remote Apify run ID used for free dataset replay. |
| `error` | `TEXT` | Nullable | Failure or partial-error summary. |
| `started_at` | `TIMESTAMPTZ` | `NOT NULL DEFAULT CURRENT_TIMESTAMP` | Run start timestamp (indexed `DESC` via `idx_enrichment_runs_started`). |
| `finished_at` | `TIMESTAMPTZ` | Nullable | Completion timestamp. |
| `created_by` | `VARCHAR(120)` | Nullable | Recruiter username who initiated the run. |

---

#### 4. `app_metadata`
Minimal bootstrap marker table (`id SMALLINT PK`, `initialized_at TIMESTAMPTZ`).

---

### B. Immutable Extraction & Semantic Vector Layer

#### 5. `cv_analyses`
One-to-one immutable snapshot of the extraction output for a candidate. Serves as the single source of truth for re-normalization and AI verification evidence loading.

| Column | Type | Constraints / Default | Purpose |
|---|---|---|---|
| `candidate_id` | `BIGINT` | `PK`, `FK → candidates(id) ON DELETE CASCADE` | Owning candidate. |
| `profile` | `JSONB` | `NOT NULL` | Full profile payload containing legacy fields plus `extraction_v2` (`schema_version`, `model`, `draft`, `normalized`). |
| `blocks` | `JSONB` | `NOT NULL` | Original verbatim Docling blocks (or synthetic `provider:<id>` blocks for LinkedIn) with `id`, `text`, `pages`, `docling_ref`. |
| `embedding_model` | `TEXT` | `NOT NULL` | Model identifier (`qwen/qwen3-embedding-8b`). |
| `embedding_dimensions` | `INTEGER` | `NOT NULL CHECK (embedding_dimensions = 4096)` | Hard guard enforcing 4096-dim vector compatibility. |
| `created_at` | `TIMESTAMPTZ` | `NOT NULL DEFAULT CURRENT_TIMESTAMP` | Analysis creation timestamp. |

---

#### 6. `cv_passages`
Chunked searchable passages embedded for independent `pgvector` semantic similarity search.

| Column | Type | Constraints / Default | Purpose |
|---|---|---|---|
| `id` | `BIGINT` | `PK`, `IDENTITY` | Passage ID. |
| `candidate_id` | `BIGINT` | `NOT NULL FK → cv_analyses(candidate_id) ON DELETE CASCADE` | Owning analysis (`idx_cv_passages_candidate`). |
| `ordinal` | `INTEGER` | `NOT NULL CHECK (ordinal >= 0)` | Deterministic chunk order (`UNIQUE(candidate_id, ordinal)`). |
| `section` | `TEXT` | `NOT NULL` | Indexed section kind (`experience`, `project`, or `skills`). |
| `text` | `TEXT` | `NOT NULL` | Verbatim chunk text (max ~1,600 chars) constructed from original blocks. |
| `page_refs` | `JSONB` | `NOT NULL` | Array of `{block_id, pages, docling_ref}` tracing the passage back to exact source blocks/pages. |
| `embedding` | `vector(4096)` | `NOT NULL` | L2-normalized 4096-dimensional `qwen/qwen3-embedding-8b` vector queried with cosine distance (`<=>`). |

> **Vector Index Note:** `pgvector` stores and performs exact cosine scans (`<=>`) on `vector(4096)` up to 16,000 dimensions without an HNSW index (which caps at 2,000 dims for float32 `vector`). Exact scan is fast and 100% recall-accurate for thousands of passages; at larger scale, a `halfvec(4096)` HNSW expression index can be added later without changing the column type.

---

### C. Deterministic V2 Normalized Fact Layer

All 9 tables below are projected atomically inside `CandidateImportService.save(...)` → `CvFactPersistenceService.persistIfV2(...)` in the same database transaction as `candidates`, `cv_analyses`, and `cv_passages`.

#### 7. `cv_fact_sets`
Parent provenance & version header for a candidate's V2 relational projection.

| Column | Type | Constraints / Default | Purpose |
|---|---|---|---|
| `candidate_id` | `BIGINT` | `PK`, `FK → cv_analyses(candidate_id) ON DELETE CASCADE` | Owning candidate. |
| `schema_version` | `VARCHAR(32)` | `NOT NULL` (non-blank) | Extraction contract version (currently `'cv_v2.1'`). |
| `extraction_model` | `TEXT` | `NOT NULL` (non-blank) | `'deepseek/deepseek-v4.1-flash-1214'` for PDFs, `'apify:linkedin-v2'` for LinkedIn. |
| `normalization_version` | `VARCHAR(16)` | `NOT NULL` | Step 03 normalizer version (`'1'`). |
| `rules_version` | `VARCHAR(16)` | `NOT NULL` | Normalization alias/rule dictionary version (`'1'`). |
| `projection_version` | `VARCHAR(16)` | `NOT NULL` | Java relational projection schema version (`'1'`). |
| `source_fingerprint` | `CHAR(64)` | `NOT NULL CHECK (~ '^[0-9a-f]{64}$')` | Canonical SHA-256 of `(draft, normalized)` used by `VerificationEvidenceLoader` to detect stale revisions. |
| `issues` | `JSONB` | `NOT NULL DEFAULT '[]'` | Normalization warnings/diagnostics (e.g. `ambiguous_numeric_date`, `residence_unconfirmed`). |
| `projected_at` | `TIMESTAMPTZ` | `NOT NULL DEFAULT CURRENT_TIMESTAMP` | Projection timestamp. |

---

#### 8. `cv_residences`
Stores **only** conservatively approved current residence (never inferred from a university, employer city, birthplace, or nationality).

| Column | Type | Constraints / Default | Purpose |
|---|---|---|---|
| `candidate_id` | `BIGINT` | `PK`, `FK → cv_fact_sets(candidate_id) ON DELETE CASCADE` | At most 1 approved residence per candidate. |
| `city_key` | `TEXT` | `NOT NULL` (non-blank) | Canonical city key (e.g. `marrakech`, `casablanca`, or `raw:...`). Indexed by `idx_cv_residences_city_key`. |
| `city_display` | `TEXT` | `NOT NULL` (non-blank) | Human display name (`Marrakech`, `Casablanca`). |
| `city_pointer` | `TEXT` | `NOT NULL CHECK (LIKE '/%')` | RFC 6901 JSON Pointer into `draft` (`/residence_city`). |
| `city_block_id` | `INTEGER` | `NOT NULL CHECK (>= 1)` | Source block ID where the city appears verbatim. |
| `country_key` | `TEXT` | Nullable | Canonical country key (`maroc`, `france`, …). Indexed by `idx_cv_residences_country_key`. |
| `country_display` | `TEXT` | Nullable | Human country name. |
| `country_pointer` | `TEXT` | Nullable, `LIKE '/%'` | RFC 6901 pointer (`/residence_country`). |
| `country_block_id` | `INTEGER` | Nullable, `>= 1` | Source block ID for country. |

**Constraint `chk_cv_residences_country_evidence`:** Enforces all-or-nothing integrity — either all 4 country fields are `NULL` or all 4 are populated with valid provenance.

---

#### 9. `cv_roles`
Stores both explicitly declared professional titles and rule-derived retrieval signals.

| Column | Type | Constraints / Default | Purpose |
|---|---|---|---|
| `id` | `BIGINT` | `PK`, `IDENTITY` | Row ID. |
| `candidate_id` | `BIGINT` | `NOT NULL FK → cv_fact_sets(candidate_id) ON DELETE CASCADE` | Owning candidate (`idx_cv_roles_candidate`). |
| `record_id` | `VARCHAR(64)` | `NOT NULL` | Deterministic title ID (`title_0`, …). |
| `origin` | `VARCHAR(32)` | `NOT NULL CHECK IN ('declared_title', 'derived_signal')` | Separates verbatim declared titles from derived role compatibility signals. |
| `role_key` | `TEXT` | `NOT NULL` | Normalized title text or signal key (e.g. `backend_compatible`). Indexed via `idx_cv_roles_key_origin`. |
| `normalized_text` | `TEXT` | Required when `origin = 'declared_title'` | Cleaned title text. |
| `role_family` | `VARCHAR(32)` | Nullable | Canonical family (`backend`, `frontend`, `fullstack`, `devops`, …). Indexed via `idx_cv_roles_family`. |
| `rule_id` | `VARCHAR(100)` | Required when `origin = 'derived_signal'` | Rule identifier that emitted the derived signal. |
| `assertion_level` | `VARCHAR(32)` | `NOT NULL CHECK IN ('declared', 'retrieval_signal_only')` | Prevents retrieval-only signals from being mistaken for exact declared titles. |
| `evidence_pointer` | `TEXT` | `NOT NULL CHECK (LIKE '/%')` | RFC 6901 pointer into `draft`. |
| `evidence_block_id` | `INTEGER` | `NOT NULL CHECK (>= 1)` | Source block ID. |
| `supporting_refs` | `JSONB` | `NOT NULL DEFAULT '[]'` | Additional supporting evidence references. |

**Uniqueness & Check:** `UNIQUE (candidate_id, origin, record_id, role_key)` and `chk_cv_roles_origin_fields` enforce strict separation between `declared_title` and `derived_signal`.

---

#### 10. `cv_activities`
Unified table for **professional experiences** and **projects**, carrying interval-bounded calendar dates so the SQL engine and verifier compute exact overlap-free durations without guessing missing days/months.

| Column | Type | Constraints / Default | Purpose |
|---|---|---|---|
| `candidate_id` | `BIGINT` | `PK (1/2)`, `FK → cv_fact_sets(candidate_id) ON DELETE CASCADE` | Owning candidate. |
| `activity_id` | `VARCHAR(64)` | `PK (2/2)` | Deterministic activity key (`exp_s1`, `proj_s4`, …). |
| `section_index` | `INTEGER` | `NOT NULL CHECK (>= 0)` | 0-based index into `draft.sections[]`. |
| `activity_kind` | `VARCHAR(20)` | `NOT NULL CHECK IN ('experience', 'project')` | Discriminator (`UNIQUE(candidate_id, activity_id, activity_kind)` enables typed composite FK from `cv_skill_occurrences`). |
| `relationship` | `VARCHAR(20)` | Experience only: `employment`, `internship`, `apprenticeship`, `freelance`, `unknown` | Distinguishes salaried employment from internships/freelance. |
| `contract_type` | `VARCHAR(20)` | Experience only: `cdi`, `cdd`, `permanent`, `fixed_term` | Explicit contract type if stated. |
| `work_schedule` | `VARCHAR(20)` | Experience only: `full_time`, `part_time` | Explicit schedule if stated. |
| `work_city_key` / `work_city_display` | `TEXT` | Experience only | Employer/mission city (kept strictly separate from `cv_residences`!). |
| `project_category` | `VARCHAR(20)` | Project only: `academic`, `personal`, `open_source`, `professional`, `unknown` | Project classification. |
| `organization_or_project_name` | `TEXT` | Nullable | Company name (experience) or project title (project). |
| `position_text` | `TEXT` | Nullable | Job title / role held. |
| `date_range_status` | `VARCHAR(20)` | `NOT NULL CHECK IN ('bounded', 'ongoing', 'incomplete', 'invalid')` | Overall parsed interval quality (`idx_cv_activities_date_status`). |
| `start_state` / `end_state` | `VARCHAR(20)` | `NOT NULL CHECK IN ('exact', 'ongoing', 'unknown', 'invalid')` | Endpoint validity (`start_state` cannot be `'ongoing'`). |
| `start_value` / `end_value` | `VARCHAR(10)` | Nullable (`YYYY`, `YYYY-MM`, or `YYYY-MM-DD`) | Normalized ISO-prefix representation of exact dates. |
| `start_precision` / `end_precision` | `VARCHAR(10)` | `year`, `month`, or `day` | Preserves original granularity. |
| `start_earliest_day` / `start_latest_day` | `DATE` | Required when `start_state = 'exact'` | Exact calendar day bounds (e.g. `2024` → `2024-01-01` .. `2024-12-31`) for guaranteed vs. possible month calculations. |
| `end_earliest_day` / `end_latest_day` | `DATE` | Required when `end_state = 'exact'` | Exact end day bounds (`earliest <= latest`). |
| `date_issue_codes` | `JSONB` | `NOT NULL DEFAULT '[]'` | Date-specific normalization warnings. |
| `evidence_refs` | `JSONB` | `NOT NULL DEFAULT '{}'` | Map of field names (`company_ref`, `position_ref`, `start_ref`, …) to `{json_pointer, block_id}`. |

**Key Constraints & Indexes:**
- `chk_cv_activities_kind_fields`: Experiences MUST have `relationship` and NO `project_category`; Projects MUST have `project_category` and NO employment fields.
- `chk_cv_activities_start_bounds` & `chk_cv_activities_end_bounds`: Guarantee date bounds are present if and only if state is `'exact'`, with `earliest_day <= latest_day`.
- Indexes: `idx_cv_activities_kind_rel(activity_kind, relationship, candidate_id)`, `idx_cv_activities_work_city`, `idx_cv_activities_date_status`.

---

#### 11. `cv_skill_facts`
Candidate-level deduplicated skill index (one row per `(candidate_id, canonical_key)`).

| Column | Type | Constraints / Default | Purpose |
|---|---|---|---|
| `candidate_id` | `BIGINT` | `PK (1/2)`, `FK → cv_fact_sets(candidate_id) ON DELETE CASCADE` | Owning candidate. |
| `canonical_key` | `TEXT` | `PK (2/2)` | Canonical key from `skill_aliases_v1.json` (e.g. `spring_boot`, `postgresql`, or `raw:...`). |
| `display_name` | `TEXT` | `NOT NULL` | Display label (`Spring Boot`, `PostgreSQL`). Indexed lowercased via `idx_cv_skill_facts_display_lower`. |
| `known_alias` | `BOOLEAN` | `NOT NULL` | `true` if matched in the curated alias dictionary, `false` if preserved as `raw:...`. |
| `declared` | `BOOLEAN` | `NOT NULL` | `true` if explicitly listed in a skills/summary section. |
| `needs_review` | `BOOLEAN` | `NOT NULL DEFAULT FALSE` | Flags ambiguous/partial mentions. |
| `contexts` | `JSONB` | `NOT NULL DEFAULT '[]'` | Distinct contexts where the skill appears for this candidate. |

**Index:** `idx_cv_skill_facts_key_candidate(canonical_key, candidate_id)` for fast skill lookups.

---

#### 12. `cv_skill_occurrences`
Granular provenance table tying **every skill mention** to either a declared skill list OR a **specific activity** (`experience` or `project`). This is the core relational defense against false positives (never letting the duration of an unrelated job count toward another technology!).

| Column | Type | Constraints / Default | Purpose |
|---|---|---|---|
| `id` | `BIGINT` | `PK`, `IDENTITY` | Occurrence ID. |
| `candidate_id` | `BIGINT` | `NOT NULL`, composite FKs | Owning candidate. |
| `canonical_key` | `TEXT` | `NOT NULL`, `FK(candidate_id, canonical_key) → cv_skill_facts` | Canonical skill key. |
| `context` | `VARCHAR(24)` | `NOT NULL CHECK IN ('declared_skill', 'employment', 'internship', 'apprenticeship', 'freelance', 'unknown_experience', 'project')` | Exact context of this mention. |
| `activity_id` | `VARCHAR(64)` | Nullable, composite `FK → cv_activities` | Owning activity (`NULL` iff `context = 'declared_skill'`). |
| `activity_kind` | `VARCHAR(20)` | Nullable, `CHECK IN ('experience', 'project')` | Must match the referenced activity's `activity_kind` via composite FK! |
| `evidence_pointer` | `TEXT` | `NOT NULL CHECK (LIKE '/%')` | Exact RFC 6901 pointer into `draft`. |
| `evidence_block_id` | `INTEGER` | `NOT NULL CHECK (>= 1)` | Source block ID. |
| `needs_review` | `BOOLEAN` | `NOT NULL DEFAULT FALSE` | Review flag. |
| `claim_flag` | `VARCHAR(32)` | Nullable, `CHECK IN ('negated', 'aspirational_or_learning')` | Prevents negated claims (*"sans expérience en PHP"*) or learning goals (*"en cours d'apprentissage"*) from counting as positive skills! |

**Constraints & Indexes:**
- `chk_cv_skill_occ_context_activity`: Guarantees `declared_skill` has `NULL` activity fields, `project` points strictly to `activity_kind = 'project'`, and experience contexts point strictly to `activity_kind = 'experience'`.
- `UNIQUE NULLS NOT DISTINCT (candidate_id, canonical_key, context, activity_id, evidence_pointer, evidence_block_id)`.
- Indexes: `idx_cv_skill_occ_key_ctx_cand(canonical_key, context, candidate_id)` (hot path for V2 SQL filtering!) and `idx_cv_skill_occ_cand_activity(candidate_id, activity_id)`.

---

#### 13. `cv_languages`
Explicitly declared spoken/written languages (never inferred from the language of the CV).

| Column | Type | Constraints / Default | Purpose |
|---|---|---|---|
| `id` | `BIGINT` | `PK`, `IDENTITY` | Row ID. |
| `candidate_id` | `BIGINT` | `NOT NULL FK → cv_fact_sets(candidate_id) ON DELETE CASCADE` | Owning candidate (`idx_cv_languages_candidate`). |
| `occurrence_id` | `VARCHAR(64)` | `NOT NULL` (`UNIQUE(candidate_id, occurrence_id)`) | Deterministic language occurrence ID. |
| `language_code` | `TEXT` | `NOT NULL` | ISO-like canonical code (`fr`, `en`, `ar`, `es`, or `raw:...`). |
| `display_name` | `TEXT` | `NOT NULL` | Display name (`Français`, `Anglais`, …). |
| `known_code` | `BOOLEAN` | `NOT NULL` | Whether matched in canonical language dictionary. |
| `cefr_level` | `VARCHAR(2)` | Nullable, `CHECK IN ('A1','A2','B1','B2','C1','C2')` | Explicit CEFR level only (descriptive words like *"couramment"* are never converted to C1). |
| `descriptive_level` | `TEXT` | Nullable | Verbatim descriptive proficiency (`Courant`, `Native or bilingual proficiency`, …). |
| `has_conflict` | `BOOLEAN` | `NOT NULL DEFAULT FALSE` | Flags conflicting levels for the same language. |
| `name_pointer` / `name_block_id` | `TEXT` / `INTEGER` | `NOT NULL` | Provenance for language name. |
| `level_pointer` / `level_block_id` | `TEXT` / `INTEGER` | Paired nullable (`chk_cv_languages_level_ref`) | Provenance for level wording. |

**Index:** `idx_cv_languages_code_cefr(language_code, cefr_level, candidate_id)`.

---

#### 14. `cv_education`
Explicitly stated degrees and academic programs.

| Column | Type | Constraints / Default | Purpose |
|---|---|---|---|
| `id` | `BIGINT` | `PK`, `IDENTITY` | Row ID. |
| `candidate_id` | `BIGINT` | `NOT NULL FK → cv_fact_sets(candidate_id) ON DELETE CASCADE` | Owning candidate (`idx_cv_education_candidate`). |
| `record_id` | `VARCHAR(64)` | `NOT NULL` (`UNIQUE(candidate_id, record_id)`) | Deterministic education record ID. |
| `section_index` | `INTEGER` | `NOT NULL CHECK (>= 0)` | Source section index. |
| `qualification_label` | `TEXT` | Nullable | Normalized degree / diploma label. |
| `institution_text` | `TEXT` | Nullable | School / university name. |
| `dates_raw` | `TEXT` | Nullable | Verbatim date span. |
| `evidence_refs` | `JSONB` | `NOT NULL DEFAULT '{}'` | Evidence pointers & block IDs. |

---

#### 15. `cv_certifications`
Explicitly stated technical or professional certifications.

| Column | Type | Constraints / Default | Purpose |
|---|---|---|---|
| `id` | `BIGINT` | `PK`, `IDENTITY` | Row ID. |
| `candidate_id` | `BIGINT` | `NOT NULL FK → cv_fact_sets(candidate_id) ON DELETE CASCADE` | Owning candidate (`idx_cv_certifications_candidate`). |
| `record_id` | `VARCHAR(64)` | `NOT NULL` (`UNIQUE(candidate_id, record_id)`) | Deterministic certification record ID. |
| `section_index` | `INTEGER` | `NOT NULL CHECK (>= 0)` | Source section index. |
| `label` | `TEXT` | `NOT NULL` (non-blank) | Certification title (`idx_cv_certifications_label_lower`). |
| `issuer_text` | `TEXT` | Nullable | Issuing organization (e.g. `AWS`, `Oracle`). |
| `date_raw` | `TEXT` | Nullable | Verbatim issue date. |
| `evidence_refs` | `JSONB` | `NOT NULL DEFAULT '{}'` | Evidence pointers & block IDs. |

---

## 5. How Data Flows Through the Schema

### 1. PDF CV Ingestion (`POST /api/cv/jobs`)
1. Spring validates PDF size/header and checks `candidates.pdf_sha256` for an existing candidate.
2. FastAPI (`POST /analyze-pdf`) runs Docling → DeepSeek V2 extraction → deterministic Step 03 normalization → Qwen 4096-d passage embeddings.
3. In **one ACID transaction**, `CandidateImportService.save(...)` writes:
   `candidates` → `cv_analyses` → `cv_passages` → `cv_fact_sets` → all 8 V2 fact child tables.

### 2. LinkedIn Enrichment (`POST /api/enrichment/runs` & `/replay`)
1. `EnrichmentService` inserts a `QUEUED` row in `enrichment_runs`, fetches profiles from Apify (or replays `apify_run_id` for $0), and deduplicates against `candidates.provider_profile_id` and `candidates.pdf_sha256`.
2. FastAPI (`POST /ingest-linkedin-v2`) maps each Apify JSON deterministically (0 LLM calls) into `ProfileDraftV2` → Step 03 normalization → Qwen 4096-d embeddings.
3. `EnrichmentWriter` calls the **exact same** `CandidateImportService.save(...)` and updates `candidates.source = 'APIFY'`, `source_url`, `provider_profile_id`, `contact_status`, `retrieved_at`, `retention_until`. LinkedIn profiles therefore populate **all V2 tables identically to PDF CVs**.

### 3. Hybrid V2 Search (`POST /api/candidates/search/v2`)
1. **Plan & Embed**: FastAPI produces a validated `SearchPlanV2` + 4096-d query hint vectors (outside any DB transaction).
2. **Coherent Read Snapshot (`REPEATABLE_READ`)**:
   - **SQL Branch (`SqlPlanCompiler`)**: Queries `cv_fact_sets`, `cv_residences`, `cv_roles`, `cv_activities`, `cv_skill_occurrences`, `cv_languages`, `cv_education`, and `cv_certifications` with parameterized three-state predicates (`SUPPORTED` / `UNKNOWN` / `CONTRADICTED`), including CTE-based overlap-free duration checks and same-activity joins via `cv_skill_occurrences.activity_id`.
   - **Semantic Branch (`SemanticRetrievalRepository`)**: Independently scans `cv_passages.embedding <=> :queryVector` across all eligible indexed candidates.
   - **Fusion**: Candidate-level UNION + Reciprocal Rank Fusion (`RRF`, `k = 60`).
3. **Batched Verification Load**: `VerificationEvidenceLoader` executes **one** batched query (`WHERE c.id = ANY(:ids)`) joining `candidates`, `cv_analyses`, and `cv_fact_sets` (verifying `source_fingerprint`) strictly before calling FastAPI `/verify-candidate-v2`.

---

## 6. Useful Diagnostic Queries

Check overall row counts and V2 coverage (see also `database/verify_v2_facts.sql`):

```sql
SELECT
    (SELECT count(*) FROM candidates) AS total_candidates,
    (SELECT count(*) FROM candidates WHERE source = 'APIFY') AS linkedin_candidates,
    (SELECT count(*) FROM cv_analyses) AS total_analyses,
    (SELECT count(*) FROM cv_fact_sets) AS projected_v2_fact_sets,
    (SELECT count(*) FROM cv_passages) AS total_passages,
    (SELECT count(*) FROM enrichment_runs) AS enrichment_runs;
```

Inspect one candidate's normalized V2 footprint:

```sql
SELECT
    c.id,
    c.full_name,
    COALESCE(c.source, 'CV_PDF') AS source,
    r.city_display AS approved_residence,
    fs.extraction_model,
    (SELECT count(*) FROM cv_activities a WHERE a.candidate_id = c.id) AS activities,
    (SELECT count(*) FROM cv_skill_facts sf WHERE sf.candidate_id = c.id) AS unique_skills,
    (SELECT count(*) FROM cv_languages l WHERE l.candidate_id = c.id) AS languages,
    (SELECT count(*) FROM cv_passages p WHERE p.candidate_id = c.id) AS passages
FROM candidates c
LEFT JOIN cv_fact_sets fs ON fs.candidate_id = c.id
LEFT JOIN cv_residences r ON r.candidate_id = c.id
ORDER BY c.id DESC;
```
