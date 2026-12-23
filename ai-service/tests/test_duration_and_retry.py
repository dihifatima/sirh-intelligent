"""Tests for flexible date range parsing and OpenRouter 429 embedding retries."""

import os
import unittest
from datetime import date
from unittest.mock import MagicMock, patch

from fastapi.testclient import TestClient

from app.api import app
from app.cv_mvp.pipeline import OPENROUTER_EMBED_DIMENSION, OPENROUTER_EMBED_MODEL, PipelineError, openrouter_embeddings
from app.cv_mvp.verification import (
    CandidateDraft,
    EvidenceClaim,
    Requirement,
    RequirementVerdict,
    _month_ranges,
    verify_candidate,
)


def duration_requirement(minimum_months: int = 36) -> Requirement:
    return Requirement(
        id="r1",
        source_text="3 ans d'expérience en Java",
        criterion="At least 3 years of professional Java experience",
        kind="experience",
        importance="mandatory",
        evidence_scope="practical_activity",
        minimum_months=minimum_months,
        applies_to=None,
        subject="Java",
        experience_scope="professional_only",
    )


def draft_citing(quote: str) -> CandidateDraft:
    return CandidateDraft(assessments=[RequirementVerdict(
        requirement_id="r1",
        status="satisfied",
        reason="Candidate worked with Java during this period.",
        evidence=[EvidenceClaim(evidence_id="s0", quote=quote)],
    )])


class DateRangeParsingTests(unittest.TestCase):
    AS_OF = date(2026, 12, 20)

    def test_parses_iso_and_present(self):
        ranges = _month_ranges("Developpeuse Java Senior — Acme (2021-01 – Present)", as_of=self.AS_OF)
        self.assertEqual(ranges, [(2021 * 12 + 1, 2026 * 12 + 12)])

    def test_parses_english_month_names_and_present(self):
        ranges = _month_ranges("Java Developer — Acme (Jan 2021 – Present)", as_of=self.AS_OF)
        self.assertEqual(ranges, [(2021 * 12 + 1, 2026 * 12 + 12)])

    def test_parses_french_month_names_and_accented_present_markers(self):
        self.assertEqual(
            _month_ranges("Développeur Java (Fév. 2021 – Présent)", as_of=self.AS_OF),
            [(2021 * 12 + 2, 2026 * 12 + 12)],
        )
        self.assertEqual(
            _month_ranges("Ingénieur Java : Mars 2020 à Aujourd'hui", as_of=self.AS_OF),
            [(2020 * 12 + 3, 2026 * 12 + 12)],
        )
        self.assertEqual(
            _month_ranges("03/2020 - Déc. 2023", as_of=self.AS_OF),
            [(2020 * 12 + 3, 2023 * 12 + 12)],
        )
        self.assertEqual(
            _month_ranges("Août 2021 jusqu'à en cours", as_of=self.AS_OF),
            [(2021 * 12 + 8, 2026 * 12 + 12)],
        )

    def test_ignores_non_range_present_word_and_inverted_ranges(self):
        self.assertEqual(_month_ranges("Presented a Java project in Jan 2021", as_of=self.AS_OF), [])
        self.assertEqual(_month_ranges("2024-06 - 2021-01", as_of=self.AS_OF), [])

    def test_apify_experience_with_present_satisfies_duration_requirement(self):
        text = "Developpeuse Java Senior — Acme (2021-01 – Present)\nConception API Spring Boot"
        profile = {"sections": [{"kind": "experience", "text": text, "block_ids": [1], "pages": [1]}]}
        with patch("app.cv_mvp.verification._completion", return_value=draft_citing("Developpeuse Java Senior")):
            assessments = verify_candidate([duration_requirement(36)], profile, as_of=self.AS_OF)
        self.assertEqual(assessments[0]["status"], "satisfied")
        self.assertGreaterEqual(assessments[0]["computed_duration_months"], 60)

    def test_pdf_cv_with_french_month_names_satisfies_duration_requirement(self):
        text = "Ingénieur Java / Spring Boot (Février 2022 – Présent)"
        profile = {"sections": [{"kind": "experience", "text": text, "block_ids": [1], "pages": [1]}]}
        with patch("app.cv_mvp.verification._completion", return_value=draft_citing("Ingénieur Java")):
            assessments = verify_candidate([duration_requirement(36)], profile, as_of=self.AS_OF)
        self.assertEqual(assessments[0]["status"], "satisfied")
        self.assertGreaterEqual(assessments[0]["computed_duration_months"], 48)


class EmbeddingRetryTests(unittest.TestCase):
    def _mock_response(self, status_code: int, payload: dict | None = None, headers: dict | None = None):
        response = MagicMock()
        response.status_code = status_code
        response.is_success = 200 <= status_code < 300
        response.headers = headers or {}
        if payload is not None:
            response.json.return_value = payload
        return response

    def test_openrouter_embeddings_retries_on_429_and_succeeds(self):
        vector = [1.0] + [0.0] * (OPENROUTER_EMBED_DIMENSION - 1)
        ok_body = {"model": OPENROUTER_EMBED_MODEL, "data": [{"index": 0, "embedding": vector}]}
        responses = [
            self._mock_response(429, headers={"Retry-After": "2"}),
            self._mock_response(429),
            self._mock_response(200, payload=ok_body),
        ]
        mock_client = MagicMock()
        mock_client.__enter__.return_value = mock_client
        mock_client.post.side_effect = responses

        with patch.dict(os.environ, {"OPENROUTER_API_KEY": "test-key"}), \
             patch("app.cv_mvp.pipeline.httpx.Client", return_value=mock_client), \
             patch("app.cv_mvp.pipeline.time.sleep") as mock_sleep:
            result = openrouter_embeddings(["Java Spring Boot"])

        self.assertEqual(len(result), 1)
        self.assertEqual(len(result[0]), OPENROUTER_EMBED_DIMENSION)
        self.assertEqual(mock_client.post.call_count, 3)
        self.assertEqual([call.args[0] for call in mock_sleep.call_args_list], [2.0, 2.0])

    def test_openrouter_embeddings_raises_after_max_429_attempts(self):
        responses = [self._mock_response(429) for _ in range(4)]
        mock_client = MagicMock()
        mock_client.__enter__.return_value = mock_client
        mock_client.post.side_effect = responses

        with patch.dict(os.environ, {"OPENROUTER_API_KEY": "test-key"}), \
             patch("app.cv_mvp.pipeline.httpx.Client", return_value=mock_client), \
             patch("app.cv_mvp.pipeline.time.sleep"):
            with self.assertRaises(PipelineError) as ctx:
                openrouter_embeddings(["Java"])
        self.assertIn("HTTP 429", str(ctx.exception))

    def test_embed_passages_endpoint_returns_429_on_openrouter_rate_limit(self):
        client = TestClient(app)
        with patch("app.api.embed_texts", side_effect=PipelineError("OpenRouter embeddings HTTP 429. Rate limit")):
            response = client.post("/embed-passages", json={"texts": ["Java"]})
        self.assertEqual(response.status_code, 429)


if __name__ == "__main__":
    unittest.main()
