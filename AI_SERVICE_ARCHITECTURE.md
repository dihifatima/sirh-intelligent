# SIRH Intelligent — AI Service Architecture & Pipelines (`ai-service`)

> **Runtime:** Python 3.13, FastAPI, Pydantic v2 (`strict=True`, `extra="forbid"`), Docling, `httpx`  
> **LLM Model:** `deepseek/deepseek-v4.1-flash-1214` (via OpenRouter, structured JSON Schema `strict=True`, `temperature=0`, `reasoning.enabled=False`)  
> **Embedding Model:** `qwen/qwen3-embedding-8b` (4096-dimensional L2-normalized unit vectors via OpenRouter)  
> **Design Principle:** **Stateless, Evidence-First, Zero Hallucination.** The AI service never talks to PostgreSQL directly and never writes SQL. Every extracted CV fact, search criterion, and verification verdict must be grounded in verbatim source text.

---

## 1. Layered Package Architecture

`ai-service/app/` enforces a strict one-way layered structure:

```text
ai-service/app/
├── main.py                      # Uvicorn ASGI entrypoint (exports `app`)
├── api/                         # HTTP transport & routing only
│   ├── __init__.py              # FastAPI app factory
│   ├── health.py                # GET /health
│   ├── cv_routes.py             # POST /analyze-pdf, POST /ingest-linkedin-v2
│   └── search_routes.py         # POST /prepare-search-v2, /embed-search-v2, /verify-candidate-v2 (+ TTL cache)
├── core/                        # Shared infrastructure (config, pooled HTTP, PDF reader)
│   ├── config.py                # Env settings, OpenRouter URLs, model/token guardrails
│   ├── errors.py                # Controlled PipelineError
│   ├── llm_client.py            # Shared keep-alive httpx.Client + strict JSON Schema OpenRouter calls
│   ├── embedding_client.py      # Qwen3 4096-d batch-of-16 embedder + exponential backoff retries
│   └── pdf_reader.py            # Docling PDF parser -> verbatim numbered blocks[]
├── normalization/               # Pure deterministic rules shared by CV ingestion & Search planning
│   ├── models.py                # NormalizedProfileV1, DateRange, EvidenceRef, ExperienceBounds
│   ├── aliases.py               # Canonical skills, cities, countries, languages, roles, claim flags
│   ├── dates.py                 # Calendar-day interval parsing & overlap-free month arithmetic
│   └── data/skill_aliases_v1.json
├── cv/                          # CV & LinkedIn ingestion domain
│   ├── schemas.py               # EvidenceFact, ProfileDraftV2, SectionDraftV2
│   ├── prompts.py               # V2 CV extraction & corrective retry prompts
│   ├── extractor.py             # Single-pass DeepSeek extraction (+ max 1 sanitized retry)
│   ├── validator.py             # Literal substring & block-ownership validator
│   ├── normalizer.py            # Deterministic Step 03 normalizer & duration calculator
│   ├── adapter.py               # Conservative residence gate + V2 response projection
│   ├── passages.py              # Verbatim passage chunking (experience/project/skills)
│   └── linkedin_mapper.py       # Deterministic 0-LLM Apify LinkedIn JSON -> V2 pipeline
└── search/                      # Hybrid V2 search planning & candidate verification domain
    ├── planning/
    │   ├── schemas.py           # SearchPlanDraftV2, SearchPlanV2, PlanAtomV2, PlanGroupV2, Conditions
    │   ├── prompts.py           # Recruiter query system prompt + anti-loop clarification framing
    │   ├── durations.py         # Deterministic FR/EN duration parser & strict vs inclusive comparators
    │   ├── registry.py          # V9 capability registry mapping atom kinds to PostgreSQL tables
    │   ├── compiler.py          # Deterministic plan compiler, span grounder & anti-loop guardrails
    │   ├── planner.py           # Single-pass DeepSeek planner (+ max 1 sanitized retry)
    │   └── embeddings.py        # Qwen3 instruction-prefixed semantic hint embedder
    └── verification/
        ├── schemas.py           # VerifyCandidateV2Request/Response, verdicts, citations
        ├── evidence_catalog.py  # Per-candidate isolated evidence builder & PII scrubber
        ├── deterministic.py     # Pure Python Step 08 verifier (0 LLM calls when conclusive)
        ├── group_evaluator.py   # Three-valued AND/OR group evaluator & short-circuit router
        └── ai_verifier.py       # Selective single-candidate batched DeepSeek verifier + citation check
```

### Exposed HTTP Endpoints

