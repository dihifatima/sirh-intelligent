r"""Reproducible offline Step 03 demonstration using synthetic fixtures only.

No live OpenRouter calls, no database, no Docker, and no personal data logged.

Usage (from repository root):
    .\ai-service\.venv\Scripts\python.exe ai-service\scripts\demo_step03_normalization.py
"""

from __future__ import annotations

import json
import sys
from datetime import date
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
if str(ROOT) not in sys.path:
    sys.path.insert(0, str(ROOT))

from app.cv import ProfileDraftV2, calculate_experience, normalize_profile_v2  # noqa: E402
from app.cv.adapter import resolve_current_residence_city  # noqa: E402

FIXTURE_DIR = ROOT / "tests" / "fixtures" / "cv_v2"


def _synthetic_multi_job_fixture() -> tuple[list[dict], ProfileDraftV2]:
    blocks = [
        {"id": 1, "text": "Profil synthétique — Basé à Rabat, Maroc", "pages": [1]},
        {"id": 2, "text": "Entreprise Alpha — CDI — Développeur Backend — 2024-01 à 2024-06 — Java, SpringBoot", "pages": [1]},
        {"id": 3, "text": "Entreprise Beta — CDI — Ingénieur Java — 2024-04 à Présent — Java, Postgres", "pages": [1]},
        {"id": 4, "text": "Projet personnel — CLI Docker — 2023-01 à 2023-06 — Docker, NodeJS", "pages": [1]},
        {"id": 5, "text": "Compétences : Docker, JS", "pages": [1]},
    ]
    draft = ProfileDraftV2.model_validate(
        {
            "name": None,
            "email": None,
            "phone": None,
            "residence_city": {"text": "Rabat", "block_id": 1},
            "residence_country": {"text": "Maroc", "block_id": 1},
            "declared_titles": [],
            "identity_block_ids": [1],
            "sections": [
                {
                    "kind": "experience",
                    "block_ids": [2],
                    "experience": {
                        "company": {"text": "Entreprise Alpha", "block_id": 2},
                        "position": {"text": "Développeur Backend", "block_id": 2},
                        "employment_type_raw": {"text": "CDI", "block_id": 2},
                        "work_city": None,
                        "start_raw": {"text": "2024-01", "block_id": 2},
                        "end_raw": {"text": "2024-06", "block_id": 2},
                        "technologies": [
                            {"text": "Java", "block_id": 2},
                            {"text": "SpringBoot", "block_id": 2},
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
                    "block_ids": [3],
                    "experience": {
                        "company": {"text": "Entreprise Beta", "block_id": 3},
                        "position": {"text": "Ingénieur Java", "block_id": 3},
                        "employment_type_raw": {"text": "CDI", "block_id": 3},
                        "work_city": None,
                        "start_raw": {"text": "2024-04", "block_id": 3},
                        "end_raw": {"text": "Présent", "block_id": 3},
                        "technologies": [
                            {"text": "Java", "block_id": 3},
                            {"text": "Postgres", "block_id": 3},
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
                    "block_ids": [4],
                    "experience": None,
                    "project": {
                        "name": {"text": "CLI Docker", "block_id": 4},
                        "project_type_raw": {"text": "Projet personnel", "block_id": 4},
                        "start_raw": {"text": "2023-01", "block_id": 4},
                        "end_raw": {"text": "2023-06", "block_id": 4},
                        "technologies": [
                            {"text": "Docker", "block_id": 4},
                            {"text": "NodeJS", "block_id": 4},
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
                    "block_ids": [5],
                    "experience": None,
                    "project": None,
                    "declared_skills": [
                        {"text": "Docker", "block_id": 5},
                        {"text": "JS", "block_id": 5},
                    ],
                    "languages": [],
                    "education": [],
                    "certifications": [],
                },
            ],
        }
    )
    return blocks, draft


def main() -> int:
    if hasattr(sys.stdout, "reconfigure"):
        sys.stdout.reconfigure(encoding="utf-8")

    # 1. Existing synthetic Step 01 fixture
    fx_blocks = json.loads((FIXTURE_DIR / "example_blocks.json").read_text(encoding="utf-8"))
    fx_draft = ProfileDraftV2.model_validate_json((FIXTURE_DIR / "example_draft.json").read_text(encoding="utf-8"))
    fx_norm = normalize_profile_v2(
        fx_draft,
        blocks=fx_blocks,
        approved_location=resolve_current_residence_city(fx_draft, fx_blocks),
    )

    # 2. Synthetic multi-job overlapping + ongoing fixture
    mj_blocks, mj_draft = _synthetic_multi_job_fixture()
    mj_norm = normalize_profile_v2(
        mj_draft,
        blocks=mj_blocks,
        approved_location=resolve_current_residence_city(mj_draft, mj_blocks),
    )

    d1 = date(2024, 9, 15)
    d2 = date(2024, 11, 30)

    summary = {
        "step01_fixture": {
            "residence_city": fx_norm.residence.city_key if fx_norm.residence else None,
            "skills": [
                {
                    "skill": skill.canonical_key,
                    "contexts": skill.contexts,
                    "activity_ids": skill.activity_ids,
                    "sources": [occ.evidence_ref.model_dump() for occ in skill.occurrences],
                }
                for skill in fx_norm.skills
            ],
            "internship_java_as_of_2026_01_01": calculate_experience(
                fx_norm, as_of=date(2026, 1, 1), scope={"internship"}, subject="Java"
            ).model_dump(mode="json"),
            "employment_java_as_of_2026_01_01": calculate_experience(
                fx_norm, as_of=date(2026, 1, 1), scope={"employment"}, subject="Java"
            ).model_dump(mode="json"),
        },
        "synthetic_multi_job_overlapping": {
            "skills": [
                {
                    "skill": skill.canonical_key,
                    "contexts": skill.contexts,
                    "activity_ids": skill.activity_ids,
                }
                for skill in mj_norm.skills
            ],
            "employment_java_as_of_2024_09_15": calculate_experience(
                mj_norm, as_of=d1, scope={"employment"}, subject="Java"
            ).model_dump(mode="json"),
            "employment_java_as_of_2024_11_30": calculate_experience(
                mj_norm, as_of=d2, scope={"employment"}, subject="Java"
            ).model_dump(mode="json"),
            "employment_docker_as_of_2024_11_30": calculate_experience(
                mj_norm, as_of=d2, scope={"employment"}, subject="Docker"
            ).model_dump(mode="json"),
            "project_docker_as_of_2024_11_30": calculate_experience(
                mj_norm, as_of=d2, scope={"project"}, subject="Docker"
            ).model_dump(mode="json"),
        },
    }
    print(json.dumps(summary, ensure_ascii=False, indent=2))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
