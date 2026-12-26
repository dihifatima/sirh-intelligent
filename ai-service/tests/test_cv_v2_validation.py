"""Unit tests for deterministic V2 CV source-reference validation."""

from __future__ import annotations

import copy
import json
import unittest
from pathlib import Path
from typing import Any

from app.cv import (
    ExtractionValidationError,
    ProfileDraftV2,
    validate_extraction_references,
)

FIXTURE_DIR = Path(__file__).resolve().parent / "fixtures" / "cv_v2"


def _load_fixture() -> tuple[list[dict[str, Any]], dict[str, Any]]:
    blocks = json.loads((FIXTURE_DIR / "example_blocks.json").read_text(encoding="utf-8"))
    draft = json.loads((FIXTURE_DIR / "example_draft.json").read_text(encoding="utf-8"))
    return blocks, draft


def _fact(text: str, block_id: int) -> dict[str, Any]:
    return {"text": text, "block_id": block_id}


def _section(kind: str, block_ids: list[int], **overrides: Any) -> dict[str, Any]:
    base: dict[str, Any] = {
        "kind": kind,
        "block_ids": block_ids,
        "experience": None,
        "project": None,
        "declared_skills": [],
        "languages": [],
        "education": [],
        "certifications": [],
    }
    base.update(overrides)
    return base


class CvV2ValidationValidTests(unittest.TestCase):
    def test_realistic_fixture_validates_and_preserves_unassigned_block_12(self):
        blocks, raw_draft = _load_fixture()
        original_blocks = copy.deepcopy(blocks)
        draft = ProfileDraftV2.model_validate(raw_draft)

        unassigned = validate_extraction_references(draft, blocks)

        self.assertEqual(unassigned, [12])
        self.assertEqual(blocks, original_blocks)

    def test_multiple_experiences_multiple_projects_and_shared_block_facts(self):
        blocks = [
            {"id": 1, "text": "Nadia Exemple — Développeuse Backend / Tech Lead", "pages": [1]},
            {"id": 2, "text": "Résume : Basée à Tanger, Maroc. Python, Français : Courant", "pages": [1]},
            {"id": 3, "text": "Société Alpha — CDI — Janvier 2024 à Présent — C++, C#, .NET, CI/CD", "pages": [1]},
            {"id": 4, "text": "Société Beta — Développeuse Node.js et Next.js — HTML5, PostgreSQL", "pages": [1]},
            {"id": 5, "text": "Projet personnel — Plateforme SaaS — React et Docker", "pages": [1]},
            {"id": 6, "text": "Projet open-source — CLI Rust", "pages": [1]},
            {"id": 7, "text": "Certification AWS Solutions Architect — Amazon — 2025", "pages": [1]},
            {"id": 8, "text": "Bénévolat associatif", "pages": [1]},
        ]
        draft = ProfileDraftV2.model_validate(
            {
                "name": _fact("Nadia Exemple", 1),
                "email": None,
                "phone": None,
                "residence_city": _fact("Tanger", 2),
                "residence_country": _fact("Maroc", 2),
                "declared_titles": [
                    _fact("Développeuse Backend", 1),
                    _fact("Tech Lead", 1),
                ],
                "identity_block_ids": [1],
                "sections": [
                    _section(
                        "summary",
                        [2],
                        declared_skills=[_fact("Python", 2)],
                        languages=[{"name": _fact("Français", 2), "level_raw": _fact("Courant", 2)}],
                    ),
                    _section(
                        "experience",
                        [3],
                        experience={
                            "company": _fact("Société Alpha", 3),
                            "position": None,
                            "employment_type_raw": _fact("CDI", 3),
                            "work_city": None,
                            "start_raw": _fact("Janvier 2024", 3),
                            "end_raw": _fact("Présent", 3),
                            "technologies": [
                                _fact("C++", 3),
                                _fact("C#", 3),
                                _fact(".NET", 3),
                                _fact("CI/CD", 3),
                            ],
                            "responsibilities": [],
                        },
                    ),
                    _section(
                        "experience",
                        [4],
                        experience={
                            "company": _fact("Société Beta", 4),
                            "position": _fact("Développeuse Node.js et Next.js", 4),
                            "employment_type_raw": None,
                            "work_city": None,
                            "start_raw": None,
                            "end_raw": None,
                            "technologies": [
                                _fact("Node.js", 4),
                                _fact("Next.js", 4),
                                _fact("HTML5", 4),
                                _fact("PostgreSQL", 4),
                            ],
                            "responsibilities": [],
                        },
                    ),
                    _section(
                        "project",
                        [5],
                        project={
                            "name": _fact("Plateforme SaaS", 5),
                            "project_type_raw": _fact("Projet personnel", 5),
                            "start_raw": None,
                            "end_raw": None,
                            "technologies": [_fact("React", 5), _fact("Docker", 5)],
                            "activities": [],
                        },
                    ),
                    _section(
                        "project",
                        [6],
                        project={
                            "name": _fact("CLI Rust", 6),
                            "project_type_raw": _fact("Projet open-source", 6),
                            "start_raw": None,
                            "end_raw": None,
                            "technologies": [],
                            "activities": [],
                        },
                    ),
                    _section(
                        "other",
                        [7],
                        certifications=[
                            {
                                "name": _fact("AWS Solutions Architect", 7),
                                "issuer": _fact("Amazon", 7),
                                "date_raw": _fact("2025", 7),
                            }
                        ],
                    ),
                ],
            }
        )

        unassigned = validate_extraction_references(draft, blocks)
        self.assertEqual(unassigned, [8])

    def test_candidate_with_missing_optional_info_leaves_all_blocks_unassigned(self):
        blocks = [{"id": 1, "text": "Profil anonyme", "pages": [1]}]
        draft = ProfileDraftV2.model_validate(
            {
                "name": None,
                "email": None,
                "phone": None,
                "residence_city": None,
                "residence_country": None,
                "declared_titles": [],
                "identity_block_ids": [],
                "sections": [],
            }
        )
        self.assertEqual(validate_extraction_references(draft, blocks), [1])