| Method & Route | Caller | Purpose | LLM Calls | Embedding Calls |
|---|---|---|---|---|
| `GET /health` | Docker / Spring | Service liveness check | 0 | 0 |
| `POST /analyze-pdf` | Spring `CvJobService` | Full PDF CV → V2 normalized profile + 4096-d passages | 1 (max 2 on retry) | 1 batch (per 16 passages) |
| `POST /ingest-linkedin-v2` | Spring `EnrichmentService` | Apify LinkedIn JSON → V2 normalized profile + 4096-d passages | **0** | 1 batch |
| `POST /prepare-search-v2` | Spring `SearchPlanV2Client` | Natural-language query → validated `SearchPlanV2` (cached 5 min) | 1 (max 2 on retry; 0 on cache hit) | 0 |
| `POST /embed-search-v2` | Spring `SearchEmbeddingV2Client` | Embed mandatory semantic hints (cached 5 min) | 0 | 1 batch (0 on cache hit) |
| `POST /verify-candidate-v2` | Spring `VerificationExecutor` | Deterministic + selective AI verification for 1 candidate | **0** if deterministic; else 1 (max 2) | 0 |

---

## 2. Pipeline 1 — CV Extraction (`POST /analyze-pdf` & `/ingest-linkedin-v2`)

```mermaid
flowchart TD
    A["1. Upload PDF (<= 10 MiB, %PDF- header)"] --> B["2. Docling Parser (pdf_reader.py)"]
    B -->|"blocks[] = id, verbatim text, pages, docling_ref"| C["3. DeepSeek V4.1 Flash Extraction (extractor.py)"]
    C -->|"JSON Schema strict=True -> ProfileDraftV2"| D["4. Structural & Literal Substring Validation (validator.py)"]
    D -->|"Fail (attempt 1)"| C2["Sanitized Corrective Retry (max 1)"]
    C2 --> D
    D -->|"Pass"| E["5. Conservative Residence Gate (adapter.py)"]
    E --> F["6. Deterministic Normalization (normalizer.py + aliases.py + dates.py)"]
    F -->|"extraction_v2.draft + extraction_v2.normalized"| G["7. Passage Chunking (passages.py: experience, project, skills)"]
    G --> H["8. Qwen3 4096-d Embeddings (embedding_client.py, pooled HTTP + retry)"]
    H --> I["9. JSON Response -> Spring Boot ACID Persistence (V9/V10 tables)"]

    L["Apify LinkedIn JSON (/ingest-linkedin-v2)"] -->|"0 LLM calls (linkedin_mapper.py)"| D
```

### Step-by-Step Breakdown of CV Extraction

#### Step 1 — PDF Validation (`api/cv_routes.py`)
- Rejects non-PDF MIME types/extensions (`415`), files > **10 MiB** (`413`), and files missing the `%PDF-` magic header in the first 1,024 bytes (`422`).
- Writes the upload into an ephemeral temporary directory (`TemporaryDirectory`) automatically deleted after the request.

#### Step 2 — Document Parsing with Docling (`core/pdf_reader.py`)
- Docling parses layout, multi-column sections, lists, and tables into an ordered list of **immutable source blocks**:
  ```json
  {
    "id": 14,
    "text": "Développeur Java / Spring Boot — Stage chez ABC (Casablanca)\nJuin 2025 - Septembre 2025\nDéveloppement d'une API REST avec PostgreSQL",
    "pages": [1],
    "docling_ref": "#/texts/14"
  }
  ```
- **Why blocks matter:** Every downstream fact must reference one of these exact `block_id`s, guaranteeing end-to-end traceability back to the original PDF page.

#### Step 3 — Structured LLM Extraction (`cv/extractor.py` + `cv/prompts.py` + `cv/schemas.py`)
- Sends the numbered blocks to **`deepseek/deepseek-v4.1-flash-1214`** (`max_tokens=16384`, `temperature=0`, `reasoning.enabled=False`) using OpenRouter's `response_format.type = "json_schema"` (`strict=True`).
- **Core contract — `EvidenceFact`:** Every factual field in `ProfileDraftV2` is `{ "text": str, "block_id": int }` (never bare normalized strings!).
  - Valid: `{"text": "Juin 2025", "block_id": 14}`
  - Invalid: `{"text": "2025-06", "block_id": 14}` (normalization is **forbidden** during LLM extraction).
