# SIRH Intelligent — V2 Selectable CV Extraction Pipeline (STEP 02)

> **Scope**: STEP 02 of the V2 Hybrid Search Architecture.  
> **Default**: `CV_EXTRACTION_VERSION=v1` (legacy pipeline preserved as default and rollback path).  
> **V2 Model**: `deepseek/deepseek-v4.1-flash-1214` (via OpenRouter, strict JSON Schema).

---

## 1. Execution Flow

```text
POST /analyze-pdf (multipart PDF ≤ 10 MiB, %PDF- header)
  ├─ load_cv_extraction_settings()  [fails fast HTTP 500 on invalid config]
  ├─ read_pdf()                     [Docling parses once → blocks[]]
  ├─ Dispatch boundary:
  │   ├─ CV_EXTRACTION_VERSION=v1 (default) → extract_profile() [unchanged V1]
  │   └─ CV_EXTRACTION_VERSION=v2           → extract_profile_v2():
  │        ├─ build_v2_extraction_messages(blocks)  [minimal {id, text} in user msg]
  │        ├─ openrouter_completion(model=deepseek/deepseek-v4.1-flash-1214,
  │        │                        max_tokens=CV_V2_MAX_TOKENS, strict JSON Schema)
  │        ├─ Strict JSON parse (no duplicate keys) + ProfileDraftV2 +
  │        │  validate_extraction_references(draft, blocks)
  │        │  [at most 1 sanitized corrective retry on validation failure]
  │        └─ adapt_v2_to_legacy_profile():
  │             ├─ Reuses V1 validate_profile() (no V1 LLM call) for text, pages,
  │             │  section order, warnings, and single trailing 'other' section
  │             ├─ Conservatively projects profile.location (str | None)
  │             └─ Attaches additive profile.extraction_v2 {schema_version, model, draft}
  ├─ build_passages(profile, blocks) [unchanged: experience/project/skills ≤ 1600 chars]
  └─ embed_texts(passages)           [unchanged: qwen/qwen3-embedding-8b, 4096 dims]
```

---

## 2. Configuration & Defaults

| Variable | Default | Allowed Values / Bounds | Validated When |
|---|---|---|---|
| `CV_EXTRACTION_VERSION` | `v1` | `v1` (unset/empty defaults to `v1`) or `v2` | Always (invalid values fail fast with HTTP 500) |
| `CV_V2_MODEL` | `deepseek/deepseek-v4.1-flash-1214` | Non-empty dated OpenRouter model ID (no whitespace, no `:latest` / `/latest` alias) | Only when `CV_EXTRACTION_VERSION=v2` |
| `CV_V2_MAX_TOKENS` | `16384` | Integer in `[4096, 32768]` | Only when `CV_EXTRACTION_VERSION=v2` |

- Configuration is strictly **server-side**; uploaded PDFs, HTTP headers, and request bodies cannot select the extraction version or model.
- `docker-compose.yml` forwards these three variables to the `ai-service` container with safe defaults (`v1`, `deepseek/deepseek-v4.1-flash-1214`, `16384`). The user's `.env` file is never modified.

---

## 3. Model Scope & Isolation

| Operation | Model | Output Budget | Affected by `CV_EXTRACTION_VERSION=v2`? |
|---|---|---|---|
| V1 CV extraction (`POST /analyze-pdf`) | `deepseek/deepseek-v4.1-flash-1017` | `4096` | Default / rollback path |
| **V2 CV extraction (`POST /analyze-pdf`)** | **`deepseek/deepseek-v4.1-flash-1214`** | **`16384` (configurable)** | **Yes — isolated to V2 CV extraction only** |
| Recruiter query parsing (`POST /prepare-search`) | `deepseek/deepseek-v4.1-flash-1017` | `4096` | **No** |
| Candidate verification (`POST /verify-candidate`) | `deepseek/deepseek-v4.1-flash-1017` | `4096` | **No** |
| Passage & query embeddings | `qwen/qwen3-embedding-8b` (4,096 dims) | N/A | **No** |

---

## 4. Additive Metadata Contract (`profile.extraction_v2`)

When `CV_EXTRACTION_VERSION=v2`, the adapted `profile` keeps all legacy fields (`name`, `email`, `phone`, `identity_block_ids`, `sections`, `warnings`) at their exact paths/types and adds:

- `profile.location`: `str | None` (conservatively projected current residence city).
- `profile.extraction_v2`:
  ```json
  {
    "schema_version": "cv_v2.1",
    "model": "deepseek/deepseek-v4.1-flash-1214",
    "draft": { "...validated ProfileDraftV2..." }
  }
  ```

