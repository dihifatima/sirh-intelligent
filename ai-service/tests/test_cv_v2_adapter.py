"""Unit tests for V2 configuration, residence projection, adapter parity, and consumers."""

from __future__ import annotations

import copy
import json
import unittest
from pathlib import Path
from typing import Any
from unittest.mock import patch

from app.core.config import (
    OPENROUTER_EMBED_DIMENSION,
    OPENROUTER_EMBED_MODEL,
)
from app.cv import (
    CvConfigurationError,
    DEFAULT_CV_V2_MAX_TOKENS,
    DEFAULT_CV_V2_MODEL,
    ProfileDraftV2,
    build_passages,
    load_cv_extraction_settings,
)
from app.cv.adapter import (
    adapt_v2_to_legacy_profile,
    resolve_current_residence_city,
)
from app.cv.extractor import V2ExtractionResult

FIXTURE_DIR = Path(__file__).resolve().parent / "fixtures" / "cv_v2"


def _load_fixture() -> tuple[list[dict[str, Any]], dict[str, Any]]:
    blocks = json.loads((FIXTURE_DIR / "example_blocks.json").read_text(encoding="utf-8"))
    draft = json.loads((FIXTURE_DIR / "example_draft.json").read_text(encoding="utf-8"))
    return blocks, draft


def _make_extraction(draft_dict: dict[str, Any], unassigned: list[int]) -> V2ExtractionResult:
    return V2ExtractionResult(
        draft=ProfileDraftV2.model_validate(draft_dict),
        unassigned_block_ids=unassigned,
        model=DEFAULT_CV_V2_MODEL,
        schema_version="cv_v2.1",
        prompt_version="2026-12-25.v1",
        attempts=1,
        usage={"prompt_tokens": 300, "completion_tokens": 200, "total_tokens": 500},
        elapsed_ms=42,
    )


def _minimal_draft(
    *,
    identity_block_ids: list[int],
    residence_city: dict[str, Any] | None,
    sections: list[dict[str, Any]] | None = None,
) -> ProfileDraftV2:
    return ProfileDraftV2.model_validate(
        {
            "name": None,
            "email": None,
            "phone": None,
            "residence_city": residence_city,
            "residence_country": None,
            "declared_titles": [],
            "identity_block_ids": identity_block_ids,
            "sections": sections or [],
        }
    )


def _summary_section(block_ids: list[int]) -> dict[str, Any]:
    return {
        "kind": "summary",
        "block_ids": block_ids,
        "experience": None,
        "project": None,
        "declared_skills": [],
        "languages": [],
        "education": [],
        "certifications": [],
    }


class ConfigurationTests(unittest.TestCase):
    def test_unset_defaults_to_v2_and_rejects_removed_v1(self):
        unset = load_cv_extraction_settings({})
        self.assertEqual(unset.version, "v2")
        self.assertEqual(unset.v2_model, DEFAULT_CV_V2_MODEL)
        self.assertEqual(unset.v2_max_tokens, DEFAULT_CV_V2_MAX_TOKENS)

        with self.assertRaises(CvConfigurationError):
            load_cv_extraction_settings({"CV_EXTRACTION_VERSION": "v1"})

    def test_v2_defaults_and_overrides(self):
        default_v2 = load_cv_extraction_settings({"CV_EXTRACTION_VERSION": "v2"})
        self.assertEqual(default_v2.version, "v2")
        self.assertEqual(default_v2.v2_model, DEFAULT_CV_V2_MODEL)
        self.assertEqual(default_v2.v2_max_tokens, DEFAULT_CV_V2_MAX_TOKENS)

        custom_v2 = load_cv_extraction_settings(
            {
                "CV_EXTRACTION_VERSION": " V2 ",
                "CV_V2_MODEL": "deepseek/deepseek-v4.1-flash-1214",
                "CV_V2_MAX_TOKENS": "20480",
            }
        )
        self.assertEqual(custom_v2.version, "v2")
        self.assertEqual(custom_v2.v2_max_tokens, 20480)

    def test_invalid_configuration_values_rejected(self):
        invalid_envs = [
            {"CV_EXTRACTION_VERSION": "v3"},
            {"CV_EXTRACTION_VERSION": "auto"},
            {"CV_EXTRACTION_VERSION": "v2", "CV_V2_MODEL": ""},
            {"CV_EXTRACTION_VERSION": "v2", "CV_V2_MODEL": "deepseek/deepseek-v4:latest"},
            {"CV_EXTRACTION_VERSION": "v2", "CV_V2_MODEL": "deepseek/latest"},
            {"CV_EXTRACTION_VERSION": "v2", "CV_V2_MODEL": "bad model name"},
            {"CV_EXTRACTION_VERSION": "v2", "CV_V2_MAX_TOKENS": "abc"},
            {"CV_EXTRACTION_VERSION": "v2", "CV_V2_MAX_TOKENS": "1024"},
            {"CV_EXTRACTION_VERSION": "v2", "CV_V2_MAX_TOKENS": "99999"},
        ]
        for env in invalid_envs:
            with self.subTest(env=env):
                with self.assertRaises(CvConfigurationError):
                    load_cv_extraction_settings(env)