- `ProfileDraftV2` captures:
  - Identity: `name`, `email`, `phone`, `residence_city`, `residence_country`, `declared_titles[]`, `identity_block_ids[]`
  - Typed `sections[]` (`summary`, `experience`, `project`, `skills`, `education`, `languages`, `other`), each owning `block_ids[]` and structured payloads (`ExperienceDraftV2`, `ProjectDraftV2`, `declared_skills[]`, `languages[]`, `education[]`, `certifications[]`).
- **Forbidden from LLM output:** No `duration_months`, `total_years`, `seniority_level`, `normalized_employment_type`, or `is_current` — all derived deterministically in Step 6.

#### Step 4 — Strict Validation & Single Sanitized Retry (`cv/validator.py`)
Validates the parsed `ProfileDraftV2` against the original Docling `blocks[]`:
1. **Duplicate JSON key rejection** (`object_pairs_hook`) + strict Pydantic schema validation (`extra="forbid"`, `strict=True` — booleans rejected as ints).
2. **Block ownership rules:** Every `block_id` must exist; identity blocks are strictly disjoint from section blocks (sections may share a merged Docling block only when Docling merged two sections into one block).
3. **Literal substring grounding:** For **every single `EvidenceFact`** in the entire tree, `fact.text in block_lookup[fact.block_id]` MUST be `True` — if the LLM rewrote, translated, or hallucinated a single character, validation fails!
4. **Scope rules:** Contact fields (`name`, `email`, `phone`) must come from `identity_block_ids`; residence and declared titles may only come from identity or `summary` blocks (never from an employer or university block).
5. **Bounded corrective retry:** If Attempt 1 fails schema or source validation, Python sends **at most 1** sanitized correction turn (listing concise structural error messages without echoing raw CV text). Hard provider errors, refusals, or token-limit cutoffs abort immediately (`502`).
6. **Unassigned block preservation:** Any Docling block not claimed by the LLM is appended safely as a trailing `other` section so no CV text is silently lost.

#### Step 5 — Conservative Current-Residence Gate (`cv/adapter.py`)
`resolve_current_residence_city(draft, blocks)` decides whether `draft.residence_city` is safe to promote to `profile.location` and `normalized.residence`:
- Requires an **explicit current-residence phrase** in the cited identity/summary block (e.g. `Basé à Marrakech`, `Résidant à Casablanca`, `Localisation : Rabat`, `Living in Paris`).
- Rejects disqualifying contexts (`Originaire de`, `Né à`, `Nationalité`, `Mobilité`, `École`, `Université`, `Entreprise`) and conflicting multi-city mentions (`Marrakech / Casablanca`).
- If unconfirmed, `approved_location = None` (stored safely without polluting `cv_residences`).

#### Step 6 — Deterministic Normalization (`cv/normalizer.py` + `normalization/`)
Runs with **zero AI calls**, producing `extraction_v2.normalized` (`NormalizedProfileV1`, `version="1"`, `rules_version="1"`):
- **Skills (`aliases.py` + `skill_aliases_v1.json`):** Maps variants (`SpringBoot`, `Postgres`, `NextJS`, `C#`) to canonical keys (`spring_boot`, `postgresql`, `nextjs`, `csharp`), keeps unknown skills safely as `raw:<folded>`, preserves exact contexts (`declared_skill`, `employment`, `internship`, `apprenticeship`, `freelance`, `unknown_experience`, `project`), binds every activity skill to its exact `activity_id`, and detects `claim_flag` (`negated` or `aspirational_or_learning`).
- **Dates & Overlap-Free Duration Bounds (`dates.py`):** Parses FR/EN dates (`Juin 2025`, `2023-03`, `2022`, `Présent`, `Aujourd'hui`) into exact calendar-day bounds (`earliest_day`, `latest_day`) with `precision` (`year` / `month` / `day`) and `status` (`bounded` / `ongoing` / `incomplete` / `invalid`). Overlapping experiences are merged via interval union (`merge_day_intervals`) so **concurrent jobs or overlapping internships are never double-counted**.
- **Employment Signals:** Classifies `relationship` (`employment`, `internship`, `apprenticeship`, `freelance`, `unknown`), `contract_type` (`cdi`, `cdd`, `permanent`, `fixed_term`), and `work_schedule` (`full_time`, `part_time`) using word-boundary regexes (a plain job title never fabricates salaried status).
- **Languages:** Normalizes ISO codes (`fr`, `en`, `ar`, …) and parses **only explicit CEFR tokens** (`A1`–`C2`); descriptive proficiency (`Courant`, `Bilingue`, `Native or bilingual proficiency`) stays in `descriptive_levels`.
- **Roles:** Normalizes declared titles into `role_family` (`backend`, `frontend`, `fullstack`, `devops`, …) and emits rule-backed `retrieval_signal_only` signals (`backend_compatible`, etc.).
- **RFC 6901 Pointers:** Every normalized record stores `{ "json_pointer": "/sections/1/experience/technologies/0", "block_id": 14 }` pointing straight back into `extraction_v2.draft` and `blocks[]`.

