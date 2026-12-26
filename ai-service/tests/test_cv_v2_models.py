"""Unit tests for V2 enriched CV extraction Pydantic models and JSON Schema."""

from __future__ import annotations

import copy
import json
import unittest
from pathlib import Path
from typing import Any

from pydantic import ValidationError

from app.cv import (
    CertificationDraftV2,
    EducationDraftV2,
    EvidenceFact,
    ExperienceDraftV2,
    LanguageDraftV2,
    ProfileDraftV2,
    ProjectDraftV2,
    SectionDraftV2,
    profile_draft_v2_json_schema,
)

FIXTURE_DIR = Path(__file__).resolve().parent / "fixtures" / "cv_v2"
SCHEMA_FILE = Path(__file__).resolve().parent.parent / "app" / "cv" / "profile_draft_v2.schema.json"


def _fact(text: str, block_id: int) -> dict[str, Any]:
    return {"text": text, "block_id": block_id}


def _empty_section(kind: str, block_ids: list[int], **overrides: Any) -> dict[str, Any]:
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


def _minimal_experience(**overrides: Any) -> dict[str, Any]:
    base: dict[str, Any] = {
        "company": None,
        "position": None,
        "employment_type_raw": None,
        "work_city": None,
        "start_raw": None,
        "end_raw": None,
        "technologies": [],
        "responsibilities": [],
    }
    base.update(overrides)
    return base


def _minimal_project(**overrides: Any) -> dict[str, Any]:
    base: dict[str, Any] = {
        "name": None,
        "project_type_raw": None,
        "start_raw": None,
        "end_raw": None,
        "technologies": [],
        "activities": [],
    }
    base.update(overrides)
    return base


def _minimal_profile(**overrides: Any) -> dict[str, Any]:
    base: dict[str, Any] = {
        "name": None,
        "email": None,
        "phone": None,
        "residence_city": None,
        "residence_country": None,
        "declared_titles": [],
        "identity_block_ids": [],
        "sections": [],
    }
    base.update(overrides)
    return base