class ResidenceProjectionTests(unittest.TestCase):
    def test_fixture_explicit_marrakech_residence_projected_ignoring_employer_and_school(self):
        blocks, raw_draft = _load_fixture()
        draft = ProfileDraftV2.model_validate(raw_draft)
        self.assertEqual(resolve_current_residence_city(draft, blocks), "Marrakech")

    def test_origin_and_residence_in_same_block_supports_only_current_residence(self):
        blocks = [{"id": 1, "text": "Originaire de Rabat, réside à Marrakech", "pages": [1]}]

        marrakech = _minimal_draft(
            identity_block_ids=[1],
            residence_city={"text": "Marrakech", "block_id": 1},
        )
        self.assertEqual(resolve_current_residence_city(marrakech, blocks), "Marrakech")

        rabat = _minimal_draft(
            identity_block_ids=[1],
            residence_city={"text": "Rabat", "block_id": 1},
        )
        self.assertIsNone(resolve_current_residence_city(rabat, blocks))

    def test_school_in_summary_block_does_not_establish_residence(self):
        blocks = [
            {"id": 1, "text": "Salma Exemple", "pages": [1]},
            {"id": 2, "text": "Diplômée de l'École Exemple basée à Rabat.", "pages": [1]},
        ]
        draft = _minimal_draft(
            identity_block_ids=[1],
            residence_city={"text": "Rabat", "block_id": 2},
            sections=[_summary_section([2])],
        )
        self.assertIsNone(resolve_current_residence_city(draft, blocks))

    def test_conflicting_residence_cities_return_none(self):
        blocks_two_lines = [
            {"id": 1, "text": "Basée à Marrakech", "pages": [1]},
            {"id": 2, "text": "Réside à Casablanca", "pages": [1]},
        ]
        draft_two = _minimal_draft(
            identity_block_ids=[1, 2],
            residence_city={"text": "Marrakech", "block_id": 1},
        )
        self.assertIsNone(resolve_current_residence_city(draft_two, blocks_two_lines))

        blocks_slash = [{"id": 1, "text": "Basée à Marrakech / Casablanca", "pages": [1]}]
        draft_slash = _minimal_draft(
            identity_block_ids=[1],
            residence_city={"text": "Marrakech", "block_id": 1},
        )
        self.assertIsNone(resolve_current_residence_city(draft_slash, blocks_slash))

    def test_bare_or_unknown_location_returns_none(self):
        bare_blocks = [{"id": 1, "text": "Salma Exemple — Marrakech", "pages": [1]}]
        bare_draft = _minimal_draft(
            identity_block_ids=[1],
            residence_city={"text": "Marrakech", "block_id": 1},
        )
        self.assertIsNone(resolve_current_residence_city(bare_draft, bare_blocks))

        unknown_draft = _minimal_draft(identity_block_ids=[1], residence_city=None)
        self.assertIsNone(resolve_current_residence_city(unknown_draft, bare_blocks))

    def test_english_based_in_phrase_supported_and_relocation_rejected(self):
        en_blocks = [{"id": 1, "text": "Currently based in Rabat, Morocco", "pages": [1]}]
        en_draft = _minimal_draft(
            identity_block_ids=[1],
            residence_city={"text": "Rabat", "block_id": 1},
        )
        self.assertEqual(resolve_current_residence_city(en_draft, en_blocks), "Rabat")

        reloc_blocks = [{"id": 1, "text": "Willing to relocate, target city: Paris", "pages": [1]}]
        reloc_draft = _minimal_draft(
            identity_block_ids=[1],
            residence_city={"text": "Paris", "block_id": 1},
        )
        self.assertIsNone(resolve_current_residence_city(reloc_draft, reloc_blocks))