#### Step 7 & 8 — Passage Chunking & 4096-d Embeddings (`cv/passages.py` + `core/embedding_client.py`)
- Builds verbatim chunks (≤ 1,600 chars) **only from `experience`, `project`, and `skills` sections** (identity/contact PII is excluded from vector search), attaching `page_refs: [{block_id, pages, docling_ref}]`.
- Embeds texts in batches of **16** via `qwen/qwen3-embedding-8b` over the shared keep-alive `httpx.Client`, with bounded exponential backoff + `Retry-After` retries (up to 4 attempts on `429/502/503/504`), validating exact dimension `4096` and L2-normalizing every vector.

#### Fast-Path: LinkedIn V2 Ingestion (`POST /ingest-linkedin-v2` — `cv/linkedin_mapper.py`)
Because Apify already returns structured JSON (`firstName`, `lastName`, `headline`, `location.parsed`, `experience[]`, `projects[]`, `education[]`, `certifications[]`, `skills[]`, `languages[]`):
- `build_linkedin_draft_and_blocks` builds synthetic grounded blocks (`docling_ref: "provider:<id>"`) + a strict `ProfileDraftV2` **in pure Python (0 DeepSeek calls)**.
- Feeds `(draft, blocks)` into the **exact same Steps 4 → 8** (`validate_extraction_references` → `adapt_v2_to_legacy_profile` → `normalize_profile_v2` → `build_passages` → `embed_texts`), returning the identical `/analyze-pdf` V2 contract (`extraction_v2.model = "apify:linkedin-v2"`).

---

## 3. Pipeline 2 — Query Analyzing & Planning (`POST /prepare-search-v2`)

```mermaid
flowchart TD
    Q["1. Recruiter Query + Optional Clarifications[] + force_ready"] --> C0{"TTL LRU Cache Hit? (5 min)"}
    C0 -->|"Hit (0 ms)"| OUT["Return SearchPlanV2"]
    C0 -->|"Miss"| Q1["2. Compose Effective Query & Anti-Loop Prompt (planner.py + prompts.py)"]
    Q1 --> L1["3. DeepSeek V4.1 Flash -> SearchPlanDraftV2 (strict JSON Schema)"]
    L1 --> V1["4. Deterministic Compiler & Grounding Validator (compiler.py)"]
    V1 -->|"Validation Error (attempt 1)"| L2["Sanitized Corrective Retry (max 1)"]
    L2 --> V1
    V1 -->|"needs_clarification"| CL["Return ClarificationV2 + structured_options[]"]
    V1 -->|"ready"| OUT2["Store in Cache & Return SearchPlanV2 (atoms, groups, semantic_hints)"]
    OUT2 --> E1["5. Spring Calls POST /embed-search-v2 -> Qwen3 4096-d Hint Vectors"]
```

### What Happens in Every Step of Query Analyzing

#### Step 1 — Cache Check & Effective Query Composition (`api/search_routes.py`, `search/planning/compiler.py`)
- Input validated (`1..1500` non-blank chars, max 5 `clarifications`, optional `force_ready`).
- Checks the thread-safe bounded TTL LRU cache (`128` entries, `300s` default TTL).
- If the recruiter already answered a clarification question (e.g., chose *"Emploi salarié uniquement"* or *"Peu importe le cadre"*), `compose_effective_query` appends confirmed options so every span remains literally groundable, while `_format_user_query_content` injects explicit `ANSWERED_CLARIFICATIONS` directives banning DeepSeek from re-asking those `reason_code`s.

#### Step 2 — Single-Pass Structured Draft Extraction (`search/planning/planner.py`)
- Calls `deepseek/deepseek-v4.1-flash-1214` (`max_tokens=4096`, `temperature=0`, `strict=True`) to produce a **`SearchPlanDraftV2`**:
  - `status`: `"ready"` or `"needs_clarification"`
  - `query_language`: `"fr"` or `"en"`
  - `clarification`: `{ reason_code, question, options[] }` (only when `status="needs_clarification"`)
  - `criteria[]`: raw draft items with `temp_id` (`c1`, `c2`, …), `kind`, `source_spans[]`, `subject`, `duration_text`, `duration_months`, `duration_comparison`, `activity_scopes[]`, `skill_evidence`, `location_relation`, `language_level_raw`, `negated`, `shared_activity_group`, etc.
  - `required_groups[]` and `preference_groups[]`: logical boolean structure referencing `temp_id`s.
