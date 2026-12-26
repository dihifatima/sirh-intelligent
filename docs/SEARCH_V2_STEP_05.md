# SIRH Intelligent — Intelligent Recruiter Query Understanding (STEP 05)

> **Scope**: STEP 05 of the V2 Hybrid Search Architecture.  
> **Internal Endpoint**: `POST /prepare-search-v2` (FastAPI `ai-service`, isolated from production search).  
> **Schema Version**: `search_plan.v2` | **Prompt Version**: `2026-12-25.v1` | **Default Model**: `deepseek/deepseek-v4.1-flash-1214`.

---

## 1. Purpose & Strict Boundaries

STEP 05 converts a French or English natural-language recruiter query into a single **validated, versioned search plan** (`SearchPlanV2`) that preserves logical grouping, preferences, durations, activity scopes, exclusions, shared-activity bindings, and literal source evidence.

- **Does**: Single-completion V2 intent extraction (`SearchPlanDraftV2`) → deterministic Python compilation, Step 03 canonicalization, duration parsing, ambiguity enforcement, and V9 target mapping → typed Spring Boot deserialization & validation (`SearchPlanV2Client`).
- **Does NOT** (deferred to STEP 06+): Generate or execute SQL, query candidates, generate Qwen embeddings, score/rank candidates, call `/verify-candidate`, or modify existing `/prepare-search` or frontend search routes.

---

## 2. API Contract (`POST /prepare-search-v2`)

### Request (Strict, `extra="forbid"`)
```json
{
  "query": "Je cherche un développeur backend basé à Marrakech, avec au moins deux ans d'expérience salariée en Java ou en Kotlin. Français B2 minimum. Docker serait un plus."
}
```
- `query`: `1`–`1500` non-blank characters. Exact original string is preserved unmodified for literal source-span verification.
- Invalid/blank/oversized payloads or extra fields return HTTP `422` without calling OpenRouter.

### Response Outcomes
| Outcome | HTTP | Contract |
|---|---|---|
| `status = "ready"` | `200` | `clarification: null`, `1..16` `required_groups`, `0..16` `preference_groups`, `1..32` `atoms`, `0..N` `shared_activity_constraints`, `0..N` `semantic_hints` (positive, branch-scoped). |
| `status = "needs_clarification"` | `200` | `clarification: {reason_code, question, options}` in the query language; `required_groups`, `preference_groups`, `atoms`, `shared_activity_constraints`, and `semantic_hints` are all `[]`. |
| Config error | `500` | Invalid `SEARCH_V2_MODEL` or `SEARCH_V2_MAX_TOKENS`. |
| Provider / validation error | `502` | Hard OpenRouter failure, refusal, length cutoff, or repeated invalid output after 1 corrective retry. Never disguised as clarification or empty match. |

### OpenRouter Transport & Call Bounds
- Model default: `deepseek/deepseek-v4.1-flash-1214` (override via `SEARCH_V2_MODEL`, independent of `CV_EXTRACTION_VERSION` and legacy `OPENROUTER_MODEL`).
- Settings: `temperature = 0`, `stream = false`, `reasoning = {"enabled": false}`, strict JSON Schema (`strict = true`), `provider = {"require_parameters": true}`, `max_tokens = 4096` (bounded `1024..8192`).
- Call budget: **1 completion** for any valid `ready` or valid `needs_clarification` response; **at most 1 sanitized corrective retry** on structural/grounding validation failure; **0 retries** on transport failure, refusal, filtering, or `finish_reason == "length"`.

---

## 3. Grouping, Atoms, Evidence Spans & V9 Capability Registry

### Logical Grouping
- `required_groups` are joined by **AND** (`g1`, `g2`, …).
- Each group's `any_of` holds **OR** branches; each branch's `all_of` holds **AND** atom IDs (`r1`, `r2`, …).
- `preference_groups` (`p1`, `p2`, …) use the exact same structure; a preference group counts once even if multiple alternatives match later.
- Complexity bounds: max `32` atoms, `16` required groups, `16` preference groups, `8` branches per group (exceeding bounds triggers `complexity_limit_exceeded` clarification).

### Unicode Code-Point Span Convention (Python ↔ Java)
`SourceSpanV2.{start, end}` are **0-based Unicode code-point indices** (`start` inclusive, `end` exclusive) into `original_query`:
- Python: `original_query[span.start : span.end] == span.text`
- Java: `originalQuery.substring(originalQuery.offsetByCodePoints(0, span.start()), originalQuery.offsetByCodePoints(0, span.end())).equals(span.text())`

This guarantees exact alignment on accented French characters (`é`, `à`, `ô`, `’`) and surrogate pairs.

### Server-Controlled V9 Registry & Step 03 Canonicalizer Reuse
The LLM never selects tables, columns, joins, or SQL fragments. Python reuses `app.cv_v2.aliases` directly (zero second dictionary) and attaches authoritative V9 metadata:

