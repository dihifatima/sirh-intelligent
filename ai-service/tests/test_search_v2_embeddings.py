"""Unit and API tests for STEP 07 internal POST /embed-search-v2 (H14, H23, H24, H25, H34, H36)."""

from __future__ import annotations

import logging
import os
import unittest
from unittest.mock import patch

from fastapi.testclient import TestClient

from app.api import app
from app.core.config import (
    OPENROUTER_EMBED_DIMENSION,
    OPENROUTER_EMBED_MODEL,
    QUERY_INSTRUCTION,
)
from app.core.errors import PipelineError


def _unit_vec(coord: int = 0) -> list[float]:
    vec = [0.0] * OPENROUTER_EMBED_DIMENSION
    vec[coord] = 1.0
    return vec


class _FakeEmbedResponse:
    def __init__(self, status_code: int, body: dict):
        self.status_code = status_code
        self._body = body

    @property
    def is_success(self) -> bool:
        return 200 <= self.status_code < 300

    def json(self) -> dict:
        return self._body


class EmbedSearchV2Tests(unittest.TestCase):
    def setUp(self) -> None:
        self.client = TestClient(app)

    def test_h14_h34_deduplicates_identical_hints_and_prepends_query_instruction_once(self) -> None:
        captured_inputs: list[list[str]] = []

        class _FakeClient:
            def __init__(self, *args, **kwargs):
                pass

            def __enter__(self):
                return self

            def __exit__(self, *args):
                return False

            def post(self, url, headers=None, json=None):
                inputs = json["input"]
                captured_inputs.append(inputs)
                # Return intentionally out-of-order indices to prove H23 order restoration!
                data = [
                    {"index": 1, "embedding": _unit_vec(1)},
                    {"index": 0, "embedding": _unit_vec(0)},
                ]
                return _FakeEmbedResponse(200, {"model": "Qwen/Qwen3-Embedding-8B", "data": data})

        with (
            patch.dict(os.environ, {"OPENROUTER_API_KEY": "sk-or-test-key"}, clear=False),
            patch("httpx.Client", _FakeClient),
            patch("app.api.search_routes.prepare_search_plan_v2") as mock_planner,
        ):
            resp = self.client.post(
                "/embed-search-v2",
                json={
                    "hints": [
                        {"id": "h1", "text": "architecture distribuée"},
                        {"id": "h2", "text": "  architecture   distribuée "},
                        {"id": "h3", "text": "Java Spring Boot"},
                    ]
                },
            )

        self.assertEqual(resp.status_code, 200)
        mock_planner.assert_not_called()
        self.assertEqual(len(captured_inputs), 1)
        self.assertEqual(len(captured_inputs[0]), 2)
        self.assertEqual(
            captured_inputs[0][0],
            f"Instruct: {QUERY_INSTRUCTION}\nQuery: architecture distribuée",
        )
        self.assertEqual(
            captured_inputs[0][1],
            f"Instruct: {QUERY_INSTRUCTION}\nQuery: Java Spring Boot",
        )
        body = resp.json()
        self.assertEqual(body["embedding_model"], OPENROUTER_EMBED_MODEL)
        self.assertEqual(body["embedding_dimensions"], OPENROUTER_EMBED_DIMENSION)
        self.assertEqual(body["unique_embedded_count"], 2)
        self.assertEqual(body["provider_batch_count"], 1)
        by_id = {item["id"]: item["embedding"] for item in body["embeddings"]}
        # Order restored: h1 and h2 share unique vector 0, h3 gets unique vector 1!
        self.assertEqual(by_id["h1"][0], 1.0)
        self.assertEqual(by_id["h2"][0], 1.0)
        self.assertEqual(by_id["h3"][1], 1.0)

    def test_h24_batch_boundaries_16_vs_17_and_rejects_oversize_33(self) -> None:
        batch_sizes: list[int] = []

        def _fake_openrouter(batch: list[str]) -> list[list[float]]:
            batch_sizes.append(len(batch))
            return [_unit_vec(i % 10) for i in range(len(batch))]

        with patch("app.core.embedding_client.openrouter_embeddings", side_effect=_fake_openrouter):
            r16 = self.client.post(
                "/embed-search-v2",
                json={"hints": [{"id": f"h{i}", "text": f"Skill {i}"} for i in range(1, 17)]},
            )
            self.assertEqual(r16.status_code, 200)
            self.assertEqual(r16.json()["provider_batch_count"], 1)
            self.assertEqual(batch_sizes, [16])

            batch_sizes.clear()
            r17 = self.client.post(
                "/embed-search-v2",
                json={"hints": [{"id": f"h{i}", "text": f"Skill {i}"} for i in range(1, 18)]},
            )
            self.assertEqual(r17.status_code, 200)
            self.assertEqual(r17.json()["provider_batch_count"], 2)
            self.assertEqual(batch_sizes, [16, 1])

            # 33 hints exceeds MAX_EMBED_HINTS=32 -> 422 without calling provider!
            batch_sizes.clear()
            r33 = self.client.post(
                "/embed-search-v2",
                json={"hints": [{"id": f"h{i}", "text": f"Skill {i}"} for i in range(1, 34)]},
            )
            self.assertEqual(r33.status_code, 422)
            self.assertEqual(batch_sizes, [])

    def test_h23_h25_h36_rejects_malformed_batches_provider_errors_and_protects_privacy(self) -> None:
        secret_marker = "SECRET_MARKER_XYZ_999"
        invalid_bodies = [
            # Duplicate index
            {"model": OPENROUTER_EMBED_MODEL, "data": [{"index": 0, "embedding": _unit_vec()}, {"index": 0, "embedding": _unit_vec()}]},
            # Missing item
            {"model": OPENROUTER_EMBED_MODEL, "data": [{"index": 0, "embedding": _unit_vec()}]},
            # 4095 dimensions
            {"model": OPENROUTER_EMBED_MODEL, "data": [{"index": 0, "embedding": [1.0] + [0.0] * 4094}, {"index": 1, "embedding": _unit_vec()}]},
            # Zero norm
            {"model": OPENROUTER_EMBED_MODEL, "data": [{"index": 0, "embedding": [0.0] * 4096}, {"index": 1, "embedding": _unit_vec()}]},
            # Mismatched model
            {"model": "openai/text-embedding-3-large", "data": [{"index": 0, "embedding": _unit_vec()}, {"index": 1, "embedding": _unit_vec()}]},
            # Nonfinite value
            {"model": OPENROUTER_EMBED_MODEL, "data": [{"index": 0, "embedding": [float("nan")] + [0.0] * 4095}, {"index": 1, "embedding": _unit_vec()}]},
        ]

        for payload in invalid_bodies:
            class _BadClient:
                def __init__(self, *args, **kwargs):
                    pass

                def __enter__(self):
                    return self

                def __exit__(self, *args):
                    return False

                def post(self, url, headers=None, json=None):
                    return _FakeEmbedResponse(200, payload)

            with (
                patch.dict(os.environ, {"OPENROUTER_API_KEY": "sk-or-test-key"}, clear=False),
                patch("httpx.Client", _BadClient),
                self.assertLogs("app.api", level=logging.WARNING) as logs,
            ):
                resp = self.client.post(
                    "/embed-search-v2",
                    json={"hints": [{"id": "h1", "text": secret_marker}, {"id": "h2", "text": "Java"}]},
                )
            self.assertEqual(resp.status_code, 502)
            self.assertNotIn(secret_marker, resp.text)
            for line in logs.output:
                self.assertNotIn(secret_marker, line)

        # H25: Provider 429/5xx -> controlled 502 without leaking marker
        with (
            patch("app.search.planning.embeddings.embed_texts", side_effect=PipelineError("OpenRouter embeddings HTTP 429.")),
            self.assertLogs("app.api", level=logging.WARNING) as logs,
        ):
            resp429 = self.client.post(
                "/embed-search-v2",
                json={"hints": [{"id": "h1", "text": secret_marker}]},
            )
        self.assertEqual(resp429.status_code, 502)
        self.assertNotIn(secret_marker, resp429.text)
        for line in logs.output:
            self.assertNotIn(secret_marker, line)

    def test_rejects_duplicate_ids_blank_text_and_extra_fields(self) -> None:
        self.assertEqual(self.client.post("/embed-search-v2", json={"hints": []}).status_code, 422)
        self.assertEqual(
            self.client.post("/embed-search-v2", json={"hints": [{"id": "h1", "text": "   "}]}).status_code,
            422,
        )
        self.assertEqual(
            self.client.post(
                "/embed-search-v2",
                json={"hints": [{"id": "h1", "text": "Java"}, {"id": "h1", "text": "Python"}]},
            ).status_code,
            422,
        )
        self.assertEqual(
            self.client.post(
                "/embed-search-v2",
                json={"hints": [{"id": "h1", "text": "Java"}], "extra": True},
            ).status_code,
            422,
        )


if __name__ == "__main__":
    unittest.main()
