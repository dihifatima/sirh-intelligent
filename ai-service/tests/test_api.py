"""Contract tests for the Spring-facing V2 API; no provider requests are made."""

import unittest
from unittest.mock import patch

from fastapi.testclient import TestClient

from app.api import app
from app.core.errors import PipelineError


class ApiContractTests(unittest.TestCase):
    def setUp(self):
        self.client = TestClient(app)

    def test_health_never_calls_openrouter(self):
        with patch("app.core.embedding_client.embed_texts", side_effect=AssertionError("unexpected AI request")):
            response = self.client.get("/health")
        self.assertEqual(response.status_code, 200)
        self.assertEqual(response.json(), {"status": "UP"})

    def test_pdf_analysis_returns_grounded_v2_profile_and_same_dimension_vectors(self):
        blocks = [{"id": 1, "text": "Java developer", "pages": [1], "docling_ref": "#/texts/0"}]
        profile = {
            "name": "Nora",
            "email": None,
            "phone": None,
            "identity_block_ids": [],
            "sections": [
                {"kind": "experience", "block_ids": [1], "text": "Java developer", "pages": [1]}
            ],
            "warnings": [],
            "extraction_v2": {
                "schema_version": "cv_v2.1",
                "model": "deepseek/deepseek-v4.1-flash-1214",
                "draft": {},
                "normalized": {},
            },
        }
        passage = {
            "section": "experience",
            "text": "Java developer",
            "page_refs": [{"block_id": 1, "pages": [1], "docling_ref": "#/texts/0"}],
        }

        class _FakeAnalysis:
            def __init__(self, p):
                self.profile = p

        with patch("app.api.cv_routes.read_pdf", return_value=blocks), \
             patch("app.api.cv_routes.extract_profile_v2", return_value=_FakeAnalysis(profile)), \
             patch("app.api.cv_routes.build_passages", return_value=[passage]), \
             patch("app.api.cv_routes.embed_texts", return_value=[[1.0] + [0.0] * 4095]):
            response = self.client.post(
                "/analyze-pdf",
                files={"file": ("cv.pdf", b"%PDF-1.4\n", "application/pdf")},
            )
        self.assertEqual(response.status_code, 200)
        body = response.json()
        self.assertEqual(body["embedding_model"], "qwen/qwen3-embedding-8b")
        self.assertEqual(body["embedding_dimensions"], 4096)
        self.assertIn("extraction_v2", body["profile"])
        self.assertEqual(len(body["passages"][0]["embedding"]), 4096)
        self.assertEqual(body["passages"][0]["page_refs"][0]["pages"], [1])

    def test_invalid_pdf_rejected_before_analysis(self):
        with patch("app.api.cv_routes.read_pdf", side_effect=AssertionError("unexpected Docling call")):
            response = self.client.post(
                "/analyze-pdf",
                files={"file": ("cv.pdf", b"invalid", "application/pdf")},
            )
        self.assertEqual(response.status_code, 422)

    def test_analyze_pdf_returns_502_on_pipeline_error_without_echoing_details(self):
        with patch("app.api.cv_routes.read_pdf", side_effect=PipelineError("sensitive CV detail")):
            response = self.client.post(
                "/analyze-pdf",
                files={"file": ("cv.pdf", b"%PDF-1.4\n", "application/pdf")},
            )
        self.assertEqual(response.status_code, 502)
        self.assertNotIn("sensitive CV detail", response.text)


if __name__ == "__main__":
    unittest.main()
