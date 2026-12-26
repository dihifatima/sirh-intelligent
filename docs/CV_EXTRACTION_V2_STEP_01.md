# SIRH Intelligent — V2 Enriched CV Extraction Schema & Evidence Contracts (STEP 01)

> **Scope**: STEP 01 of the V2 Hybrid Search Architecture.  
> **Status**: Isolated data contracts, deterministic reference validator, synthetic fixtures, JSON Schema, and offline unit tests. **Not wired into `/analyze-pdf` or any runtime endpoint.**

---

## 1. Purpose of the V2 Extraction Schema

The current V1 extraction pipeline (`ai-service/app/cv_mvp/pipeline.py`) extracts only three identity fields (`name`, `email`, `phone`) and groups Docling blocks into coarse sections (`summary`, `experience`, `project`, `skills`, `education`, `languages`, `other`). Because individual experiences, projects, technologies, languages, diplomas, certifications, and residence facts are not structured at ingestion time, the current search engine (`VerifiedSearchService`) must scan all indexed CVs and send every candidate's full profile to OpenRouter for LLM verification.

The **V2 extraction schema** (`ai-service/app/cv_v2/`) lays the data-contract foundation for future **hybrid candidate retrieval** (SQL filtering + pgvector semantic retrieval + deterministic verification + selective AI verification) while preserving SIRH Intelligent's core guarantee: **every extracted fact must be verbatim-grounded in an exact Docling source block**.

---

## 2. Differences Between V1 (`ProfileDraft`) and V2 (`ProfileDraftV2`)

| Dimension | V1 (`app.cv_mvp.pipeline.ProfileDraft`) | V2 (`app.cv_v2.models.ProfileDraftV2`) |
|---|---|---|
| **Identity fields** | Plain strings (`name`, `email`, `phone`); `location` is not extracted even though Spring's `CandidateImportService` reads `profile.location` | Field-level `EvidenceFact \| None` for `name`, `email`, `phone`, `residence_city`, `residence_country`, plus `declared_titles: list[EvidenceFact]` |
| **Section content** | `kind` + `block_ids` only (raw text concatenated later) | `kind` + `block_ids` + typed factual payloads (`experience`, `project`, `declared_skills`, `languages`, `education`, `certifications`) |
| **Field provenance** | Only checked via whitespace-normalized substring match for `name`/`email`/`phone` against concatenated identity blocks | Every single factual field carries `{text, block_id}` checked as a **literal substring** against its exact owning Docling block |
| **Cross-section leakage** | Not applicable (no structured fields per section) | Strictly blocked: e.g., technologies in Experience B or a Project cannot be cited inside Experience A; university/employer cities cannot establish residence |
| **Strict type checking** | Standard Pydantic v2 (`extra="forbid"`) | `ConfigDict(extra="forbid", strict=True)` — rejects booleans as ints, stringified ints, floats, missing required keys, and AI-derived fields (`duration_months`, `is_current`, etc.) |
| **Runtime status** | Active in `POST /analyze-pdf` (unchanged) | Isolated in `app/cv_v2/` (not imported by production endpoints) |

---

## 3. Explanation of Every New Model (`ai-service/app/cv_v2/models.py`)

All V2 models inherit from `StrictV2Model(BaseModel)` with `ConfigDict(extra="forbid", strict=True)`. All properties are explicitly required (no omitted keys, no mutable defaults); absent scalar values must be explicit `null` and absent collections must be `[]`.

