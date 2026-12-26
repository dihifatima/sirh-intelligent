"""Numerical experience bounds and Step 03 end-to-end FastAPI integration tests."""

from __future__ import annotations

import copy
import json
import os
import unittest
from datetime import date, datetime
from pathlib import Path
from typing import Any
from unittest.mock import patch

import httpx
from fastapi.testclient import TestClient

from app.api import app
from app.core.config import (
    OPENROUTER_EMBED_DIMENSION,
    OPENROUTER_EMBED_MODEL,
    OPENROUTER_EMBED_URL,
    OPENROUTER_URL,
)
from app.cv import (
    DEFAULT_CV_V2_MODEL,
    ProfileDraftV2,
    build_passages,
    calculate_experience,
    normalize_profile_v2,
)
from app.search.verification.evidence_catalog import build_candidate_evidence_catalog
from app.cv.adapter import adapt_v2_to_legacy_profile, resolve_current_residence_city
from app.cv.extractor import V2ExtractionResult

FIXTURE_DIR = Path(__file__).resolve().parent / "fixtures" / "cv_v2"
PDF_FILES = {"file": ("cv.pdf", b"%PDF-1.4\nsynthetic", "application/pdf")}


def _load_fixture() -> tuple[list[dict[str, Any]], dict[str, Any]]:
    blocks = json.loads((FIXTURE_DIR / "example_blocks.json").read_text(encoding="utf-8"))
    draft = json.loads((FIXTURE_DIR / "example_draft.json").read_text(encoding="utf-8"))
    return blocks, draft


def _build_norm_from_experiences(
    entries: list[dict[str, Any]],
    *,
    projects: list[dict[str, Any]] | None = None,
    declared_skills: list[str] | None = None,
):
    blocks: list[dict[str, Any]] = []
    sections: list[dict[str, Any]] = []

    for entry in entries:
        bid = len(blocks) + 1
        emp_type = entry.get("employment_type_raw", "CDI")
        start = entry.get("start_raw")
        end = entry.get("end_raw")
        techs = entry.get("technologies", ["Java"])
        parts = [p for p in (emp_type, start, end, *techs) if p]
        blocks.append({"id": bid, "text": " | ".join(parts), "pages": [1]})
        sections.append(
            {
                "kind": "experience",
                "block_ids": [bid],
                "experience": {
                    "company": None,
                    "position": None,
                    "employment_type_raw": {"text": emp_type, "block_id": bid} if emp_type else None,
                    "work_city": None,
                    "start_raw": {"text": start, "block_id": bid} if start is not None else None,
                    "end_raw": {"text": end, "block_id": bid} if end is not None else None,
                    "technologies": [{"text": t, "block_id": bid} for t in techs],
                    "responsibilities": [],
                },
                "project": None,
                "declared_skills": [],
                "languages": [],
                "education": [],
                "certifications": [],
            }
        )

    for proj in projects or []:
        bid = len(blocks) + 1
        start = proj.get("start_raw")
        end = proj.get("end_raw")
        techs = proj.get("technologies", ["Java"])
        ptype = proj.get("project_type_raw", "Projet personnel")
        parts = [p for p in (ptype, start, end, *techs) if p]
        blocks.append({"id": bid, "text": " | ".join(parts), "pages": [1]})
        sections.append(
            {
                "kind": "project",
                "block_ids": [bid],
                "experience": None,
                "project": {
                    "name": None,
                    "project_type_raw": {"text": ptype, "block_id": bid} if ptype else None,
                    "start_raw": {"text": start, "block_id": bid} if start is not None else None,
                    "end_raw": {"text": end, "block_id": bid} if end is not None else None,
                    "technologies": [{"text": t, "block_id": bid} for t in techs],
                    "activities": [],
                },
                "declared_skills": [],
                "languages": [],
                "education": [],
                "certifications": [],
            }
        )

    if declared_skills:
        bid = len(blocks) + 1
        blocks.append({"id": bid, "text": ", ".join(declared_skills), "pages": [1]})
        sections.append(
            {
                "kind": "skills",
                "block_ids": [bid],
                "experience": None,
                "project": None,
                "declared_skills": [{"text": s, "block_id": bid} for s in declared_skills],
                "languages": [],
                "education": [],
                "certifications": [],
            }
        )

    draft = ProfileDraftV2.model_validate(
        {
            "name": None,
            "email": None,
            "phone": None,
            "residence_city": None,
            "residence_country": None,
            "declared_titles": [],
            "identity_block_ids": [],
            "sections": sections,
        }
    )
    return normalize_profile_v2(draft, blocks=blocks, approved_location=None)