class ComparableAdapterAndConsumerTests(unittest.TestCase):
    def test_adapter_reconstructs_sections_unassigned_blocks_and_clean_passages(self):
        blocks, raw_draft = _load_fixture()
        v2_profile = adapt_v2_to_legacy_profile(_make_extraction(raw_draft, [12]), copy.deepcopy(blocks))

        self.assertEqual(v2_profile["name"], "Salma Exemple")
        self.assertEqual(v2_profile["email"], "salma@example.invalid")
        self.assertIsNone(v2_profile["phone"])
        self.assertEqual(v2_profile["identity_block_ids"], [1, 2, 3])
        self.assertEqual(
            [s["kind"] for s in v2_profile["sections"]],
            ["experience", "project", "skills", "languages", "education", "other"],
        )

        # Block 12 preserved once in one trailing 'other' section.
        self.assertEqual(v2_profile["sections"][-1]["kind"], "other")
        self.assertEqual(v2_profile["sections"][-1]["block_ids"], [12])
        self.assertEqual(v2_profile["sections"][-1]["text"], "Centres d'intérêt : lecture")
        self.assertEqual(v2_profile["location"], "Marrakech")
        self.assertIn("extraction_v2", v2_profile)

        v2_passages = build_passages(v2_profile, blocks)
        self.assertEqual(len(v2_passages), 3)
        # Unassigned block 12 and extraction_v2 metadata never leak into indexed passages.
        for passage in v2_passages:
            self.assertNotIn("lecture", passage["text"])
            self.assertNotIn("extraction_v2", passage["text"])

    def test_adapter_supports_shared_merged_block_across_other_and_languages(self):
        blocks = [
            {"id": 1, "text": "Salma Exemple", "pages": [1], "docling_ref": "#/texts/0"},
            {
                "id": 2,
                "text": "Compétences : Java, Docker",
                "pages": [1],
                "docling_ref": "#/texts/1",
            },
            {
                "id": 3,
                "text": "Agile Project Management | Google, 2026 Langues : français courant, arabe natif",
                "pages": [1],
                "docling_ref": "#/texts/2",
            },
            {"id": 4, "text": "CERTIFICATS ET LANGUES", "pages": [1], "docling_ref": "#/texts/3"},
        ]
        draft_dict = {
            "name": {"text": "Salma Exemple", "block_id": 1},
            "email": None,
            "phone": None,
            "residence_city": None,
            "residence_country": None,
            "declared_titles": [],
            "identity_block_ids": [1],
            "sections": [
                {
                    "kind": "skills",
                    "block_ids": [2],
                    "experience": None,
                    "project": None,
                    "declared_skills": [{"text": "Java", "block_id": 2}],
                    "languages": [],
                    "education": [],
                    "certifications": [],
                },
                {
                    "kind": "other",
                    "block_ids": [3],
                    "experience": None,
                    "project": None,
                    "declared_skills": [],
                    "languages": [],
                    "education": [],
                    "certifications": [
                        {
                            "name": {"text": "Agile Project Management", "block_id": 3},
                            "issuer": {"text": "Google", "block_id": 3},
                            "date_raw": {"text": "2026", "block_id": 3},
                        }
                    ],
                },
                {
                    "kind": "languages",
                    "block_ids": [3],
                    "experience": None,
                    "project": None,
                    "declared_skills": [],
                    "languages": [
                        {"name": {"text": "français", "block_id": 3}, "level_raw": {"text": "courant", "block_id": 3}},
                        {"name": {"text": "arabe", "block_id": 3}, "level_raw": {"text": "natif", "block_id": 3}},
                    ],
                    "education": [],
                    "certifications": [],
                },
            ],
        }
        profile = adapt_v2_to_legacy_profile(_make_extraction(draft_dict, [4]), blocks)
        self.assertEqual([s["kind"] for s in profile["sections"]], ["skills", "other", "languages", "other"])
        self.assertEqual(profile["sections"][1]["block_ids"], [3])
        self.assertEqual(profile["sections"][2]["block_ids"], [3])
        self.assertEqual(profile["sections"][3]["block_ids"], [4])
        self.assertNotIn("français", profile["sections"][1]["text"])
        self.assertNotIn("Agile Project Management", profile["sections"][2]["text"])
        self.assertEqual(len(profile["extraction_v2"]["draft"]["sections"][1]["certifications"]), 1)
        self.assertEqual(len(profile["extraction_v2"]["draft"]["sections"][2]["languages"]), 2)
        passages = build_passages(profile, blocks)
        self.assertEqual(len(passages), 1)
        self.assertEqual(passages[0]["section"], "skills")

    def test_shared_block_keeps_highlights_out_of_experience_passages(self):
        original = "Emploi : Développement Java\nHighlights : PowerShell personnel"
        blocks = [{"id": 1, "text": original, "pages": [2], "docling_ref": "#/texts/0"}]
        experience = {
            "company": None, "position": {"text": "Développement Java", "block_id": 1},
            "employment_type_raw": None, "work_city": None, "start_raw": None, "end_raw": None,
            "technologies": [{"text": "Java", "block_id": 1}], "responsibilities": [],
        }
        draft = _minimal_draft(identity_block_ids=[], residence_city=None)
        sections = [
            {"kind": kind, "block_ids": [1], "experience": activity, "project": None,
             "declared_skills": [], "languages": [], "education": [], "certifications": []}
            for kind, activity in (("experience", experience), ("other", None))
        ]
        profile = adapt_v2_to_legacy_profile(_make_extraction({**draft.model_dump(), "sections": sections}, []), blocks)
        passage, = build_passages(profile, blocks)
        self.assertIn("Développement Java", passage["text"])
        self.assertNotIn("PowerShell", passage["text"])
        self.assertEqual(passage["page_refs"][0]["pages"], [2])
        self.assertEqual(blocks[0]["text"], original)

    def test_spring_boot_import_contract_compatibility(self):
        """Verify adapted payload satisfies every structural check in CandidateImportService.java."""
        blocks, raw_draft = _load_fixture()
        v2_profile = adapt_v2_to_legacy_profile(_make_extraction(raw_draft, [12]), blocks)
        passages = build_passages(v2_profile, blocks)
        for passage in passages:
            passage["embedding"] = [1.0] + [0.0] * (OPENROUTER_EMBED_DIMENSION - 1)

        response = {
            "profile": v2_profile,
            "blocks": blocks,
            "passages": passages,
            "embedding_model": OPENROUTER_EMBED_MODEL,
            "embedding_dimensions": OPENROUTER_EMBED_DIMENSION,
        }

        # Exact top-level keys expected by CandidateImportService.java
        self.assertEqual(
            set(response.keys()),
            {"profile", "blocks", "passages", "embedding_model", "embedding_dimensions"},
        )
        self.assertEqual(response["embedding_model"], "qwen/qwen3-embedding-8b")
        self.assertEqual(response["embedding_dimensions"], 4096)

        block_ids = {block["id"] for block in response["blocks"]}
        self.assertTrue(all(isinstance(bid, int) and bid >= 1 for bid in block_ids))
        self.assertTrue(all(bid in block_ids for bid in response["profile"]["identity_block_ids"]))
        self.assertEqual(response["profile"]["location"], "Marrakech")
        self.assertGreater(len(response["passages"]), 0)
        for passage in response["passages"]:
            self.assertIn(passage["section"], {"experience", "project", "skills"})
            self.assertGreater(len(passage["page_refs"]), 0)
            for ref in passage["page_refs"]:
                self.assertIn(ref["block_id"], block_ids)
                self.assertIsInstance(ref["pages"], list)
            self.assertEqual(len(passage["embedding"]), 4096)


if __name__ == "__main__":
    unittest.main()