- **Zero SQL generation:** DeepSeek never sees PostgreSQL table names or SQL syntax; any SQL leakage is actively rejected (`_SQL_LEAK_RE`).

#### Step 3 — Deterministic Compilation & Guardrails (`search/planning/compiler.py`)
The Python compiler never blindly trusts the LLM draft — it deterministically validates, canonicalizes, and compiles every piece into **`SearchPlanV2`**:

1. **Anti-Loop Clarification Guardrails:**
   - Rejects any draft trying to re-ask an already-answered `reason_code`.
   - Enforces `MAX_CLARIFICATION_ROUNDS = 2` and `force_ready = True` escape hatch.
   - Maps human option labels into deterministic `structured_options` (`value` directives such as `activity_scopes=employment,internship,apprenticeship,freelance,project_any`, `residence=require|ignore`, `pooling=combined|separate`).
2. **Exact Literal Span Grounding:**
   - Every criterion's `source_spans` must appear literally in the query and is resolved to exact `[start, end)` character offsets.
3. **Canonicalization Using Shared Step 03 Rules (`normalization/aliases.py`):**
   - Skills (`Java`, `Spring Boot`, `Postgres`, `Kotlin`) → exact `canonical_key` (`java`, `spring_boot`, `postgresql`, `raw:kotlin`) and `known_alias` flag.
   - Cities/countries → `city_key` (`marrakech`), `country_key`.
   - Languages → `language_code` (`fr`), explicit `cefr_level` (`B2`), and ordered allowed set (`["B2", "C1", "C2"]` for `gte`).
   - Roles → `role_family` (`backend`), `allowed_role_signals` (`["backend_compatible"]`).
4. **Deterministic Duration & Comparator Verification (`durations.py`):**
   - Independently parses every duration phrase (`au moins deux ans` → `months=24, comparison="gte"`, `plus de 3 ans` → `months=36, comparison="gt"`).
   - Rejects LLM attempts to weaken strict `>` to `>=`, or to drop an explicit query duration.
   - If the LLM mistakenly emits `experience_duration` on an undated practical-experience skill (e.g. *"Next.js avec expérience pratique"* with no number of months/years), the compiler deterministically downgrades it to a practical `skill` atom using the resolved `activity_scopes`.
   - Triggers `ambiguous_experience_scope` clarification if a duration has no explicit employment/internship/project scope (unless already clarified or `force_ready=True`).
5. **Atom Compilation & Registry Binding (`registry.py`):**
   - Assigns sequential deterministic atom IDs (`r1`, `r2`, …) and binds each atom to its exact:
     - `v9_target` (PostgreSQL fact table: `cv_roles`, `cv_residences`, `cv_activities`, `cv_skill_occurrences`, `cv_languages`, `cv_education`, `cv_certifications`, or `cv_passages`)
     - `evidence_policy` (`approved_residence`, `professional_employment`, `practical_activity`, `declared_skill`, `explicit_language`, `credential`, `semantic_passage`, …)
     - `retrieval_mode` (`structured_only`, `structured_with_verification`, `hybrid_structured_and_semantic`, `semantic_and_verification`)
6. **Logical Group Validation & Contradiction Detection:**
   - Compiles `required_groups` (`g1`, `g2`, …) and `preference_groups` (`p1`, …) in **Conjunctive-of-Disjunctive form**:
     - Outer list (`required_groups`) = **AND**
     - Inside each group, `any_of` = **OR** branches
     - Inside each branch, `all_of` = **AND** atom IDs
   - Detects unreachable atoms, duplicate IDs, same-branch skill contradictions (`Java` + `sans Java`), and conflicting duration bounds (`>= 36 months` AND `<= 12 months`).
7. **Semantic Hint Generation (`semantic_hints[]`):**
   - Builds concise, PII-free, positive search phrases linked to `(atom_ids, group_id, branch_index)` for `POST /embed-search-v2` (Spring later embeds **only mandatory `g*` hints**, never optional `p*` preference hints, to keep semantic recall clean).

---

## 4. Worked Example — How Query Analyzing Builds the Atom Form

### Input Recruiter Query
> *"Je cherche un développeur backend basé à Marrakech, avec au moins deux ans d'expérience salariée en Java ou en Kotlin. Français B2 minimum. Docker serait un plus."*