class CvV2ModelValidTests(unittest.TestCase):
    def test_valid_complete_fixture_parses_and_roundtrips(self):
        raw = json.loads((FIXTURE_DIR / "example_draft.json").read_text(encoding="utf-8"))
        draft = ProfileDraftV2.model_validate(raw)
        self.assertEqual(draft.name, EvidenceFact(text="Salma Exemple", block_id=1))
        self.assertIsNone(draft.phone)
        self.assertEqual(len(draft.sections), 5)

        dumped = draft.model_dump()
        self.assertEqual(dumped, raw)

        reparsed = ProfileDraftV2.model_validate_json(draft.model_dump_json())
        self.assertEqual(reparsed, draft)

    def test_candidate_with_missing_optional_information(self):
        draft = ProfileDraftV2.model_validate(_minimal_profile())
        self.assertIsNone(draft.name)
        self.assertIsNone(draft.email)
        self.assertIsNone(draft.phone)
        self.assertIsNone(draft.residence_city)
        self.assertIsNone(draft.residence_country)
        self.assertEqual(draft.declared_titles, [])
        self.assertEqual(draft.identity_block_ids, [])
        self.assertEqual(draft.sections, [])

    def test_multiple_experiences_projects_and_declared_titles(self):
        payload = _minimal_profile(
            declared_titles=[
                _fact("Développeur Backend Java", 1),
                _fact("Architecte Cloud", 1),
            ],
            identity_block_ids=[1],
            sections=[
                _empty_section(
                    "experience",
                    [2],
                    experience=_minimal_experience(
                        company=_fact("Entreprise A", 2),
                        start_raw=_fact("Janvier 2023", 2),
                        end_raw=_fact("Présent", 2),
                    ),
                ),
                _empty_section(
                    "experience",
                    [3],
                    experience=_minimal_experience(
                        company=_fact("Entreprise B", 3),
                        start_raw=None,
                        end_raw=None,
                    ),
                ),
                _empty_section(
                    "project",
                    [4],
                    project=_minimal_project(
                        name=_fact("Projet A", 4),
                        project_type_raw=_fact("Projet personnel", 4),
                    ),
                ),
                _empty_section(
                    "project",
                    [5],
                    project=_minimal_project(
                        name=_fact("Projet B", 5),
                        project_type_raw=_fact("Open-source", 5),
                    ),
                ),
            ],
        )
        draft = ProfileDraftV2.model_validate(payload)
        self.assertEqual(len(draft.declared_titles), 2)
        self.assertEqual(len(draft.sections), 4)
        self.assertEqual(draft.sections[0].experience.end_raw.text, "Présent")
        self.assertIsNone(draft.sections[1].experience.start_raw)

    def test_experience_present_wording_variants_preserved_verbatim(self):
        for wording in ("Présent", "Present", "Aujourd'hui", "Current"):
            exp = ExperienceDraftV2.model_validate(
                _minimal_experience(start_raw=_fact("2024", 2), end_raw=_fact(wording, 2))
            )
            self.assertEqual(exp.end_raw.text, wording)

    def test_languages_with_and_without_proficiency(self):
        section = SectionDraftV2.model_validate(
            _empty_section(
                "languages",
                [10],
                languages=[
                    {"name": _fact("Arabe", 10), "level_raw": _fact("Langue maternelle", 10)},
                    {"name": _fact("Anglais", 10), "level_raw": None},
                ],
            )
        )
        self.assertEqual(len(section.languages), 2)
        self.assertEqual(section.languages[0].level_raw.text, "Langue maternelle")
        self.assertIsNone(section.languages[1].level_raw)

    def test_technologies_with_special_characters_preserved(self):
        special_techs = ["C++", "C#", ".NET", "Node.js", "Next.js", "CI/CD", "HTML5", "PostgreSQL"]
        section = SectionDraftV2.model_validate(
            _empty_section(
                "skills",
                [9],
                declared_skills=[_fact(tech, 9) for tech in special_techs],
            )
        )
        self.assertEqual([item.text for item in section.declared_skills], special_techs)

    def test_summary_allows_declared_skills_and_languages(self):
        section = SectionDraftV2.model_validate(
            _empty_section(
                "summary",
                [2],
                declared_skills=[_fact("Python", 2)],
                languages=[{"name": _fact("Français", 2), "level_raw": _fact("Courant", 2)}],
            )
        )
        self.assertEqual(section.kind, "summary")
        self.assertEqual(len(section.declared_skills), 1)
        self.assertEqual(len(section.languages), 1)

    def test_certifications_allowed_in_education_and_other(self):
        cert = {"name": _fact("AWS Certified Cloud Practitioner", 11), "issuer": _fact("AWS", 11), "date_raw": _fact("2025", 11)}
        edu_section = SectionDraftV2.model_validate(_empty_section("education", [11], certifications=[cert]))
        other_section = SectionDraftV2.model_validate(_empty_section("other", [12], certifications=[cert]))
        self.assertEqual(len(edu_section.certifications), 1)
        self.assertEqual(len(other_section.certifications), 1)

    def test_json_schema_generation_and_synced_artifact(self):
        schema = profile_draft_v2_json_schema()
        self.assertEqual(schema["title"], "ProfileDraftV2")
        self.assertEqual(schema["type"], "object")
        self.assertIs(schema["additionalProperties"], False)
        expected_root_keys = {
            "name",
            "email",
            "phone",
            "residence_city",
            "residence_country",
            "declared_titles",
            "identity_block_ids",
            "sections",
        }
        self.assertEqual(set(schema["required"]), expected_root_keys)
        self.assertEqual(set(schema["properties"].keys()), expected_root_keys)

        defs = schema["$defs"]
        for model_name in (
            "EvidenceFact",
            "ExperienceDraftV2",
            "ProjectDraftV2",
            "LanguageDraftV2",
            "EducationDraftV2",
            "CertificationDraftV2",
            "SectionDraftV2",
        ):
            self.assertIn(model_name, defs)
            self.assertIs(defs[model_name]["additionalProperties"], False)
            self.assertEqual(
                set(defs[model_name]["required"]),
                set(defs[model_name]["properties"].keys()),
            )

        saved_schema = json.loads(SCHEMA_FILE.read_text(encoding="utf-8"))
        self.assertEqual(saved_schema, schema)


