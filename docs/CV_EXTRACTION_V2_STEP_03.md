# SIRH Intelligent — V2 Deterministic Normalization & Experience Bounds (STEP 03)

> **Scope**: STEP 03 of the V2 Hybrid Search Architecture.  
> **Zero additional AI calls**: Pure deterministic Python normalization and calendar-month interval arithmetic executed after Step 01 validation and Step 02 adaptation.

---

## 1. Integration Boundary & Serialized Contract

When `CV_EXTRACTION_VERSION=v2`, `adapt_v2_to_legacy_profile()` runs `normalize_profile_v2()` **once** after `validate_extraction_references()` and `resolve_current_residence_city()` succeed — strictly outside the OpenRouter retry loop.

The untouched `draft` is preserved verbatim and the deterministic normalized object is attached under `profile.extraction_v2.normalized`:

```json
{
  "schema_version": "cv_v2.1",
  "model": "deepseek/deepseek-v4.1-flash-1214",
  "draft": { "...untouched ProfileDraftV2..." },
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
        "normalized_text": "Développeuse Full Stack",
        "role_family": "full_stack",
        "evidence_ref": { "json_pointer": "/declared_titles/0", "block_id": 2 },
        "derived_signals": [
          {
            "signal": "full_stack",
            "rule_id": "title.explicit_full_stack",
            "assertion_level": "retrieval_signal_only",
            "supporting_refs": [{ "json_pointer": "/declared_titles/0", "block_id": 2 }]
          },
          {
            "signal": "backend_compatible",
            "rule_id": "title.full_stack_implies_backend_signal",
            "assertion_level": "retrieval_signal_only",
            "supporting_refs": [{ "json_pointer": "/declared_titles/0", "block_id": 2 }]
          },
          {
            "signal": "frontend_compatible",
            "rule_id": "title.full_stack_implies_frontend_signal",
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
        "skill_keys": ["java", "postgresql", "spring_boot"],
        "skill_refs": [
          { "json_pointer": "/sections/0/experience/technologies/0", "block_id": 4 },
          { "json_pointer": "/sections/0/experience/technologies/1", "block_id": 6 },
          { "json_pointer": "/sections/0/experience/technologies/2", "block_id": 6 }
        ],
        "responsibility_refs": [{ "json_pointer": "/sections/0/experience/responsibilities/0", "block_id": 6 }]
      }
    ],
    "projects": [ "...proj_s1..." ],
    "skills": [ "...aggregated canonical skills with exact occurrences..." ],
    "languages": [ "...fr (Courant, no CEFR), en (B2)..." ],
    "education": [ "...edu_s4_0..." ],
    "certifications": [],
    "issues": []
  }
}
```

### Provenance & Determinism Guarantees
- Every reference uses an RFC 6901 `json_pointer` into the untouched `draft` plus the source `block_id` (resolving unambiguously even when one block holds multiple facts).
- Record IDs (`exp_s{i}`, `proj_s{i}`, `edu_s{i}_{j}`, `cert_s{i}_{j}`, `lang_s{i}_{j}`, `title_{i}`) are derived strictly from original draft indices — independent of reconstructed sections or trailing `"other"` blocks.
- No implicit clock (`date.today()`), no random UUIDs, no mutation of `draft` or `blocks`, and offline re-normalization is supported via `re_normalize_stored_draft()`.
- V1 responses and stored Step 02 V2 profiles without `normalized` remain 100% compatible.

---

## 2. Conservative Normalization Rules (`aliases.py` & `dates.py`)

### Dates (`ai-service/app/cv_v2/dates.py`)
- **Supported tokens**: `YYYY`, `YYYY-MM`, `YYYY/MM`, `MM/YYYY`, `YYYY-MM-DD`, `YYYY/MM/DD`, FR/EN month names & abbreviations with accents/periods (`juin 2025`, `févr. 2024`, `Sept. 2025`, `March 2022`), and unambiguous word-month full dates (`15 juin 2025`, `June 15, 2025`).
- **Calendar validation**: Real calendar validation including leap years (`2024-02-29` valid; `2023-02-29` rejected with `invalid_calendar_date`).
- **Strict rejections**: Partial matches inside prose (`unsupported_date_format`), ambiguous numeric dates such as `03/04/2025` (`ambiguous_numeric_date`), ongoing markers in `start_raw` (`ongoing_start_not_allowed`), and reversed ranges (`reversed_date_range` — endpoints are **never** swapped).
- **Ongoing vs. Unknown**: Explicit markers (`Aujourd’hui`, `Aujourd'hui`, `à ce jour`, `Présent`, `Present`, `Current`, `Ongoing`) yield `state="ongoing"` (never a fixed import timestamp). Missing end dates yield `state="unknown"` (never assumed current).

### Employment & Project Types (`ai-service/app/cv_v2/aliases.py`)
- Word-boundary matching ensures `"international"` never matches `"intern"`.
- Separates `relationship` (`employment`, `internship`, `apprenticeship`, `freelance`, `unknown`), `contract_type` (`cdi`, `cdd`, `permanent`, `fixed_term`), and `work_schedule` (`full_time`, `part_time`).
- A plain job title alone never implies salaried or full-time employment (`relationship="unknown"`). Conflicting signals yield `"unknown"` + `conflicting_employment_relationship`.
- Project categories (`academic`, `personal`, `open_source`, `professional`, `unknown`) stay completely distinct from salaried employment.