### Step A — How the Boolean Logic Decomposes
The query contains **4 mandatory groups (joined by AND)** and **1 optional preference group**:

```text
REQUIRED (all must hold):
  g1:  ( r1 )                 -> role: développeur backend
  AND
  g2:  ( r2 )                 -> residence: Marrakech
  AND
  g3:  ( r3 ) OR ( r4 )       -> (>= 24 months salaried Java) OR (>= 24 months salaried Kotlin)
  AND
  g4:  ( r5 )                 -> language: Français >= B2

PREFERENCES (ranking bonus only, never eliminates candidates):
  p1:  ( r6 )                 -> skill: Docker
```

Notice how **`g3`** represents `Java ou Kotlin` cleanly with **two separate OR branches** (`any_of: [{ all_of: ["r3"] }, { all_of: ["r4"] }]`) so 1 year of Java + 1 year of Kotlin is **never silently pooled** into 2 years unless the recruiter explicitly requested combined duration!

### Step B — Compiled `SearchPlanV2` Output (Actual Atom Form)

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
    { "id": "g1", "any_of": [ { "all_of": ["r1"] } ] },
    { "id": "g2", "any_of": [ { "all_of": ["r2"] } ] },
    { "id": "g3", "any_of": [ { "all_of": ["r3"] }, { "all_of": ["r4"] } ] },
    { "id": "g4", "any_of": [ { "all_of": ["r5"] } ] }
  ],
  "preference_groups": [
    { "id": "p1", "any_of": [ { "all_of": ["r6"] } ] }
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
    },
    {
      "id": "r2",
      "kind": "residence",
      "polarity": "positive",
      "source_spans": [{ "text": "basé à Marrakech", "start": 34, "end": 50 }],
      "evidence_policy": "approved_residence",
      "retrieval_mode": "structured_only",
      "v9_target": "cv_residences",
      "condition": {
        "type": "residence",
        "city_key": "marrakech",
        "city_display": "Marrakech",
        "country_key": null,
        "country_display": null
      }
    },
    {
      "id": "r3",
      "kind": "experience_duration",
      "polarity": "positive",
      "source_spans": [
        { "text": "au moins deux ans d'expérience salariée", "start": 57, "end": 96 },
        { "text": "Java", "start": 100, "end": 104 }
      ],
      "evidence_policy": "professional_employment",
      "retrieval_mode": "structured_with_verification",
      "v9_target": "cv_activities",
      "condition": {
        "type": "experience_duration",
        "subject_skill_key": "java",
        "subject_display": "Java",
        "subject_known_alias": true,
        "comparison": "gte",
        "months": 24,
        "allowed_relationships": ["employment"],
        "allowed_project_categories": [],
        "exclude_ambiguous_unknown": true,
        "activity_window_note": "associated_activity_window"
      }
    },
    {
      "id": "r4",
      "kind": "experience_duration",
      "polarity": "positive",
      "source_spans": [
        { "text": "au moins deux ans d'expérience salariée", "start": 57, "end": 96 },
        { "text": "Kotlin", "start": 111, "end": 117 }
      ],
      "evidence_policy": "professional_employment",
      "retrieval_mode": "structured_with_verification",
      "v9_target": "cv_activities",
      "condition": {
        "type": "experience_duration",
        "subject_skill_key": "raw:kotlin",
        "subject_display": "Kotlin",
        "subject_known_alias": false,
        "comparison": "gte",
        "months": 24,
        "allowed_relationships": ["employment"],
        "allowed_project_categories": [],
        "exclude_ambiguous_unknown": true,
        "activity_window_note": "associated_activity_window"
      }
    },
    {
      "id": "r5",
      "kind": "language",
      "polarity": "positive",
      "source_spans": [{ "text": "Français B2 minimum", "start": 119, "end": 138 }],
      "evidence_policy": "explicit_language",
      "retrieval_mode": "structured_only",
      "v9_target": "cv_languages",
      "condition": {
        "type": "language",
        "language_code": "fr",
        "display_name": "Français",
        "known_code": true,
        "cefr_level": "B2",
        "cefr_comparison": "gte",
        "ordered_allowed_cefr": ["B2", "C1", "C2"],
        "descriptive_level": null
      }
    },
    {
      "id": "r6",
      "kind": "skill",
      "polarity": "positive",
      "source_spans": [{ "text": "Docker serait un plus", "start": 140, "end": 161 }],
      "evidence_policy": "declared_skill",
      "retrieval_mode": "structured_only",
      "v9_target": "cv_skill_occurrences",
      "condition": {
        "type": "skill",
        "canonical_key": "docker",
        "display_name": "Docker",
        "known_alias": true,
        "allow_declared": true,
        "allowed_contexts": [
          "declared_skill", "employment", "internship",
          "apprenticeship", "freelance", "unknown_experience", "project"
        ],
        "version_constraint": null,
        "seniority_text": null,
        "requires_verification": false
      }
    }
  ],
  "shared_activity_constraints": [],
  "semantic_hints": [
    { "id": "h1", "text": "développeur backend", "atom_ids": ["r1"], "group_id": "g1", "branch_index": 0 },
    { "id": "h2", "text": "Java",                "atom_ids": ["r3"], "group_id": "g3", "branch_index": 0 },
    { "id": "h3", "text": "Kotlin",              "atom_ids": ["r4"], "group_id": "g3", "branch_index": 1 },
    { "id": "h4", "text": "Docker",              "atom_ids": ["r6"], "group_id": "p1", "branch_index": 0 }
  ]
}
```

### Anatomy of Every Atom (`PlanAtomV2`)

| Field | Meaning |
|---|---|
| `id` | Deterministic identifier (`r1`..`rN`) referenced inside `required_groups` / `preference_groups` / `semantic_hints`. |
| `kind` | One of: `role`, `skill`, `experience_duration`, `residence`, `language`, `education`, `certification`, `semantic_capability`. |
| `polarity` | `"positive"` (must match) or `"exclude"` (must NOT match, e.g. *"sans PHP"*). |
| `source_spans` | Exact literal slices `[{text, start, end}]` from `original_query` proving the recruiter asked for this atom. |
| `evidence_policy` | Rules governing what CV evidence is acceptable (e.g. `approved_residence`, `professional_employment`, `practical_activity`, `declared_skill`). |
| `retrieval_mode` | Tells Spring Boot whether to retrieve via SQL only, SQL + semantic hybrid, or semantic + AI verification. |
| `v9_target` | Exact V9 PostgreSQL table targeted by Spring Boot's `CriterionSqlCompiler`. |
| `condition` | Strongly typed discriminated payload (`type` matches `kind`) containing canonical Step 03 keys ready for parameterized SQL. |

### Step C — Nested AND / OR Example
For *"Compétences en (Java et Spring Boot) ou (Python et Django)"*:
- `atoms`: `r1` (`java`), `r2` (`spring_boot`), `r3` (`python`), `r4` (`django`)
- `required_groups`:
  ```json
  [
    {
      "id": "g1",
      "any_of": [
        { "all_of": ["r1", "r2"] },
        { "all_of": ["r3", "r4"] }
      ]
    }
  ]
  ```

---

## 5. Pipeline 3 — Semantic Hint Embedding (`POST /embed-search-v2`)

Executed by Spring Boot right after `POST /prepare-search-v2` returns `status = "ready"`:
1. Spring sends **only mandatory (`g*`) semantic hints** (max 32 hints, max 500 chars each).
2. `embed_search_hints_v2` deduplicates identical normalized hint texts and prepends the Qwen3 retrieval instruction:
   ```text
   Instruct: Given a recruitment search request, retrieve CV passages describing relevant professional experience, projects and technical skills.
   Query: <hint text>
   ```
3. Calls `qwen/qwen3-embedding-8b` in batches of 16 over the shared pooled `httpx.Client`, validates 4096 finite dimensions + L2 normalization, caches the response for 5 minutes, and returns `vectors` mapped by `hint.id`.

---

## 6. Pipeline 4 — Candidate Verification (`POST /verify-candidate-v2`)

After Spring Boot executes SQL filtering + `pgvector` semantic search + Reciprocal Rank Fusion (`RRF`, `k=60`) and loads candidate evidence in **one batched DB query**, Spring calls `POST /verify-candidate-v2` **one candidate at a time** (never mixing multiple candidates in one prompt!):

```mermaid
flowchart TD
    A["1. Single-Candidate Payload (plan, as_of, profile, blocks, allow_ai)"] --> B["2. Build Isolated Evidence Catalog & Scrub PII (evidence_catalog.py)"]
    B --> C["3. Pure Deterministic Verification (deterministic.py)"]
    C --> D["4. AND/OR Short-Circuit Routing (group_evaluator.py)"]
    D -->|"All mandatory groups settled OR allow_ai=false"| G["7. Final Candidate Status (0 LLM calls!)"]
    D -->|"Unresolved atoms remain & allow_ai=true"| E["5. Batched Single-Candidate DeepSeek Call (ai_verifier.py)"]
    E --> F["6. Strict Server-Side Citation & Scope Validation"]
    F -->|"Validation Fail (1 retry if budget allows)"| E
    F --> G