- **`EvidenceFact`**: Reusable leaf contract `{text: str, block_id: int}`. Rejects empty/whitespace-only `text`, non-positive integers (`< 1`), booleans (`True`/`False`), strings, and floats. Preserves original spelling, accents, casing, and punctuation verbatim.
- **`ExperienceDraftV2`**: One professional experience or internship: `company`, `position`, `employment_type_raw`, `work_city`, `start_raw`, `end_raw` (all `EvidenceFact | None`), plus `technologies` and `responsibilities` (`list[EvidenceFact]`). Deliberately excludes AI-computed fields (`duration_months`, `total_years`, `seniority_level`, `normalized_employment_type`, `is_current`).
- **`ProjectDraftV2`**: One academic, personal, professional, or open-source project: `name`, `project_type_raw`, `start_raw`, `end_raw` (`EvidenceFact | None`), plus `technologies` and `activities` (`list[EvidenceFact]`).
- **`LanguageDraftV2`**: Explicitly mentioned language (`name: EvidenceFact`) with optional raw proficiency (`level_raw: EvidenceFact | None`), preserving raw wording (e.g., `"Courant"`, `"B2"`) without translating `"Courant"` to `"C1"`.
- **`EducationDraftV2`**: Degree/diploma entry (`qualification`, `institution`, `dates_raw`, all `EvidenceFact | None`) with a model validator requiring at least one non-null field.
- **`CertificationDraftV2`**: Explicit certification (`name: EvidenceFact`, `issuer: EvidenceFact | None`, `date_raw: EvidenceFact | None`).
- **`SectionDraftV2`**: Preserves the seven V1 `SectionKindV2` literals (`summary`, `experience`, `project`, `skills`, `education`, `languages`, `other`), requires `block_ids` (`min_length=1`), and enforces cross-field payload rules via `@model_validator(mode="after")`.
- **`ProfileDraftV2`**: Root extraction contract containing identity facts, `residence_city`, `residence_country`, `declared_titles`, `identity_block_ids`, and `sections`.
- **`profile_draft_v2_json_schema()`**: Generates and returns `ProfileDraftV2.model_json_schema()` (exported snapshot available at `ai-service/app/cv_v2/profile_draft_v2.schema.json`).

---

## 4. Complete Sample Extraction

Synthetic French-language fixtures are stored at:
- `ai-service/tests/fixtures/cv_v2/example_blocks.json` (12 Docling-style blocks; block 12 `"Centres d'intérêt : lecture"` intentionally left unassigned)
- `ai-service/tests/fixtures/cv_v2/example_draft.json` (complete grounded `ProfileDraftV2` JSON)

Excerpt of the validated extraction (`example_draft.json`):

```json
{
  "name": { "text": "Salma Exemple", "block_id": 1 },
  "email": { "text": "salma@example.invalid", "block_id": 3 },
  "phone": null,
  "residence_city": { "text": "Marrakech", "block_id": 2 },
  "residence_country": { "text": "Maroc", "block_id": 2 },
  "declared_titles": [{ "text": "Développeuse Full Stack", "block_id": 2 }],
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
          { "text": "Java", "block_id": 4 },
          { "text": "Spring Boot", "block_id": 6 },
          { "text": "PostgreSQL", "block_id": 6 }
        ],
        "responsibilities": [
          { "text": "Développement d'une API REST avec Spring Boot et PostgreSQL.", "block_id": 6 }
        ]
      },
      "project": null,
      "declared_skills": [],
      "languages": [],
      "education": [],
      "certifications": []
    }
  ]
}
```

Running `validate_extraction_references(draft, blocks)` returns `[12]` (preserving the unassigned block without mutating `blocks`).

---

## 5. Field-Level Evidence Mechanism

Every extracted fact is an `EvidenceFact(text=..., block_id=...)`:
- The extraction model must copy the exact contiguous substring from Docling block `block_id` (e.g., `"Juin 2025"`, **not** `"2025-06"`).
- Special characters in technology names (`C++`, `C#`, `.NET`, `Node.js`, `Next.js`, `CI/CD`, `HTML5`, `PostgreSQL`) and French accents/punctuation are preserved verbatim.
- Multiple facts within the same section may legitimately cite the same block ID (e.g., `company`, `position`, `employment_type_raw`, and `work_city` all referencing block 4).
- Distinction between declared skills (`skills`/`summary` → `declared_skills`), employment/internship technologies (`experience.technologies`), and project technologies (`project.technologies`) is preserved structurally.

---

## 6. Section Ownership Rules

### Cross-Field Section Matrix (`SectionDraftV2`)

| `kind` | `experience` | `project` | `declared_skills` | `languages` | `education` | `certifications` |
|---|---|---|---|---|---|---|
| `experience` | **Required** | `null` | `[]` | `[]` | `[]` | `[]` |
| `project` | `null` | **Required** | `[]` | `[]` | `[]` | `[]` |
| `skills` | `null` | `null` | Allowed | `[]` | `[]` | `[]` |
| `languages` | `null` | `null` | `[]` | Allowed | `[]` | `[]` |
| `education` | `null` | `null` | `[]` | `[]` | Allowed | Allowed |
| `summary` | `null` | `null` | Allowed | Allowed | `[]` | `[]` |
| `other` | `null` | `null` | `[]` | `[]` | `[]` | Allowed |

