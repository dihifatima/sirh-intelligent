"""Contract tests for the Spring-facing API; no provider requests are made."""

import unittest
from unittest.mock import patch

from fastapi.testclient import TestClient

from app.api import app
from app.cv_mvp.pipeline import PipelineError
from app.cv_mvp.verification import QueryDraft, Requirement


def requirement():
    return Requirement(
        id="req_1", source_text="Java developer", criterion="Java developer",
        kind="experience", importance="mandatory", evidence_scope="practical_activity",
        minimum_months=None, applies_to=None, subject="Java", experience_scope="unspecified",
    )


class ApiContractTests(unittest.TestCase):
    def setUp(self):
        self.client = TestClient(app)

    def test_health_never_calls_openrouter(self):
        with patch("app.api.embed_query", side_effect=AssertionError("unexpected AI request")):
            response = self.client.get("/health")
        self.assertEqual(response.status_code, 200)
        self.assertEqual(response.json(), {"status": "UP"})

    def test_pdf_analysis_returns_grounded_profile_and_same_dimension_vectors(self):
        blocks = [{"id": 1, "text": "Java developer", "pages": [1], "docling_ref": "#/texts/0"}]
        profile = {"name": "Nora", "email": None, "phone": None,
                   "identity_block_ids": [], "sections": [
                       {"kind": "experience", "block_ids": [1], "text": "Java developer", "pages": [1]}],
                   "warnings": []}
        passage = {"section": "experience", "text": "Java developer",
                   "page_refs": [{"block_id": 1, "pages": [1], "docling_ref": "#/texts/0"}]}
        with patch("app.api.read_pdf", return_value=blocks), \
             patch("app.api.extract_profile", return_value=profile), \
             patch("app.api.build_passages", return_value=[passage]), \
             patch("app.api.embed_texts", return_value=[[1.0] + [0.0] * 4095]):
            response = self.client.post("/analyze-pdf", files={"file": ("cv.pdf", b"%PDF-1.4\n", "application/pdf")})
        self.assertEqual(response.status_code, 200)
        body = response.json()
        self.assertEqual(body["embedding_model"], "qwen/qwen3-embedding-8b")
        self.assertEqual(body["embedding_dimensions"], 4096)
        self.assertEqual(len(body["passages"][0]["embedding"]), 4096)
        self.assertEqual(body["passages"][0]["page_refs"][0]["pages"], [1])

    def test_prepare_search_returns_requirements_and_matching_query_vector(self):
        draft = QueryDraft(needs_clarification=False, clarification=None, requirements=[requirement()])
        with patch("app.api.extract_requirements", return_value=draft), \
             patch("app.api.embed_query", return_value=[1.0] + [0.0] * 4095) as embed:
            response = self.client.post("/prepare-search", json={"query": "Java developer"})
        self.assertEqual(response.status_code, 200)
        self.assertEqual(len(response.json()["query_embedding"]), 4096)
        self.assertEqual(response.json()["requirements"][0]["id"], "req_1")
        embed.assert_called_once_with("Java developer")

    def test_clarification_does_not_embed(self):
        draft = QueryDraft(needs_clarification=True, clarification="Which experience?", requirements=[requirement()])
        with patch("app.api.extract_requirements", return_value=draft), \
             patch("app.api.embed_query", side_effect=AssertionError("unexpected embedding")):
            response = self.client.post("/prepare-search", json={"query": "Java developer"})
        self.assertEqual(response.status_code, 200)
        self.assertTrue(response.json()["needs_clarification"])
        self.assertNotIn("query_embedding", response.json())

    def test_prepare_search_logs_failing_stage_without_query_or_provider_body(self):
        draft = QueryDraft(needs_clarification=False, clarification=None, requirements=[requirement()])
        with self.assertLogs("app.api", level="WARNING") as logs, \
             patch("app.api.extract_requirements", return_value=draft), \
             patch("app.api.embed_query", side_effect=PipelineError("OpenRouter embeddings HTTP 429. Rate limit reached; retry later.")):
            response = self.client.post("/prepare-search", json={"query": "Java developer"})
        self.assertEqual(response.status_code, 502)
        self.assertNotIn("Java developer", str(logs.output))
        self.assertIn("query embedding: OpenRouter embeddings HTTP 429", logs.output[0])
        self.assertNotIn("429", response.text)

        with self.assertLogs("app.api", level="WARNING") as logs, \
             patch("app.api.extract_requirements", side_effect=PipelineError("recruitment_requirements response failed schema validation; no candidates were accepted.")):
            response = self.client.post("/prepare-search", json={"query": "Java developer"})
        self.assertEqual(response.status_code, 502)
        self.assertIn("requirement extraction: recruitment_requirements response failed schema validation", logs.output[0])

    def test_verification_returns_per_requirement_verdict(self):
        assessment = {"requirement_id": "req_1", "status": "not_established",
                      "reason": "Only a skill list", "supporting_passages": [], "computed_duration_months": None}
        with patch("app.api.verify_candidate", return_value=[assessment]):
            response = self.client.post("/verify-candidate", json={
                "requirements": [requirement().model_dump()],
                "profile": {"sections": [{"kind": "skills", "text": "Java", "pages": [1], "block_ids": [1]}]},
                "identity_blocks": [],
            })
        self.assertEqual(response.status_code, 200)
        self.assertEqual(response.json()["final_status"], "not_matched")

    def test_verification_failure_logs_only_the_safe_category(self):
        sensitive = "candidate@example.test"
        with self.assertLogs("app.api", level="WARNING") as logs, patch(
            "app.api.verify_candidate", side_effect=PipelineError(sensitive, code="verification_quote_invalid")
        ):
            response = self.client.post("/verify-candidate", json={
                "requirements": [requirement().model_dump()], "profile": {"email": sensitive},
            })
        self.assertEqual(response.status_code, 502)
        self.assertIn("verification_quote_invalid", logs.output[0])
        self.assertNotIn(sensitive, str(logs.output))
        self.assertNotIn(sensitive, response.text)

    def test_invalid_pdf_rejected_before_analysis(self):
        with patch("app.api.read_pdf", side_effect=AssertionError("unexpected Docling call")):
            response = self.client.post("/analyze-pdf", files={"file": ("cv.pdf", b"invalid", "application/pdf")})
        self.assertEqual(response.status_code, 422)


if __name__ == "__main__":
    unittest.main()