class RequiredNumericalExperienceTests(unittest.TestCase):
    def test_all_nine_required_calendar_month_table_cases(self):
        table_cases = [
            (
                "Juin 2025 to Septembre 2025",
                [{"start_raw": "Juin 2025", "end_raw": "Septembre 2025"}],
                date(2026, 1, 1),
                2,
                4,
            ),
            (
                "2024-01 to 2024-01",
                [{"start_raw": "2024-01", "end_raw": "2024-01"}],
                date(2026, 1, 1),
                0,
                1,
            ),
            (
                "2024-01 to 2024-12",
                [{"start_raw": "2024-01", "end_raw": "2024-12"}],
                date(2026, 1, 1),
                10,
                12,
            ),
            (
                "2020 to 2022 at year precision",
                [{"start_raw": "2020", "end_raw": "2022"}],
                date(2026, 1, 1),
                12,
                36,
            ),
            (
                "2024-02-01 to 2024-02-29",
                [{"start_raw": "2024-02-01", "end_raw": "2024-02-29"}],
                date(2026, 1, 1),
                1,
                1,
            ),
            (
                "2024-01..2024-06 + 2024-04..2024-09",
                [
                    {"start_raw": "2024-01", "end_raw": "2024-06"},
                    {"start_raw": "2024-04", "end_raw": "2024-09"},
                ],
                date(2026, 1, 1),
                7,
                9,
            ),
            (
                "2024-01..2024-03 + 2024-04..2024-06",
                [
                    {"start_raw": "2024-01", "end_raw": "2024-03"},
                    {"start_raw": "2024-04", "end_raw": "2024-06"},
                ],
                date(2026, 1, 1),
                2,
                6,
            ),
            (
                "2024-01 to Present as of 2024-04-15",
                [{"start_raw": "2024-01", "end_raw": "Present"}],
                date(2024, 4, 15),
                2,
                4,
            ),
            (
                "2024-01 to Present as of 2024-05-31",
                [{"start_raw": "2024-01", "end_raw": "Present"}],
                date(2024, 5, 31),
                4,
                5,
            ),
        ]
        for label, entries, as_of, expected_guaranteed, expected_possible in table_cases:
            with self.subTest(case=label):
                norm = _build_norm_from_experiences(entries)
                bounds = calculate_experience(norm, as_of=as_of, scope={"employment"})
                self.assertEqual(bounds.completeness, "complete")
                self.assertTrue(bounds.has_qualifying_evidence)
                self.assertEqual(bounds.guaranteed_activity_months, expected_guaranteed)
                self.assertEqual(bounds.possible_activity_months, expected_possible)
                self.assertLessEqual(bounds.guaranteed_activity_months, bounds.possible_activity_months)

    def test_step01_fixture_internship_scope_vs_employment_scope(self):
        blocks, raw_draft = _load_fixture()
        draft = ProfileDraftV2.model_validate(raw_draft)
        norm = normalize_profile_v2(
            draft,
            blocks=blocks,
            approved_location=resolve_current_residence_city(draft, blocks),
        )
        intern_bounds = calculate_experience(norm, as_of=date(2026, 1, 1), scope={"internship"}, subject="Java")
        self.assertEqual(intern_bounds.guaranteed_activity_months, 2)
        self.assertEqual(intern_bounds.possible_activity_months, 4)
        self.assertEqual(intern_bounds.included_activity_ids, ["exp_s0"])
        self.assertIsNotNone(intern_bounds.subject_evidence_limitation)

        emp_bounds = calculate_experience(norm, as_of=date(2026, 1, 1), scope={"employment"}, subject="Java")
        self.assertFalse(emp_bounds.has_qualifying_evidence)
        self.assertEqual(emp_bounds.completeness, "no_qualifying_evidence")
        self.assertEqual(emp_bounds.guaranteed_activity_months, 0)
        self.assertEqual(emp_bounds.possible_activity_months, 0)

    def test_edge_cases_overlaps_reversals_future_missing_end_subject_and_order_independence(self):
        # 1. Reversed date range & invalid leap day -> unresolved / incomplete (possible=None).
        bad_norm = _build_norm_from_experiences(
            [
                {"start_raw": "2025-09", "end_raw": "2025-06"},
                {"start_raw": "2023-02-29", "end_raw": "2024-01-01"},
            ]
        )
        bad_bounds = calculate_experience(bad_norm, as_of=date(2026, 1, 1), scope={"employment"})
        self.assertEqual(bad_bounds.completeness, "incomplete")
        self.assertIsNone(bad_bounds.possible_activity_months)
        self.assertEqual(len(bad_bounds.unresolved_activity_ids), 2)

        # 2. Future job contributes 0 elapsed months without failing completeness.
        future_norm = _build_norm_from_experiences([{"start_raw": "2027-01", "end_raw": "2027-06"}])
        future_bounds = calculate_experience(future_norm, as_of=date(2026, 1, 1), scope={"employment"})
        self.assertEqual(future_bounds.completeness, "complete")
        self.assertEqual(future_bounds.guaranteed_activity_months, 0)
        self.assertEqual(future_bounds.possible_activity_months, 0)
        self.assertTrue(future_bounds.has_qualifying_evidence)

        # 3. Incomplete record alongside valid evidence keeps guaranteed + known subtotal, leaves upper bound None.
        mixed_norm = _build_norm_from_experiences(
            [
                {"start_raw": "2024-01", "end_raw": "2024-12"},
                {"start_raw": "2025-01", "end_raw": None},
            ]
        )
        mixed_bounds = calculate_experience(mixed_norm, as_of=date(2026, 1, 1), scope={"employment"})
        self.assertEqual(mixed_bounds.completeness, "incomplete")
        self.assertEqual(mixed_bounds.guaranteed_activity_months, 10)
        self.assertEqual(mixed_bounds.known_possible_activity_months, 12)
        self.assertIsNone(mixed_bounds.possible_activity_months)
        self.assertEqual(mixed_bounds.included_activity_ids, ["exp_s0"])
        self.assertEqual(mixed_bounds.unresolved_activity_ids, ["exp_s1"])

        # 4. Duplicate & nested overlaps do not double-count.
        dup_nested_norm = _build_norm_from_experiences(
            [
                {"start_raw": "2024-01", "end_raw": "2024-12"},
                {"start_raw": "2024-01", "end_raw": "2024-12"},
                {"start_raw": "2024-03", "end_raw": "2024-08"},
            ]
        )
        dn_bounds = calculate_experience(dup_nested_norm, as_of=date(2026, 1, 1), scope={"employment"})
        self.assertEqual(dn_bounds.guaranteed_activity_months, 10)
        self.assertEqual(dn_bounds.possible_activity_months, 12)

        # 5. Subject isolation: 3y unrelated Python job + Java project + declared Docker
        #    cannot establish professional Java or professional Docker!
        subj_norm = _build_norm_from_experiences(
            [{"start_raw": "2021-01", "end_raw": "2024-01", "technologies": ["Python"]}],
            projects=[{"start_raw": "2022-01", "end_raw": "2023-01", "technologies": ["Java"]}],
            declared_skills=["Docker"],
        )
        java_emp = calculate_experience(subj_norm, as_of=date(2026, 1, 1), scope={"employment"}, subject="Java")
        self.assertFalse(java_emp.has_qualifying_evidence)
        self.assertEqual(java_emp.guaranteed_activity_months, 0)

        docker_emp = calculate_experience(subj_norm, as_of=date(2026, 1, 1), scope={"employment"}, subject="Docker")
        self.assertFalse(docker_emp.has_qualifying_evidence)

        java_mixed = calculate_experience(
            subj_norm, as_of=date(2026, 1, 1), scope={"employment", "project"}, subject="Java"
        )
        self.assertEqual(java_mixed.guaranteed_activity_months, 11)
        self.assertEqual(java_mixed.possible_activity_months, 13)

        # 6. Ordering independence
        a = _build_norm_from_experiences(
            [
                {"start_raw": "2024-01", "end_raw": "2024-06"},
                {"start_raw": "2024-04", "end_raw": "2024-09"},
            ]
        )
        b = _build_norm_from_experiences(
            [
                {"start_raw": "2024-04", "end_raw": "2024-09"},
                {"start_raw": "2024-01", "end_raw": "2024-06"},
            ]
        )
        ba = calculate_experience(a, as_of=date(2026, 1, 1), scope={"employment"})
        bb = calculate_experience(b, as_of=date(2026, 1, 1), scope={"employment"})
        self.assertEqual(ba.guaranteed_activity_months, bb.guaranteed_activity_months)
        self.assertEqual(ba.possible_activity_months, bb.possible_activity_months)

        # 7. Recalculate ongoing duration at two different as_of dates without re-extraction.
        ongoing_norm = _build_norm_from_experiences([{"start_raw": "2024-01", "end_raw": "Présent"}])
        b_apr = calculate_experience(ongoing_norm, as_of=date(2024, 4, 15), scope={"employment"})
        b_jul = calculate_experience(ongoing_norm, as_of=date(2024, 7, 31), scope={"employment"})
        self.assertEqual((b_apr.guaranteed_activity_months, b_apr.possible_activity_months), (2, 4))
        self.assertEqual((b_jul.guaranteed_activity_months, b_jul.possible_activity_months), (6, 7))

        # 8. Invalid scope or datetime as_of rejected explicitly.
        with self.assertRaises(ValueError):
            calculate_experience(ongoing_norm, as_of=date(2024, 7, 31), scope=set())
        with self.assertRaises(ValueError):
            calculate_experience(ongoing_norm, as_of=datetime(2024, 7, 31, 12, 0), scope={"employment"})  # type: ignore[arg-type]