### Global Block Ownership (`validate_extraction_references`)
- Every block ID in `identity_block_ids` must be unique and exist in `blocks`.
- Every section's `block_ids` must be non-empty, internally unique, and exist in `blocks`.
- `identity_block_ids` and all `section.block_ids` must be **strictly disjoint** (a block cannot be owned by both identity and a section, nor by two different sections).
- Unassigned blocks are never discarded; their sorted IDs are returned for preservation in a future `"other"` section during reconstruction.

---

## 7. Missing-Information Handling

- Unavailable scalar fields (`phone`, `work_city`, `start_raw`, `end_raw`, `level_raw`, `issuer`, etc.) **must be `null`** — never guessed or defaulted.
- A missing `end_raw` does **not** imply ongoing employment; ongoing jobs must preserve explicit CV wording (`"Présent"`, `"Present"`, `"Aujourd'hui"`, `"Current"`).
- Absent list items (`declared_titles`, `technologies`, `responsibilities`, `activities`, `declared_skills`, `languages`, `education`, `certifications`) **must be `[]`**.
- Spoken languages are never inferred from the CV's language; certifications are never inferred from skills (and `certifications` is structurally forbidden inside `skills` sections).

---

## 8. Structural Validation Rules (`ai-service/app/cv_v2/validation.py`)

`validate_extraction_references(draft: ProfileDraftV2, blocks: list[dict]) -> list[int]` enforces:

1. **Block Integrity**: Non-empty `blocks` list; every entry is a dict with a strict positive integer `id`, no duplicate IDs, non-empty string `text`, and valid positive-int `pages` when present. Input `blocks` are never mutated.
2. **Disjoint Block Ownership**: Unique IDs within `identity_block_ids` and each `section.block_ids`, zero overlap across owners, and all referenced IDs exist.
3. **Field-Level Literal Grounding**: Every non-null `EvidenceFact` must satisfy `fact.block_id in allowed_block_ids` AND `fact.text in lookup[fact.block_id]` (exact substring match).
4. **Scoped Identity & Residence Rules**:
   - `name`, `email`, `phone` → restricted to `identity_block_ids`.
   - `residence_city`, `residence_country`, `declared_titles` → restricted to `identity_block_ids | summary_block_ids` (blocks owned by `education`, `experience`, `project`, `skills`, `languages`, or `other` are rejected).
5. **Scoped Section Evidence**: Every fact inside a section (`experience`, `project`, `declared_skills`, `languages`, `education`, `certifications`) must reference a `block_id` owned by that exact section — preventing cross-experience or project-to-employment technology leakage.
6. **Safe Errors**: Raises `ExtractionValidationError(ValueError)` with structural messages only (field names and block IDs); never echoes CV text, contact details, or API keys.

---

## 9. Responsibilities: AI vs. Python

| Concern | AI Model Responsibility (Future STEP 02) | Deterministic Python Responsibility |
|---|---|---|
| Block classification & span selection | Group blocks into identity/sections and copy verbatim text spans with `block_id` | Reject invalid JSON, wrong types, unknown fields, disallowed section payloads |
| Provenance & leakage prevention | None (untrusted output) | Verify disjoint ownership, literal substring match, and section-scope boundaries |
| Unassigned blocks | May omit irrelevant blocks | Detect and return unassigned IDs for lossless preservation |
| Date parsing, durations, seniority, skill aliases, employment normalization | **Forbidden** (fields rejected by schema) | Deterministic computation in STEP 03 |
| Semantic residence verification (residence vs. birthplace/nationality) | Copy raw text from identity/summary | Structural block scoping in STEP 01; semantic verification in later step |

---

## 10. Known Limitations & JSON Schema Considerations