### Skills, Residence, Languages, Titles & Credentials
- **Skills**: Case/whitespace lookup preserving punctuation (`Java ≠ JavaScript`, `C ≠ C++ ≠ C#`, `.NET ≠ ASP.NET Core`, `SQL ≠ PostgreSQL`, `React ≠ React Native`, `Spring ≠ Spring Boot`). Reviewed aliases (`JS`→`javascript`, `NodeJS`→`nodejs`, `ReactJS`→`react`, `Postgres`→`postgresql`, `SpringBoot`→`spring_boot`). Unknown technologies survive under `raw:<lowercased>`. Negated (`negated_skill_claim`) and aspirational/training (`aspirational_skill_claim`) mentions are flagged with `needs_review=true`. Global skills never leak into jobs.
- **Residence**: Strictly gated on Step 02's `approved_location`; if `None`, `normalized.residence` stays `None`. Normalizes unambiguous variants (`Marrakesh`→`marrakech`) while keeping `work_city` separate and never deriving country from city/origin.
- **Languages**: Reviewed codes (`fr`, `en`, `ar`, `ary` for Darija kept distinct from `ar`, etc.). Only explicit CEFR `A1`–`C2` tokens populate `cefr_levels`; `"Courant"` stays in `descriptive_levels`. Conflicting proficiency claims are preserved with `has_conflict=true` and `conflicting_language_proficiency`.
- **Titles**: `Full Stack` emits `backend_compatible` / `frontend_compatible` with `assertion_level="retrieval_signal_only"` and explicit `rule_id`s (never asserting a separate held position). Non-technical titles stay intact with no fabricated signals.
- **Education & Certifications**: Preserves evidence and unambiguous labels without inferring degree equivalence, completion, or certifications from skills.

---

## 3. Experience Calculation Contract (`normalizer.py`)

```python
calculate_experience(normalized, *, as_of, scope, subject=None) -> ExperienceBounds
```

- **Pure & Time-Explicit**: Requires an explicit `datetime.date` `as_of` (no `date.today()`). Recalculating an ongoing job at a later `as_of` date updates bounds with zero PDF re-parsing or AI calls.
- **Explicit Scope**: Caller must pass a non-empty subset of `{"employment", "internship", "apprenticeship", "freelance", "project", "unknown"}`.
- **Subject Isolation**: Canonicalizes `subject` via the same alias map and counts only activities whose own validated technology list mentions that subject (excluding negated claims and marking aspirational-only claims unresolved). Always emits `coverage_label="activity_window_coverage"` and `subject_evidence_limitation` explaining that bounds measure associated activity windows, not continuous skill usage or a hiring verdict.
- **Separate Inner & Outer Day-Interval Unions**:
  - Year → `[Jan 1, Dec 31]`; Month → `[1st, last day]`; Day → `[day, day]`; Ongoing → `[as_of, as_of]`.
  - Wholly future starts (`earliest_start > as_of`) contribute `0` elapsed months.
  - Outer span = `[s_early, min(e_late, as_of)]`; Inner span = `[s_late, min(e_early, as_of)]` (empty if `s_late > inner_end`).
  - Overlapping or genuinely contiguous day intervals (`next_start <= prev_end + 1 day`) merge separately for inner and outer sets; month-precision adjacent ranges (e.g., March end + April start) keep their gap and do not connect inner intervals.
  - `guaranteed_activity_months` = full calendar months wholly inside merged inner spans.
  - `known_possible_activity_months` = distinct calendar months touched by merged outer spans.
  - `possible_activity_months` = `known_possible_activity_months` when `completeness == "complete"`, or `null` when any qualifying activity is unresolved (`completeness == "incomplete"`).

### Verified Sample Calculations

| Input | Guaranteed | Possible |
|---|---:|---:|
| `Juin 2025` → `Septembre 2025` (internship) | `2` | `4` |
| `2024-01` → `2024-01` | `0` | `1` |
| `2024-01` → `2024-12` | `10` | `12` |
| `2020` → `2022` (year precision) | `12` | `36` |
| `2024-02-01` → `2024-02-29` (leap day) | `1` | `1` |
| `2024-01..2024-06` + `2024-04..2024-09` (overlap) | `7` | `9` |
| `2024-01..2024-03` + `2024-04..2024-06` (adjacent months) | `2` | `6` |
| `2024-01` → `Present` as of `2024-04-15` | `2` | `4` |
| `2024-01` → `Present` as of `2024-05-31` | `4` | `5` |

---

## 4. Windows PowerShell Commands (from Repository Root)

```powershell
# Run full offline AI-service test suite (V1 + Step 01 + Step 02 + Step 03)
cd C:\Users\LENOVO\Desktop\sirh-intelligent\ai-service
.\.venv\Scripts\python.exe -m unittest discover -s tests -p "test_*.py" -v

# Run reproducible offline Step 03 demonstration (synthetic fixtures only, 0 AI calls)
cd C:\Users\LENOVO\Desktop\sirh-intelligent
.\ai-service\.venv\Scripts\python.exe ai-service\scripts\demo_step03_normalization.py
```

---

## 5. Step 04 Integration Boundary (Deferred)

Step 04 will persist `profile.extraction_v2.normalized` into normalized PostgreSQL relational tables (via new Flyway migrations) for fast SQL candidate filtering (canonical skill keys, activity contexts, residence city, language codes, CEFR levels, date bounds) combined with pgvector passage retrieval and selective AI verification. No database migrations, SQL queries, or hybrid search changes were performed in Step 03.