### Consumer Compatibility & Exposure Verification
- **Spring Boot `CandidateImportService.java`**: Persists `profile` verbatim into `cv_analyses.profile` (`JSONB`) and maps `profile.location` into `candidates.city`. Does not reject additive keys.
- **Spring Boot `CvJobService.java` & `CandidateQueryService.java`**: Both endpoints require `SCOPE_conseiller` JWT and already return the full extracted CV text (`sections[*].text`) and contact scalars; `profile.extraction_v2` contains only literal substrings of those same Docling blocks.
- **Spring Boot `VerifiedSearchService.java` → FastAPI `verification.py`**: `build_evidence_catalog()` reads only `profile['sections']` and `profile['identity_block_ids']`, so `profile.extraction_v2` is **never sent to OpenRouter** during search verification.
- **Embeddings (`build_passages`)**: Reads only `experience`, `project`, and `skills` sections, so `profile.extraction_v2` and unassigned blocks are **never embedded**.
- **Next.js Frontend (`cv-jobs-api.ts`, `candidates-api.ts`, `talents-api.tsx`)**: Tolerates additive keys on `job.result` and `profile.analysis`.
- **V1 Responses**: Never include `profile.extraction_v2`.

---

## 5. Conservative Current-Residence City Policy (`profile.location`)

`resolve_current_residence_city(draft, blocks)` in `ai-service/app/cv_v2/adapter.py` treats `draft.residence_city` as provisional evidence and projects it to `profile.location` **only** when:
1. `residence_city` cites an `identity` or `summary` block (never `education` or `experience`).
2. An explicit FR/EN current-residence phrase (`Réside à`, `Basé(e) à`, `Domicilié(e) à`, `Habite à`, `Ville :`, `Adresse :`, `Based in`, `Living in`, `Currently based in`, `City :`, etc.) in the cited block directly names that city without disqualifying origin/school/employer/relocation wording.
3. No conflicting current-residence city appears in any identity or summary block (including pairs like `"Marrakech / Casablanca"`).

Examples:
- `"Développeuse Full Stack — Réside à Marrakech, Maroc"` → `"Marrakech"` (employer in Casablanca and school in Rabat are ignored).
- `"Originaire de Rabat, réside à Marrakech"` → supports `"Marrakech"` only; `"Rabat"` returns `null`.
- `"Diplômée de l'École Exemple basée à Rabat"` (summary) → `null`.
- `"Basée à Marrakech"` + `"Réside à Casablanca"` → `null` (conflict).
- `"Salma Exemple — Marrakech"` (no explicit residence phrase) → `null` (ambiguous; `candidates.city` remains `NULL` until broader Step 03 normalization).

---

## 6. Error Behavior & Cost Controls

- **Single Corrective Retry**: Only for a *completed* response (`finish_reason != "length"`) that fails strict JSON parsing (including duplicate-key rejection), `ProfileDraftV2` validation, or `validate_extraction_references`. The retry sends the original blocks plus a fixed safe assistant stub and a sanitized summary of field paths, error categories, and block IDs (never raw CV text, Pydantic input values, or untrusted model output).
- **Hard Stop (1 call max, 0 retries, 0 V1 fallback, 0 embeddings)**: Timeouts, network errors, HTTP errors (`400`, `401`, `402`, `403`, `404`, `429`, `5xx`), refusals, `content_filter`, empty `choices`, malformed envelopes, and `finish_reason == "length"`.
- **Privacy**: HTTP error bodies and logs never include CV text, contact details, raw model outputs, provider error bodies, or API keys. Only safe telemetry (version, model, attempts, counts, elapsed ms, numeric token usage, error category) is logged.

---

## 7. Changed & Added Files (Step 02)

- **Modified**:
  - `ai-service/app/cv_mvp/pipeline.py`: Added backward-compatible keyword-only options (`max_tokens=4096`, `json_schema=None`, `usage_out=None`) to `openrouter_completion()`.
  - `ai-service/app/api.py`: Added config validation and narrow V1/V2 dispatch in `POST /analyze-pdf` (default `v1` unchanged).
  - `ai-service/app/cv_v2/__init__.py`: Exported Step 02 config types/helpers.
  - `docker-compose.yml`: Forwarded `CV_EXTRACTION_VERSION`, `CV_V2_MODEL`, and `CV_V2_MAX_TOKENS` to `ai-service` with safe defaults.