class _FakeHttpClient:
    def __init__(self, chat_text: str):
        self.chat_text = chat_text
        self.chat_calls = 0
        self.embed_requests: list[dict[str, Any]] = []

    def __enter__(self) -> _FakeHttpClient:
        return self

    def __exit__(self, *args: Any) -> bool:
        return False

    def post(self, url: str, *, headers: dict[str, str], json: dict[str, Any]) -> httpx.Response:
        if url == OPENROUTER_URL:
            self.chat_calls += 1
            return httpx.Response(
                200,
                json={"choices": [{"message": {"content": self.chat_text}, "finish_reason": "stop"}]},
            )
        if url == OPENROUTER_EMBED_URL:
            self.embed_requests.append(copy.deepcopy(json))
            data = [
                {"index": idx, "embedding": [1.0] + [0.0] * (OPENROUTER_EMBED_DIMENSION - 1)}
                for idx in range(len(json["input"]))
            ]
            return httpx.Response(200, json={"model": OPENROUTER_EMBED_MODEL, "data": data})
        raise AssertionError(f"Unexpected URL: {url}")


class Step03RouteAndConsumerIntegrationTests(unittest.TestCase):
    def setUp(self) -> None:
        self.client = TestClient(app)
        self.blocks, self.draft_dict = _load_fixture()

    def test_analyze_pdf_v2_emits_normalized_without_extra_ai_calls_or_leaks(self):
        fake_http = _FakeHttpClient(json.dumps(self.draft_dict, ensure_ascii=False))
        with patch.dict(
            os.environ,
            {"OPENROUTER_API_KEY": "sk-or-v1-FAKEKEY", "CV_EXTRACTION_VERSION": "v2"},
            clear=True,
        ), patch("app.api.cv_routes.read_pdf", return_value=copy.deepcopy(self.blocks)), patch(
            "httpx.Client", return_value=fake_http
        ):
            response = self.client.post("/analyze-pdf", files=PDF_FILES)

        self.assertEqual(response.status_code, 200)
        # Exactly 1 extraction call + 1 embedding call (zero extra AI calls for normalization).
        self.assertEqual(fake_http.chat_calls, 1)
        self.assertEqual(len(fake_http.embed_requests), 1)

        body = response.json()
        self.assertEqual(
            set(body.keys()),
            {"profile", "blocks", "passages", "embedding_model", "embedding_dimensions"},
        )
        profile = body["profile"]
        self.assertEqual(profile["location"], "Marrakech")
        self.assertEqual(profile["sections"][-1]["block_ids"], [12])

        ext_v2 = profile["extraction_v2"]
        self.assertEqual(ext_v2["schema_version"], "cv_v2.1")
        self.assertEqual(ext_v2["model"], DEFAULT_CV_V2_MODEL)
        self.assertEqual(ext_v2["draft"], self.draft_dict)
        self.assertIn("normalized", ext_v2)

        norm = ext_v2["normalized"]
        self.assertEqual(norm["version"], "1")
        self.assertEqual(norm["rules_version"], "1")
        self.assertEqual(norm["residence"]["city_key"], "marrakech")
        self.assertEqual(norm["experiences"][0]["work_city_key"], "casablanca")

        # No normalized metadata leaks into embedding inputs or search evidence catalog.
        for text in fake_http.embed_requests[0]["input"]:
            self.assertNotIn("normalized", text)
            self.assertNotIn("rules_version", text)
            self.assertNotIn("lecture", text)

        catalog = build_candidate_evidence_catalog(
            candidate_id=1,
            profile=profile,
            blocks=body["blocks"],
        )
        self.assertGreater(len(catalog.segments), 0)
        for seg in catalog.segments.values():
            self.assertNotIn("rules_version", seg.llm_safe_text)

    def test_bad_dates_and_non_developer_profile_succeed_with_structured_issues(self):
        blocks = [
            {"id": 1, "text": "Chef de rayon — Magasin Exemple — 03/04/2025 à 2024-01", "pages": [1], "docling_ref": "#/texts/0"},
            {"id": 2, "text": "Compétences : Gestion de stock, OutilMaisonXYZ", "pages": [1], "docling_ref": "#/texts/1"},
        ]
        draft_dict = {
            "name": None,
            "email": None,
            "phone": None,
            "residence_city": None,
            "residence_country": None,
            "declared_titles": [],
            "identity_block_ids": [],
            "sections": [
                {
                    "kind": "experience",
                    "block_ids": [1],
                    "experience": {
                        "company": {"text": "Magasin Exemple", "block_id": 1},
                        "position": {"text": "Chef de rayon", "block_id": 1},
                        "employment_type_raw": None,
                        "work_city": None,
                        "start_raw": {"text": "03/04/2025", "block_id": 1},
                        "end_raw": {"text": "2024-01", "block_id": 1},
                        "technologies": [],
                        "responsibilities": [],
                    },
                    "project": None,
                    "declared_skills": [],
                    "languages": [],
                    "education": [],
                    "certifications": [],
                },
                {
                    "kind": "skills",
                    "block_ids": [2],
                    "experience": None,
                    "project": None,
                    "declared_skills": [
                        {"text": "Gestion de stock", "block_id": 2},
                        {"text": "OutilMaisonXYZ", "block_id": 2},
                    ],
                    "languages": [],
                    "education": [],
                    "certifications": [],
                },
            ],
        }
        fake_http = _FakeHttpClient(json.dumps(draft_dict, ensure_ascii=False))
        with patch.dict(
            os.environ,
            {"OPENROUTER_API_KEY": "sk-or-v1-FAKEKEY", "CV_EXTRACTION_VERSION": "v2"},
            clear=True,
        ), patch("app.api.cv_routes.read_pdf", return_value=blocks), patch(
            "httpx.Client", return_value=fake_http
        ):
            response = self.client.post("/analyze-pdf", files=PDF_FILES)

        self.assertEqual(response.status_code, 200)
        self.assertEqual(fake_http.chat_calls, 1)
        norm = response.json()["profile"]["extraction_v2"]["normalized"]
        self.assertEqual(norm["experiences"][0]["relationship"], "unknown")
        self.assertIn("ambiguous_numeric_date", [i["code"] for i in norm["issues"]])
        skill_keys = {s["canonical_key"] for s in norm["skills"]}
        self.assertIn("raw:outilmaisonxyz", skill_keys)

    def test_old_stored_v2_profile_without_normalized_remains_usable_for_passages(self):
        extraction = V2ExtractionResult(
            draft=ProfileDraftV2.model_validate(self.draft_dict),
            unassigned_block_ids=[12],
            model=DEFAULT_CV_V2_MODEL,
            schema_version="cv_v2.1",
            prompt_version="2026-12-25.v1",
            attempts=1,
            usage={},
            elapsed_ms=10,
        )
        old_v2_profile = adapt_v2_to_legacy_profile(extraction, self.blocks, include_extraction_v2=True)
        # Simulate a stored Step 02 profile prior to Step 03 (no 'normalized' key).
        del old_v2_profile["extraction_v2"]["normalized"]
        self.assertEqual(len(build_passages(old_v2_profile, self.blocks)), 3)

    def test_unexpected_normalization_bug_does_not_retry_openrouter(self):
        fake_http = _FakeHttpClient(json.dumps(self.draft_dict, ensure_ascii=False))
        client = TestClient(app, raise_server_exceptions=False)
        with patch.dict(
            os.environ,
            {"OPENROUTER_API_KEY": "sk-or-v1-FAKEKEY", "CV_EXTRACTION_VERSION": "v2"},
            clear=True,
        ), patch("app.api.cv_routes.read_pdf", return_value=copy.deepcopy(self.blocks)), patch(
            "httpx.Client", return_value=fake_http
        ), patch(
            "app.cv.adapter.normalize_profile_v2", side_effect=RuntimeError("unexpected_bug")
        ):
            response = client.post("/analyze-pdf", files=PDF_FILES)

        self.assertEqual(response.status_code, 500)
        self.assertEqual(fake_http.chat_calls, 1)
        self.assertEqual(len(fake_http.embed_requests), 0)


if __name__ == "__main__":
    unittest.main()