class CvV2ValidationInvalidTests(unittest.TestCase):
    def test_empty_source_document_rejected(self):
        _, raw_draft = _load_fixture()
        draft = ProfileDraftV2.model_validate(raw_draft)
        with self.assertRaises(ExtractionValidationError):
            validate_extraction_references(draft, [])

    def test_invalid_source_block_id_and_duplicate_original_block_id_rejected(self):
        blocks, raw_draft = _load_fixture()
        draft = ProfileDraftV2.model_validate(raw_draft)

        duplicate_blocks = copy.deepcopy(blocks)
        duplicate_blocks.append({"id": 1, "text": "Doublon", "pages": [1]})
        with self.assertRaises(ExtractionValidationError):
            validate_extraction_references(draft, duplicate_blocks)

        bool_id_blocks = copy.deepcopy(blocks)
        bool_id_blocks[0]["id"] = True
        with self.assertRaises(ExtractionValidationError):
            validate_extraction_references(draft, bool_id_blocks)

        empty_text_blocks = copy.deepcopy(blocks)
        empty_text_blocks[0]["text"] = "   "
        with self.assertRaises(ExtractionValidationError):
            validate_extraction_references(draft, empty_text_blocks)

    def test_nonexistent_block_id_rejected(self):
        blocks, raw_draft = _load_fixture()
        raw_draft["sections"][2]["block_ids"].append(999)
        draft = ProfileDraftV2.model_validate(raw_draft)
        with self.assertRaises(ExtractionValidationError):
            validate_extraction_references(draft, blocks)

    def test_shared_block_ownership_across_sections_allowed_for_merged_blocks(self):
        blocks = [
            {"id": 1, "text": "Salma Exemple", "pages": [1]},
            {
                "id": 2,
                "text": "AWS Solutions Architect | Amazon, 2025 · Langues : français courant, anglais B2",
                "pages": [1],
            },
            {"id": 3, "text": "Centres d'intérêt : lecture", "pages": [1]},
        ]
        draft = ProfileDraftV2.model_validate(
            {
                "name": _fact("Salma Exemple", 1),
                "email": None,
                "phone": None,
                "residence_city": None,
                "residence_country": None,
                "declared_titles": [],
                "identity_block_ids": [1],
                "sections": [
                    _section(
                        "other",
                        [2],
                        certifications=[
                            {
                                "name": _fact("AWS Solutions Architect", 2),
                                "issuer": _fact("Amazon", 2),
                                "date_raw": _fact("2025", 2),
                            }
                        ],
                    ),
                    _section(
                        "languages",
                        [2],
                        languages=[
                            {"name": _fact("français", 2), "level_raw": _fact("courant", 2)},
                            {"name": _fact("anglais", 2), "level_raw": _fact("B2", 2)},
                        ],
                    ),
                ],
            }
        )
        self.assertEqual(validate_extraction_references(draft, blocks), [3])

    def test_duplicate_ownership_inside_section_and_identity_rejected(self):
        blocks, raw_draft = _load_fixture()
        dup_section = copy.deepcopy(raw_draft)
        dup_section["sections"][0]["block_ids"] = [4, 4, 5, 6]
        with self.assertRaises(ExtractionValidationError):
            validate_extraction_references(ProfileDraftV2.model_validate(dup_section), blocks)

        dup_identity = copy.deepcopy(raw_draft)
        dup_identity["identity_block_ids"] = [1, 1, 2, 3]
        with self.assertRaises(ExtractionValidationError):
            validate_extraction_references(ProfileDraftV2.model_validate(dup_identity), blocks)

    def test_identity_block_reused_by_experience_section_rejected(self):
        blocks, raw_draft = _load_fixture()
        raw_draft["sections"][0]["block_ids"].append(1)
        draft = ProfileDraftV2.model_validate(raw_draft)
        with self.assertRaises(ExtractionValidationError):
            validate_extraction_references(draft, blocks)

    def test_invented_facts_rejected_without_leaking_cv_text(self):
        blocks, raw_draft = _load_fixture()

        cases = [
            ("invented technology", lambda d: d["sections"][0]["experience"]["technologies"].append(_fact("Kubernetes", 6))),
            ("invented company", lambda d: d["sections"][0]["experience"].__setitem__("company", _fact("FakeCorp", 4))),
            ("invented candidate name", lambda d: d.__setitem__("name", _fact("Autre Personne", 1))),
            ("invented email", lambda d: d.__setitem__("email", _fact("fake@example.invalid", 3))),
            ("invented language proficiency", lambda d: d["sections"][3]["languages"][0].__setitem__("level_raw", _fact("C1", 10))),
            ("AI-generated normalized date", lambda d: d["sections"][0]["experience"].__setitem__("start_raw", _fact("2025-06", 5))),
        ]
        for label, mutate in cases:
            with self.subTest(case=label):
                candidate_draft = copy.deepcopy(raw_draft)
                mutate(candidate_draft)
                draft = ProfileDraftV2.model_validate(candidate_draft)
                with self.assertRaises(ExtractionValidationError) as ctx:
                    validate_extraction_references(draft, blocks)
                message = str(ctx.exception)
                # Controlled error message must never echo sensitive CV text or emails.
                self.assertNotIn("Salma Exemple", message)
                self.assertNotIn("salma@example.invalid", message)
                self.assertNotIn("Kubernetes", message)
                self.assertNotIn("FakeCorp", message)

    def test_university_city_and_company_city_cannot_be_used_as_residence(self):
        blocks, raw_draft = _load_fixture()

        # University in Rabat (block 11, education section) cannot establish residence.
        uni_draft = copy.deepcopy(raw_draft)
        uni_draft["residence_city"] = _fact("Rabat", 11)
        with self.assertRaises(ExtractionValidationError):
            validate_extraction_references(ProfileDraftV2.model_validate(uni_draft), blocks)

        # Internship in Casablanca (block 4, experience section) cannot establish residence.
        company_draft = copy.deepcopy(raw_draft)
        company_draft["residence_city"] = _fact("Casablanca", 4)
        with self.assertRaises(ExtractionValidationError):
            validate_extraction_references(ProfileDraftV2.model_validate(company_draft), blocks)

    def test_technology_transferred_between_experiences_rejected(self):
        blocks = [
            {"id": 1, "text": "Expérience A — Java et Spring Boot", "pages": [1]},
            {"id": 2, "text": "Expérience B — Python et FastAPI", "pages": [1]},
        ]
        draft = ProfileDraftV2.model_validate(
            {
                "name": None,
                "email": None,
                "phone": None,
                "residence_city": None,
                "residence_country": None,
                "declared_titles": [],
                "identity_block_ids": [],
                "sections": [
                    _section(
                        "experience",
                        [1],
                        experience={
                            "company": None,
                            "position": None,
                            "employment_type_raw": None,
                            "work_city": None,
                            "start_raw": None,
                            "end_raw": None,
                            "technologies": [_fact("Java", 1), _fact("Python", 2)],
                            "responsibilities": [],
                        },
                    ),
                    _section(
                        "experience",
                        [2],
                        experience={
                            "company": None,
                            "position": None,
                            "employment_type_raw": None,
                            "work_city": None,
                            "start_raw": None,
                            "end_raw": None,
                            "technologies": [_fact("Python", 2)],
                            "responsibilities": [],
                        },
                    ),
                ],
            }
        )
        with self.assertRaises(ExtractionValidationError):
            validate_extraction_references(draft, blocks)

    def test_project_technology_transferred_to_employment_rejected(self):
        blocks, raw_draft = _load_fixture()
        # React appears only in block 8 (project section), not in experience blocks [4, 5, 6].
        raw_draft["sections"][0]["experience"]["technologies"].append(_fact("React", 8))
        draft = ProfileDraftV2.model_validate(raw_draft)
        with self.assertRaises(ExtractionValidationError):
            validate_extraction_references(draft, blocks)

    def test_identity_fact_referencing_summary_or_experience_block_rejected(self):
        blocks = [
            {"id": 1, "text": "Salma Exemple", "pages": [1]},
            {"id": 2, "text": "Contact : salma@example.invalid — Résumé", "pages": [1]},
        ]
        # Email cannot reference a summary block; it must come from identity_block_ids.
        draft = ProfileDraftV2.model_validate(
            {
                "name": _fact("Salma Exemple", 1),
                "email": _fact("salma@example.invalid", 2),
                "phone": None,
                "residence_city": None,
                "residence_country": None,
                "declared_titles": [],
                "identity_block_ids": [1],
                "sections": [_section("summary", [2])],
            }
        )
        with self.assertRaises(ExtractionValidationError):
            validate_extraction_references(draft, blocks)

    def test_fact_referencing_unassigned_block_rejected(self):
        blocks, raw_draft = _load_fixture()
        raw_draft["declared_titles"].append(_fact("lecture", 12))
        draft = ProfileDraftV2.model_validate(raw_draft)
        with self.assertRaises(ExtractionValidationError):
            validate_extraction_references(draft, blocks)

    def test_non_profile_draft_instance_rejected(self):
        blocks, raw_draft = _load_fixture()
        with self.assertRaises(ExtractionValidationError):
            validate_extraction_references(raw_draft, blocks)  # type: ignore[arg-type]


if __name__ == "__main__":
    unittest.main()