- **Created**:
  - `ai-service/app/cv_v2/config.py`: Server-side settings loader and validator.
  - `ai-service/app/cv_v2/prompts.py`: Versioned V2 system prompt and sanitized message builders.
  - `ai-service/app/cv_v2/extraction.py`: Single-pass V2 OpenRouter extraction, strict JSON parser, sanitized single correction, and safe telemetry logging.
  - `ai-service/app/cv_v2/adapter.py`: Pure V2→V1 profile adapter and conservative `resolve_current_residence_city()`.
  - `ai-service/scripts/live_v2_smoke_check.py`: Opt-in live OpenRouter smoke check (synthetic fixture only, excluded from CI/unittest).
  - `ai-service/tests/test_cv_v2_adapter.py`: Config, residence, comparable V1/V2 parity, verification catalog, and Spring import contract tests.
  - `ai-service/tests/test_cv_v2_pipeline.py`: End-to-end `/analyze-pdf` route tests covering default/rollback, routing, outbound payloads, concurrent search isolation, recovery/failures, dense CVs, prompt-injection separation, and privacy.
  - `docs/CV_EXTRACTION_V2_STEP_02.md`: This document.

---

## 8. Windows PowerShell Commands

### Run Offline Automated Tests (from `ai-service/`)

```powershell
cd C:\Users\LENOVO\Desktop\sirh-intelligent\ai-service
python -m unittest discover -s tests -p "test_*.py" -v
```

### Run Local FastAPI with Default V1

```powershell
cd C:\Users\LENOVO\Desktop\sirh-intelligent\ai-service
Remove-Item Env:CV_EXTRACTION_VERSION -ErrorAction SilentlyContinue
$env:OPENROUTER_API_KEY = "YOUR_OPENROUTER_KEY"
python -m uvicorn app.main:app --host 127.0.0.1 --port 8000
```

### Run Local FastAPI with V2 Enabled

```powershell
cd C:\Users\LENOVO\Desktop\sirh-intelligent\ai-service
$env:OPENROUTER_API_KEY = "YOUR_OPENROUTER_KEY"
$env:CV_EXTRACTION_VERSION = "v2"
$env:CV_V2_MODEL = "deepseek/deepseek-v4.1-flash-1214"
$env:CV_V2_MAX_TOKENS = "16384"
python -m uvicorn app.main:app --host 127.0.0.1 --port 8000
```

### Enable V2 via Docker Compose (Recreate Only `ai-service`)

Docker Compose reads environment overrides when creating containers, so switching versions requires recreating **only** `ai-service` (never delete Docker volumes or reset PostgreSQL):

```powershell
cd C:\Users\LENOVO\Desktop\sirh-intelligent
$env:CV_EXTRACTION_VERSION = "v2"
$env:CV_V2_MODEL = "deepseek/deepseek-v4.1-flash-1214"
$env:CV_V2_MAX_TOKENS = "16384"
docker compose up -d --no-deps --force-recreate ai-service
```

### Roll Back to V1

**Local PowerShell**:

```powershell
$env:CV_EXTRACTION_VERSION = "v1"
```

**Docker Compose**:

```powershell
cd C:\Users\LENOVO\Desktop\sirh-intelligent
Remove-Item Env:CV_EXTRACTION_VERSION -ErrorAction SilentlyContinue
docker compose up -d --no-deps --force-recreate ai-service
```

> Switching back to V1 applies immediately to all future uploads and does **not** rewrite or break previously stored candidates.

### Verifying a Fresh Import (SHA-256 Deduplication Note)

Spring Boot (`CvJobService`) computes the SHA-256 hash of uploaded PDF bytes. Uploading an **already-imported PDF** returns `200 OK {candidateId, alreadyImported: true}` without calling FastAPI or spending AI credits. To verify V2 on a fresh import:
- Upload a **fresh synthetic PDF** with unique bytes, or
- Call FastAPI `POST http://127.0.0.1:8000/analyze-pdf` directly with a synthetic PDF.

Do not bypass SHA-256 deduplication or mutate existing database rows.

### Opt-In Live OpenRouter Compatibility Smoke Check (Manual Only)

Uses **only** the synthetic fixture (`tests/fixtures/cv_v2/example_blocks.json`), spends live OpenRouter credits, and requires explicit `--confirm-live`:

```powershell
cd C:\Users\LENOVO\Desktop\sirh-intelligent\ai-service
$env:OPENROUTER_API_KEY = "YOUR_OPENROUTER_KEY"
python scripts/live_v2_smoke_check.py --confirm-live
```

---

## 9. Remaining Limitations (Deferred to STEP 03+)

1. **Live OpenRouter Strict Schema Acceptance Unverified**: Offline tests mock HTTP; empirical acceptance of `ProfileDraftV2`'s nested JSON Schema and `16384` token budget on live `deepseek/deepseek-v4.1-flash-1214` must be verified via `scripts/live_v2_smoke_check.py --confirm-live` before any rollout.
2. **Dense CV Token Budget Simulated Only**: Near-24,000-character CVs were verified offline; actual live output token counts and latency under `CV_V2_MAX_TOKENS=16384` have not yet been measured on OpenRouter.
3. **No Normalization or Relational Persistence Yet**: Raw dates, duration math, skill aliases, employment normalization, and relational V2 tables remain deferred to STEP 03 and STEP 04.
