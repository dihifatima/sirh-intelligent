"""Contract tests for the Spring-facing V2 API; no provider requests are made."""

import unittest
from pathlib import Path
from tempfile import TemporaryDirectory
from unittest.mock import patch

from fastapi.testclient import TestClient

from app.api import app
from app.core.errors import PipelineError, ProviderTransportError
from app.core.pdf_reader import PdfInputError, validate_extracted_text
from app.cv.passages import NoIndexablePassagesError
from app.cv.validator import ExtractionValidationError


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
        self.assertEqual(response.json()["detail"]["code"], "PDF_CONVERSION_FAILED")
        self.assertNotIn("sensitive CV detail", response.text)

    def test_analyze_pdf_identifies_the_failing_stage_without_echoing_provider_data(self):
        for stage, failure, status, code in (
            ("extract_profile_v2", ExtractionValidationError("private citation"), 502, "CV_EXTRACTION_FAILED"),
            ("extract_profile_v2", ProviderTransportError("private provider detail"), 502, "CV_PROVIDER_UNAVAILABLE"),
            ("build_passages", NoIndexablePassagesError("private section"), 422, "CV_NO_INDEXABLE_CONTENT"),
            ("embed_texts", PipelineError("private provider detail"), 502, "CV_EMBEDDING_FAILED"),
        ):
            with self.subTest(stage=stage), patch("app.api.cv_routes.read_pdf"), \
                    patch("app.api.cv_routes.extract_profile_v2"), \
                    patch("app.api.cv_routes.build_passages"), \
                    patch(f"app.api.cv_routes.{stage}", side_effect=failure):
                response = self.client.post(
                    "/analyze-pdf", files={"file": ("cv.pdf", b"%PDF-1.4\n", "application/pdf")}
                )
            self.assertEqual(response.status_code, status)
            self.assertEqual(response.json()["detail"]["code"], code)
            self.assertNotIn("private", response.text)

    def test_corrupt_pdf_and_page_limit_fail_before_docling_or_provider(self):
        from pypdfium2 import PdfDocument

        corrupt = self.client.post(
            "/analyze-pdf", files={"file": ("cv.pdf", b"%PDF-1.4\ncorrupt", "application/pdf")}
        )
        self.assertEqual(corrupt.status_code, 422)
        self.assertEqual(corrupt.json()["detail"]["code"], "PDF_INVALID")
        with TemporaryDirectory() as folder:
            path = Path(folder) / "pages.pdf"
            document = PdfDocument.new()
            try:
                for _ in range(11):
                    document.new_page(200, 200).close()
                document.save(path)
            finally:
                document.close()
            oversized = self.client.post(
                "/analyze-pdf", files={"file": ("cv.pdf", path.read_bytes(), "application/pdf")}
            )
        self.assertEqual(oversized.status_code, 413)
        self.assertEqual(oversized.json()["detail"]["code"], "PDF_TOO_MANY_PAGES")

    def test_extracted_text_limit_and_empty_pdf_are_distinct(self):
        for size in (23_999, 24_000):
            validate_extracted_text([{"text": "a" * size}])
        with self.assertRaises(PdfInputError) as too_much:
            validate_extracted_text([{"text": "a" * 12_000}, {"text": "b" * 12_001}])
        self.assertEqual((too_much.exception.status, too_much.exception.code), (413, "PDF_TOO_MUCH_TEXT"))
        with self.assertRaises(PdfInputError) as absent:
            validate_extracted_text([])
        self.assertEqual((absent.exception.status, absent.exception.code), (422, "PDF_NO_TEXT"))


if __name__ == "__main__":
    unittest.main()
