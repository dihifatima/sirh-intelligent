r"""Generate versioned cross-language Step 03 contract fixtures for Spring Boot tests.

Runs the real Step 03 Python adapter/normalizer/passage builder with ZERO AI calls
and writes compact fixtures (without 4,096-float vectors; Java tests synthesize
valid deterministic unit vectors in the test harness).

Usage:
    .\ai-service\.venv\Scripts\python.exe ai-service\scripts\generate_step04_contract_fixtures.py
    .\ai-service\.venv\Scripts\python.exe ai-service\scripts\generate_step04_contract_fixtures.py --check
"""

from __future__ import annotations

import argparse
import json
import sys
from pathlib import Path
from typing import Any

AI_ROOT = Path(__file__).resolve().parent.parent
REPO_ROOT = AI_ROOT.parent
if str(AI_ROOT) not in sys.path:
    sys.path.insert(0, str(AI_ROOT))

from app.core.config import (  # noqa: E402
    OPENROUTER_EMBED_DIMENSION,
    OPENROUTER_EMBED_MODEL,
)
from app.cv import (  # noqa: E402
    DEFAULT_CV_V2_MODEL,
    ProfileDraftV2,
    build_passages,
    validate_extraction_references,
)
from app.cv.adapter import adapt_v2_to_legacy_profile  # noqa: E402
from app.cv.extractor import V2ExtractionResult  # noqa: E402

STEP01_FIXTURES = AI_ROOT / "tests" / "fixtures" / "cv_v2"
BACKEND_FIXTURES = REPO_ROOT / "backend" / "src" / "test" / "resources" / "fixtures" / "cv_v2"


def _build_contract_payload(
    blocks: list[dict[str, Any]],
    draft_dict: dict[str, Any],
) -> dict[str, Any]:
    draft = ProfileDraftV2.model_validate(draft_dict)
    unassigned = validate_extraction_references(draft, blocks)
    extraction = V2ExtractionResult(
        draft=draft,
        unassigned_block_ids=unassigned,
        model=DEFAULT_CV_V2_MODEL,
        schema_version="cv_v2.1",
        prompt_version="2026-12-25.v1",
        attempts=1,
        usage={"prompt_tokens": 0, "completion_tokens": 0, "total_tokens": 0},
        elapsed_ms=0,
    )
    profile = adapt_v2_to_legacy_profile(extraction, blocks, include_extraction_v2=True)
    passages = build_passages(profile, blocks)
    return {
        "profile": profile,
        "blocks": blocks,
        "passages": passages,
        "embedding_model": OPENROUTER_EMBED_MODEL,
        "embedding_dimensions": OPENROUTER_EMBED_DIMENSION,
    }


def _salma_fixture() -> dict[str, Any]:
    blocks = json.loads((STEP01_FIXTURES / "example_blocks.json").read_text(encoding="utf-8"))
    draft = json.loads((STEP01_FIXTURES / "example_draft.json").read_text(encoding="utf-8"))
    return _build_contract_payload(blocks, draft)