| Atom `kind` | `v9_target` | Step 03 Canonicalizer Reused | Key Safeguards |
|---|---|---|---|
| `residence` | `cv_residences` | `normalize_city_name` / `normalize_country_name` | Approved residence only (`Marrakesh` → `marrakech`); `from <city>`, `Poste à …`, and `originaires de …` force clarification. |
| `role` | `cv_roles` | `normalize_title_and_signals` | Practical roles keep `requires_activity_evidence = true` + derived retrieval signals (`backend_compatible`); explicit exact titles forbid derived signals. Non-IT roles (`Comptable`) keep `role_family = null`. |
| `skill` | `cv_skill_occurrences` | `normalize_skill_name` (`skill_aliases_v1.json`) | Exact punctuation preserved (`java` ≠ `javascript`, `c` ≠ `cpp` ≠ `csharp`, `dotnet` ≠ `aspnet_core`, `react` ≠ `react_native`, `sql` ≠ `postgresql`, unknown → `raw:<folded>`). Explicit versions (`Java 21`, `.NET 8`) kept in `version_constraint` with `requires_verification = true`. Supports `polarity = "exclude"`. |
| `experience_duration` | `cv_activities` | `normalize_skill_name` + `durations.py` | Binds subject, strict/inclusive comparator (`gte`/`gt`/`lte`/`lt`), exact integer months, and explicit scopes (`employment`, `internship`, `apprenticeship`, `freelance`, `project_*`). Ambiguous scope (`2 ans de Java`) or conflicting bounds (`min 36, max 12`) force clarification. Never rounds fractional months. |
| `language` | `cv_languages` | `normalize_language_name` / `normalize_language_proficiency` | Explicit CEFR (`B2` minimum → `["B2","C1","C2"]`) kept distinct from descriptive fluency (`"couramment"` → `cefr_level = null`). |
| `education` | `cv_education` | `normalize_education_label` | `no_automatic_equivalence = true`. |
| `certification` | `cv_certifications` | `normalize_certification_label` | `requires_explicit_credential = true` (skills never satisfy credentials). |
| `semantic_capability` | `cv_passages` | Grounded query text only | Preserves architectural/activity wording without inventing unmentioned tools. |

---

## 4. Full Compiled Plan Example (Opening Acceptance Query)

Generated deterministically from `Q01` (`backend/src/test/resources/fixtures/search_v2/plan_q01_opening_ready.json`):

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
    { "id": "h2", "text": "Java", "atom_ids": ["r3"], "group_id": "g3", "branch_index": 0 },
    { "id": "h3", "text": "Kotlin", "atom_ids": ["r4"], "group_id": "g3", "branch_index": 1 },
    { "id": "h4", "text": "Docker", "atom_ids": ["r6"], "group_id": "p1", "branch_index": 0 }
  ]
}
```

---

## 5. PowerShell Verification & Demo Commands

### Offline Replay & Automated Checks (Zero OpenRouter Credits)
```powershell
cd C:\Users\LENOVO\Desktop\sirh-intelligent

# 1. Verify Step 05 (and Step 04) golden contract fixtures have zero drift
.\ai-service\.venv\Scripts\python.exe ai-service\scripts\generate_step05_contract_fixtures.py --check
.\ai-service\.venv\Scripts\python.exe ai-service\scripts\generate_step04_contract_fixtures.py --check

# 2. Run all Python unit, acceptance (40 cases), and API/transport tests
Set-Location ai-service
.\.venv\Scripts\python.exe -m unittest discover -s tests -v
Set-Location ..
```

### Live FastAPI Demonstration (`POST /prepare-search-v2`)
Start `uvicorn` in Terminal 1 (with `OPENROUTER_API_KEY` loaded), then run in Terminal 2:

```powershell
# Ready plan (Opening query Q01)
$readyBody = @{
  query = "Je cherche un développeur backend basé à Marrakech, avec au moins deux ans d'expérience salariée en Java ou en Kotlin. Français B2 minimum. Docker serait un plus."
} | ConvertTo-Json -Compress
Invoke-RestMethod -Method Post -Uri "http://127.0.0.1:8000/prepare-search-v2" -ContentType "application/json; charset=utf-8" -Body ([System.Text.Encoding]::UTF8.GetBytes($readyBody)) | ConvertTo-Json -Depth 12

# Clarification (Ambiguous duration scope Q31)
$clarifyBody = @{
  query = "Je cherche quelqu’un avec 2 ans de Java."
} | ConvertTo-Json -Compress
Invoke-RestMethod -Method Post -Uri "http://127.0.0.1:8000/prepare-search-v2" -ContentType "application/json; charset=utf-8" -Body ([System.Text.Encoding]::UTF8.GetBytes($clarifyBody)) | ConvertTo-Json -Depth 12
```

### Opt-in Live CLI Smoke Script (Spends OpenRouter Credits Only When Run Explicitly)
```powershell
cd C:\Users\LENOVO\Desktop\sirh-intelligent
.\ai-service\.venv\Scripts\python.exe ai-service\scripts\live_search_v2_smoke.py
```

---

## 6. Remaining Limitations (Handled in STEP 06+)

1. **Live LLM calibration**: Offline tests validate the schema, compiler invariants, OpenRouter wire payload, call bounds, and Java decoding; live model adherence across diverse FR/EN phrasings requires running the opt-in smoke script against DeepSeek V4.1 Flash 1214.
2. **Associated activity windows**: A skill mentioned inside a multi-year job produces an `associated_activity_window` duration bound — continuous exclusive use still requires STEP 06/07 verification.
3. **Unknown skill canonical keys**: Skills outside Step 03's `skill_aliases_v1.json` (such as `Kotlin` → `raw:kotlin` or `Sage` → `raw:sage`) match CV ingestion identically via `raw:<folded>`, until added to a future versioned alias dictionary.
4. **Complex nested boolean formulas**: Plans are bounded to 2-level CNF-of-DNF-of-conjunctions (`required_groups` AND → `any_of` OR → `all_of` AND, max 32 atoms / 16 groups / 8 branches); deeper arbitrary nesting clarifies instead of expanding exponentially.