```

### What Happens in Every Step of Verification

1. **Isolated Evidence Catalog (`evidence_catalog.py`):**
   - Indexes the candidate's normalized facts and original CV/LinkedIn blocks into bounded segments (`s0`, `s1`, …) with exact `block_ids` and `pages`.
   - Scrubs candidate contact PII (`email`, `phone`) before any LLM call.
2. **Deterministic Verification First (`deterministic.py`):**
   - Evaluates structured criteria purely in Python using the candidate's `NormalizedProfileV1` and Step 03 overlap-free calendar-month duration calculator (`calculate_experience(..., as_of=as_of)`):
     - **Residence** (`approved_residence`), **Declared Skills** (with `negated`/`aspirational_or_learning` exclusion), **Explicit CEFR Languages**, **Exact Declared Titles**, and **Bounded Durations** (`guaranteed_months >= threshold` → `satisfied`; `possible_months < threshold` → `not_established`).
   - Authoritative deterministic verdicts (`satisfied` or `not_established`) are **locked** and can never be overridden by DeepSeek.
3. **Smart AND/OR Short-Circuit Routing (`group_evaluator.py`):**
   - Evaluates every branch and group under three-valued logic (`satisfied`, `uncertain`, `not_established`).
   - If a required group is already `not_established` (every branch failed deterministically), or an OR branch already succeeded deterministically, **0 AI calls are spent** on skipped branches or optional preferences!
   - When Spring runs Stage 1 (`allow_ai=false`), deterministic candidates finish immediately; only candidates with `needs_ai_review=true` advance to Stage 2 (running concurrently up to `maxConcurrency=6` in Spring).
4. **Selective Batched DeepSeek Verification (`ai_verifier.py`):**
   - Bundles all genuinely unresolved atoms for **one single candidate** into **one** DeepSeek V4.1 Flash completion (`strict=True`, `temperature=0`).
   - System prompt treats CV text as untrusted data (anti-prompt-injection) and forbids inferring durations, residence, credentials, or hiring recommendations.
5. **Strict Server-Side Citation Validation (`ai_verifier.py`):**
   - Every `satisfied` verdict from the LLM **must** cite at least one valid `evidence_id` from that candidate's catalog AND a non-empty **literal verbatim substring quote** found inside that exact segment.
   - Blocks negated claims (*"sans expérience en..."*) and internship/project misclassification when salaried employment is required.
   - Technical provider errors (`provider_timeout`, `provider_rate_limit`, `provider_http_error`) are kept strictly separate from negative candidate assessments (`not_matched`) so an outage never falsely rejects a qualified candidate.
6. **Final Candidate Status:**
   - `matched`: All mandatory groups `satisfied`
   - `needs_review`: No mandatory group failed, at least one is `uncertain`
   - `partial_match`: Some mandatory groups `satisfied`, at least one `not_established`
   - `not_matched`: Mandatory criteria `not_established`
   - `incomplete`: Assessment truncated or deferred by budget

---

## 7. Performance & Configuration Reference

| Env Variable | Default | Role |
|---|---|---|
| `OPENROUTER_API_KEY` | *(required)* | Loaded from environment, `ai-service/.env`, or repo root `.env`. |
| `CV_EXTRACTION_VERSION` | `v2` | Locks V2 evidence-grounded extraction. |
| `CV_V2_MODEL` | `deepseek/deepseek-v4.1-flash-1214` | Dated model ID for PDF CV extraction (`max_tokens=16384`). |
| `SEARCH_V2_MODEL` | `deepseek/deepseek-v4.1-flash-1214` | Dated model ID for query planning & candidate verification (`max_tokens=4096`). |
| `SEARCH_V2_CACHE_TTL_SECONDS` | `300` | In-memory LRU+TTL cache duration (seconds) for `/prepare-search-v2` and `/embed-search-v2` (`0` disables). |

**Built-in Latency Optimizations:**
- Shared thread-safe keep-alive `httpx.Client` pool (`max_connections=32`, `max_keepalive_connections=16`) reused across planning, embeddings, and concurrent verifications.
- Exponential backoff + `Retry-After` retry (`4` attempts) on OpenRouter embedding rate limits (`429/502/503/504`).
- Deterministic LinkedIn V2 ingestion (`0` LLM calls per profile) and deterministic-first verification (`0` LLM calls whenever structured facts settle the candidate).