def _multijob_fixture() -> dict[str, Any]:
    blocks = [
        {"id": 1, "text": "Karim Exemple", "pages": [1], "docling_ref": "#/texts/0"},
        {"id": 2, "text": "Chef de projet · Développeur Backend — Basé à Rabat, Maroc", "pages": [1], "docling_ref": "#/texts/1"},
        {"id": 3, "text": "karim@example.invalid", "pages": [1], "docling_ref": "#/texts/2"},
        {"id": 4, "text": "Société Alpha — CDI temps plein — Casablanca — 2024-01 à 2024-06 — Java, SpringBoot, ProprietaryTool-X", "pages": [1], "docling_ref": "#/texts/3"},
        {"id": 5, "text": "Société Beta — CDI — Rabat — 2024-04 à Présent — Java, Postgres", "pages": [1], "docling_ref": "#/texts/4"},
        {"id": 6, "text": "Projet académique — Plateforme Analytics — 2020 à 2022 — Python, ReactJS", "pages": [1], "docling_ref": "#/texts/5"},
        {"id": 7, "text": "Compétences : Docker, JS", "pages": [1], "docling_ref": "#/texts/6"},
        {"id": 8, "text": "Anglais : B1", "pages": [1], "docling_ref": "#/texts/7"},
        {"id": 9, "text": "Anglais : C1", "pages": [1], "docling_ref": "#/texts/8"},
        {"id": 10, "text": "AWS Cloud Practitioner — Amazon — 2025", "pages": [1], "docling_ref": "#/texts/9"},
    ]
    draft = {
        "name": {"text": "Karim Exemple", "block_id": 1},
        "email": {"text": "karim@example.invalid", "block_id": 3},
        "phone": None,
        "residence_city": {"text": "Rabat", "block_id": 2},
        "residence_country": {"text": "Maroc", "block_id": 2},
        "declared_titles": [
            {"text": "Chef de projet", "block_id": 2},
            {"text": "Développeur Backend", "block_id": 2},
        ],
        "identity_block_ids": [1, 2, 3],
        "sections": [
            {
                "kind": "experience",
                "block_ids": [4],
                "experience": {
                    "company": {"text": "Société Alpha", "block_id": 4},
                    "position": None,
                    "employment_type_raw": {"text": "CDI temps plein", "block_id": 4},
                    "work_city": {"text": "Casablanca", "block_id": 4},
                    "start_raw": {"text": "2024-01", "block_id": 4},
                    "end_raw": {"text": "2024-06", "block_id": 4},
                    "technologies": [
                        {"text": "Java", "block_id": 4},
                        {"text": "SpringBoot", "block_id": 4},
                        {"text": "ProprietaryTool-X", "block_id": 4},
                    ],
                    "responsibilities": [],
                },
                "project": None,
                "declared_skills": [],
                "languages": [],
                "education": [],
                "certifications": [],
            },
            {
                "kind": "experience",
                "block_ids": [5],
                "experience": {
                    "company": {"text": "Société Beta", "block_id": 5},
                    "position": None,
                    "employment_type_raw": {"text": "CDI", "block_id": 5},
                    "work_city": {"text": "Rabat", "block_id": 5},
                    "start_raw": {"text": "2024-04", "block_id": 5},
                    "end_raw": {"text": "Présent", "block_id": 5},
                    "technologies": [
                        {"text": "Java", "block_id": 5},
                        {"text": "Postgres", "block_id": 5},
                    ],
                    "responsibilities": [],
                },
                "project": None,
                "declared_skills": [],
                "languages": [],
                "education": [],
                "certifications": [],
            },
            {
                "kind": "project",
                "block_ids": [6],
                "experience": None,
                "project": {
                    "name": {"text": "Plateforme Analytics", "block_id": 6},
                    "project_type_raw": {"text": "Projet académique", "block_id": 6},
                    "start_raw": {"text": "2020", "block_id": 6},
                    "end_raw": {"text": "2022", "block_id": 6},
                    "technologies": [
                        {"text": "Python", "block_id": 6},
                        {"text": "ReactJS", "block_id": 6},
                    ],
                    "activities": [],
                },
                "declared_skills": [],
                "languages": [],
                "education": [],
                "certifications": [],
            },
            {
                "kind": "skills",
                "block_ids": [7],
                "experience": None,
                "project": None,
                "declared_skills": [
                    {"text": "Docker", "block_id": 7},
                    {"text": "JS", "block_id": 7},
                ],
                "languages": [],
                "education": [],
                "certifications": [],
            },
            {
                "kind": "languages",
                "block_ids": [8, 9],
                "experience": None,
                "project": None,
                "declared_skills": [],
                "languages": [
                    {"name": {"text": "Anglais", "block_id": 8}, "level_raw": {"text": "B1", "block_id": 8}},
                    {"name": {"text": "Anglais", "block_id": 9}, "level_raw": {"text": "C1", "block_id": 9}},
                ],
                "education": [],
                "certifications": [],
            },
            {
                "kind": "other",
                "block_ids": [10],
                "experience": None,
                "project": None,
                "declared_skills": [],
                "languages": [],
                "education": [],
                "certifications": [
                    {
                        "name": {"text": "AWS Cloud Practitioner", "block_id": 10},
                        "issuer": {"text": "Amazon", "block_id": 10},
                        "date_raw": {"text": "2025", "block_id": 10},
                    }
                ],
            },
        ],
    }
    return _build_contract_payload(blocks, draft)