1. **Single Contiguous Span per `EvidenceFact`**: An `EvidenceFact` references one `block_id` and one contiguous substring. If Docling splits a single fact (e.g., a long responsibility or split title) across two blocks, it cannot be merged into one `EvidenceFact`. Original Docling blocks remain preserved for future multi-span support.
2. **Structural vs. Semantic Residence Validation**: `validate_extraction_references` guarantees that `residence_city` / `residence_country` literally appear in an identity or summary block (and never in university or employer blocks), but cannot yet distinguish `"Né à Marrakech"` (birthplace) or `"Nationalité marocaine"` from current residence. Semantic residence validation will be added later.
3. **JSON Schema & OpenRouter Strict Structured Outputs**:
   - Generated schema size (`ai-service/app/cv_v2/profile_draft_v2.schema.json`): ~10 KB (468 lines), with `$defs` for 7 nested models, `additionalProperties: false`, and all keys listed in `required`.
   - Cross-field constraints (e.g., `kind == "experience"` requiring non-null `experience`, and `EducationDraftV2` requiring at least one non-null field) are enforced by Pydantic Python validators rather than JSON Schema `if/then` keywords, keeping the JSON Schema simpler for provider support.
   - Some strict OpenRouter/provider backends restrict numeric/string JSON Schema keywords (`minimum`, `minLength`, `minItems`) or deeply nested `anyOf` + `$ref` combinations. **Live OpenRouter compatibility has NOT been tested in STEP 01** and must be verified empirically in STEP 02.
4. **Output Token Budget (`max_tokens=4096`)**:
   - The current V1 `openrouter_completion()` call uses `max_tokens=4096`. For long multi-page CVs (up to 24,000 characters), verbose V2 JSON containing repeated `{"text": ..., "block_id": ...}` objects and all empty fields (`"declared_skills": []`, etc.) on every section could approach or exceed 4,096 output tokens, triggering `finish_reason == "length"`.
   - Future STEP 02 options to mitigate this (without changing V1 today): raising `max_tokens` for V2 calls, adopting a two-pass extraction (Pass 1: section grouping like V1; Pass 2: per-section structured extraction), or using a more compact wire format mapped into `ProfileDraftV2`.

---

## 11. Commands for Running Tests

Run from `ai-service/`:

```powershell
# Run only V2 tests
python -m unittest discover -s tests -p "test_cv_v2_*.py" -v

# Run the complete AI-service test suite (V1 + V2)
python -m unittest discover -s tests -p "test_*.py" -v

# Regenerate / verify JSON Schema
python -c "import json; from app.cv_v2 import profile_draft_v2_json_schema; print(len(json.dumps(profile_draft_v2_json_schema())))"

# Lint check matching CI (when ruff is installed)
ruff check . --select E9,F63,F7,F82
```

All V2 tests run 100% locally with zero network calls, zero OpenRouter credits, zero Docling model downloads, and zero database dependencies.

---

## 12. Future Integration Roadmap (Not Implemented in STEP 01)

- **STEP 02 — AI Extraction Prompt & Pipeline Integration**: Design the V2 DeepSeek extraction prompt, verify OpenRouter strict JSON Schema compatibility and token budgets, wire optional V2 extraction alongside V1 reconstruction (preserving unassigned blocks as `"other"`), and add mocked integration tests.
- **STEP 03 — Deterministic Normalization & Calculations**: Parse raw French/English dates (`start_raw`, `end_raw`, `"Présent"`), compute experience durations with overlap merging, normalize employment types (`Stage` vs. `CDI`/`CDD`/freelance), normalize skill aliases (`React.js` → `react`), normalize language proficiency, and enforce semantic residence rules.
- **STEP 04 — Database Schema Evolution & Persistence**: Introduce Flyway migrations for structured candidate facts (experiences, projects, grounded skills, languages, education, certifications, residence), extend Spring Boot's `CandidateImportService`, and connect hybrid SQL + pgvector retrieval.

---

## 13. Backward Compatibility with the Existing Pipeline

STEP 01 makes **zero changes** to:
- `ai-service/app/api.py`, `ai-service/app/main.py`, `ai-service/app/cv_mvp/pipeline.py`, `ai-service/app/cv_mvp/verification.py`
- Existing V1 `ProfileDraft`, prompts, OpenRouter configuration, passage chunking, or 4,096-dim embeddings
- Spring Boot backend, Flyway migrations, PostgreSQL schema, Docker Compose, or Next.js frontend

No production endpoint imports `app.cv_v2`.