class CvV2ModelInvalidTests(unittest.TestCase):
    def test_empty_and_whitespace_only_evidence_text_rejected(self):
        for bad_text in ("", "   ", "\t\n "):
            with self.subTest(bad_text=repr(bad_text)):
                with self.assertRaises(ValidationError):
                    EvidenceFact(text=bad_text, block_id=1)

    def test_invalid_block_id_types_and_non_positive_values_rejected(self):
        for bad_id in (0, -1, True, False, "1", 1.0, None):
            with self.subTest(bad_id=repr(bad_id)):
                with self.assertRaises(ValidationError):
                    EvidenceFact.model_validate({"text": "Java", "block_id": bad_id})

    def test_unexpected_model_properties_and_ai_derived_fields_rejected(self):
        with self.assertRaises(ValidationError):
            EvidenceFact.model_validate({"text": "Java", "block_id": 1, "confidence": 0.9})

        for forbidden_field, value in (
            ("duration_months", 12),
            ("total_years", 3),
            ("seniority_level", "Senior"),
            ("normalized_employment_type", "internship"),
            ("is_current", True),
        ):
            with self.subTest(forbidden_field=forbidden_field):
                payload = _minimal_experience(**{forbidden_field: value})
                with self.assertRaises(ValidationError):
                    ExperienceDraftV2.model_validate(payload)

        with self.assertRaises(ValidationError):
            ProfileDraftV2.model_validate(_minimal_profile(extra_field="unexpected"))

        with self.assertRaises(ValidationError):
            ProjectDraftV2.model_validate(_minimal_project(used_professionally=True))

        with self.assertRaises(ValidationError):
            LanguageDraftV2.model_validate(
                {"name": _fact("Français", 10), "level_raw": _fact("Courant", 10), "cefr": "C1"}
            )

        with self.assertRaises(ValidationError):
            CertificationDraftV2.model_validate(
                {"name": _fact("AWS", 11), "issuer": None, "date_raw": None, "verified": True}
            )

    def test_missing_required_keys_rejected(self):
        raw = copy.deepcopy(_minimal_profile())
        del raw["phone"]
        with self.assertRaises(ValidationError):
            ProfileDraftV2.model_validate(raw)

    def test_invalid_section_kind_rejected(self):
        with self.assertRaises(ValidationError):
            SectionDraftV2.model_validate(_empty_section("internship", [4]))

    def test_empty_section_block_list_rejected(self):
        with self.assertRaises(ValidationError):
            SectionDraftV2.model_validate(_empty_section("skills", []))

    def test_experience_section_requires_experience_payload(self):
        with self.assertRaises(ValidationError):
            SectionDraftV2.model_validate(_empty_section("experience", [4], experience=None))

    def test_project_section_requires_project_payload(self):
        with self.assertRaises(ValidationError):
            SectionDraftV2.model_validate(_empty_section("project", [7], project=None))

    def test_experience_details_attached_to_wrong_section_rejected(self):
        for wrong_kind in ("project", "skills", "summary", "education", "languages", "other"):
            with self.subTest(wrong_kind=wrong_kind):
                extra = {"project": _minimal_project()} if wrong_kind == "project" else {}
                with self.assertRaises(ValidationError):
                    SectionDraftV2.model_validate(
                        _empty_section(wrong_kind, [4], experience=_minimal_experience(), **extra)
                    )

    def test_project_details_attached_to_wrong_section_rejected(self):
        for wrong_kind in ("experience", "skills", "summary", "education", "languages", "other"):
            with self.subTest(wrong_kind=wrong_kind):
                extra = {"experience": _minimal_experience()} if wrong_kind == "experience" else {}
                with self.assertRaises(ValidationError):
                    SectionDraftV2.model_validate(
                        _empty_section(wrong_kind, [7], project=_minimal_project(), **extra)
                    )

    def test_cross_field_section_mismatches_rejected(self):
        # Declared skills in experience / education / other rejected.
        with self.assertRaises(ValidationError):
            SectionDraftV2.model_validate(
                _empty_section(
                    "experience",
                    [4],
                    experience=_minimal_experience(),
                    declared_skills=[_fact("Java", 4)],
                )
            )
        # Certifications in skills section rejected (e.g., AWS in skills != certification).
        with self.assertRaises(ValidationError):
            SectionDraftV2.model_validate(
                _empty_section(
                    "skills",
                    [9],
                    certifications=[{"name": _fact("AWS", 9), "issuer": None, "date_raw": None}],
                )
            )
        # Education in other section rejected.
        with self.assertRaises(ValidationError):
            SectionDraftV2.model_validate(
                _empty_section(
                    "other",
                    [11],
                    education=[
                        {
                            "qualification": _fact("Master", 11),
                            "institution": None,
                            "dates_raw": None,
                        }
                    ],
                )
            )
        # Languages in skills section rejected.
        with self.assertRaises(ValidationError):
            SectionDraftV2.model_validate(
                _empty_section(
                    "skills",
                    [10],
                    languages=[{"name": _fact("Français", 10), "level_raw": None}],
                )
            )

    def test_all_null_education_entry_rejected(self):
        with self.assertRaises(ValidationError):
            EducationDraftV2.model_validate(
                {"qualification": None, "institution": None, "dates_raw": None}
            )


if __name__ == "__main__":
    unittest.main()