def _counterexample_fixture() -> dict[str, Any]:
    """3-year unrelated CDI job + Java academic project + declared-only Docker."""
    blocks = [
        {"id": 1, "text": "Nadia Exemple — Comptable Senior", "pages": [1], "docling_ref": "#/texts/0"},
        {"id": 2, "text": "Cabinet Delta — CDI — 2021-01 à 2024-01 — Python", "pages": [1], "docling_ref": "#/texts/1"},
        {"id": 3, "text": "Projet académique — Gestion Bibliothèque — 2023-01 à 2023-06 — Java", "pages": [1], "docling_ref": "#/texts/2"},
        {"id": 4, "text": "Compétences : Docker, OutilInterne-42", "pages": [1], "docling_ref": "#/texts/3"},
        {"id": 5, "text": "Mission courte — Freelance — 2025-05 — Python", "pages": [1], "docling_ref": "#/texts/4"},
    ]
    draft = {
        "name": {"text": "Nadia Exemple", "block_id": 1},
        "email": None,
        "phone": None,
        "residence_city": None,
        "residence_country": None,
        "declared_titles": [{"text": "Comptable Senior", "block_id": 1}],
        "identity_block_ids": [1],
        "sections": [
            {
                "kind": "experience",
                "block_ids": [2],
                "experience": {
                    "company": {"text": "Cabinet Delta", "block_id": 2},
                    "position": None,
                    "employment_type_raw": {"text": "CDI", "block_id": 2},
                    "work_city": None,
                    "start_raw": {"text": "2021-01", "block_id": 2},
                    "end_raw": {"text": "2024-01", "block_id": 2},
                    "technologies": [{"text": "Python", "block_id": 2}],
                    "responsibilities": [],
                },
                "project": None,
                "declared_skills": [],
                "languages": [],
                "education": [],
                "certifications": [],
            },
            {
                "kind": "project",
                "block_ids": [3],
                "experience": None,
                "project": {
                    "name": {"text": "Gestion Bibliothèque", "block_id": 3},
                    "project_type_raw": {"text": "Projet académique", "block_id": 3},
                    "start_raw": {"text": "2023-01", "block_id": 3},
                    "end_raw": {"text": "2023-06", "block_id": 3},
                    "technologies": [{"text": "Java", "block_id": 3}],
                    "activities": [],
                },
                "declared_skills": [],
                "languages": [],
                "education": [],
                "certifications": [],
            },
            {
                "kind": "skills",
                "block_ids": [4],
                "experience": None,
                "project": None,
                "declared_skills": [
                    {"text": "Docker", "block_id": 4},
                    {"text": "OutilInterne-42", "block_id": 4},
                ],
                "languages": [],
                "education": [],
                "certifications": [],
            },
            {
                "kind": "experience",
                "block_ids": [5],
                "experience": {
                    "company": {"text": "Mission courte", "block_id": 5},
                    "position": None,
                    "employment_type_raw": {"text": "Freelance", "block_id": 5},
                    "work_city": None,
                    "start_raw": {"text": "2025-05", "block_id": 5},
                    "end_raw": None,
                    "technologies": [{"text": "Python", "block_id": 5}],
                    "responsibilities": [],
                },
                "project": None,
                "declared_skills": [],
                "languages": [],
                "education": [],
                "certifications": [],
            },
        ],
    }
    return _build_contract_payload(blocks, draft)


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--check", action="store_true", help="Fail if committed fixtures drifted.")
    args = parser.parse_args()

    fixtures = {
        "fixture_salma_v2.json": _salma_fixture(),
        "fixture_multijob_v2.json": _multijob_fixture(),
        "fixture_counterexample_v2.json": _counterexample_fixture(),
    }

    BACKEND_FIXTURES.mkdir(parents=True, exist_ok=True)
    drifted: list[str] = []
    for filename, payload in fixtures.items():
        rendered = json.dumps(payload, ensure_ascii=False, indent=2) + "\n"
        target = BACKEND_FIXTURES / filename
        if args.check:
            if not target.exists() or target.read_text(encoding="utf-8") != rendered:
                drifted.append(filename)
        else:
            target.write_text(rendered, encoding="utf-8")
            print(f"Wrote {target}")

    if args.check:
        if drifted:
            print(f"Contract fixture drift detected: {drifted}", file=sys.stderr)
            return 1
        print("All Step 04 contract fixtures match current Step 03 code.")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
