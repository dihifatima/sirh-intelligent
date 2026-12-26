"""Tests for deterministic LinkedIn V2 ingestion and embedding retries."""

from __future__ import annotations

import unittest
from unittest.mock import patch

import httpx
from fastapi.testclient import TestClient

from app.api import app
from app.core.config import OPENROUTER_EMBED_DIMENSION, OPENROUTER_EMBED_MODEL
from app.core.embedding_client import openrouter_embeddings
from app.core.errors import PipelineError
from app.cv.linkedin_mapper import (
    LINKEDIN_V2_MODEL,
    LinkedInMappingError,
    build_linkedin_draft_and_blocks,
    ingest_linkedin_profile_v2,
)


def _sample_apify_profile() -> dict:
    return {
        "id": "ACoAAExample123",
        "publicIdentifier": "sara-bennani",
        "linkedinUrl": "https://www.linkedin.com/in/sara-bennani",
        "firstName": "Sara",
        "lastName": "Bennani",
        "headline": "Développeuse Backend Java / Spring Boot",
        "location": {
            "linkedinText": "Casablanca, Morocco",
            "parsed": {"city": "Casablanca", "country": "Morocco"},
        },
        "emails": [{"email": "sara.bennani@example.com", "status": "valid"}],
        "phones": ["+212 6 12 34 56 78"],
        "about": "Ingénieure backend passionnée par les architectures distribuées.",
        "experience": [
            {
                "position": "Ingénieure Backend Java",
                "companyName": "Atlas Fintech",
                "employmentType": "Full-time",
                "location": "Casablanca, Morocco",
                "startDate": {"year": 2023, "month": "Mar"},
                "endDate": {"text": "Present"},
                "description": "- Conception d'APIs REST Spring Boot\n- Optimisation PostgreSQL",
                "skills": ["Java", "Spring Boot", "PostgreSQL"],
            },
            {
                "position": "Stagiaire Développeuse Full Stack",
                "companyName": "Maroc Digital",
                "employmentType": "Internship",
                "location": "Rabat, Morocco",
                "startDate": {"year": 2022, "month": 2},
                "endDate": {"year": 2022, "month": 7},
                "description": "Développement d'un portail React et Node.js",
                "skills": ["React", "Docker"],
            },
        ],
        "projects": [
            {
                "title": "Plateforme de matching CV",
                "startDate": "2024-01",
                "endDate": "2024-06",
                "description": "Recherche hybride SQL + pgvector",
                "skills": ["Python", "PostgreSQL"],
            }
        ],
        "education": [
            {
                "degree": "Diplôme d'Ingénieur",
                "fieldOfStudy": "Informatique",
                "schoolName": "EMSI",
                "startDate": {"year": 2018},
                "endDate": {"year": 2023},
            }
        ],
        "certifications": [
            {
                "title": "AWS Certified Developer",
                "issuedBy": "Amazon Web Services",
                "issuedAt": {"year": 2024, "month": 5},
            }
        ],
        "skills": [{"name": "Java"}, {"name": "Spring Boot"}, {"name": "Docker"}],
        "languages": [
            {"name": "Français", "proficiency": "NATIVE_OR_BILINGUAL"},
            {"name": "English", "proficiency": "B2"},
        ],
    }


def _fake_embedder(texts: list[str]) -> list[list[float]]:
    vec = [1.0] + [0.0] * (OPENROUTER_EMBED_DIMENSION - 1)
    return [list(vec) for _ in texts]


class TestLinkedInV2Ingest(unittest.TestCase):
    def test_full_apify_profile_produces_valid_v2_normalized_payload(self) -> None:
        raw = _sample_apify_profile()
        result = ingest_linkedin_profile_v2(raw, embedder=_fake_embedder)

        self.assertEqual(result["embedding_model"], OPENROUTER_EMBED_MODEL)
        self.assertEqual(result["embedding_dimensions"], OPENROUTER_EMBED_DIMENSION)
        self.assertGreaterEqual(len(result["passages"]), 3)
        for passage in result["passages"]:
            self.assertEqual(len(passage["embedding"]), OPENROUTER_EMBED_DIMENSION)

        profile = result["profile"]
        self.assertEqual(profile["name"], "Sara Bennani")
        self.assertEqual(profile["email"], "sara.bennani@example.com")
        self.assertEqual(profile["phone"], "+212 6 12 34 56 78")
        self.assertEqual(profile["location"], "Casablanca")

        v2 = profile["extraction_v2"]
        self.assertEqual(v2["schema_version"], "cv_v2.1")
        self.assertEqual(v2["model"], LINKEDIN_V2_MODEL)

        norm = v2["normalized"]
        self.assertIsNotNone(norm["residence"])
        self.assertEqual(norm["residence"]["city_key"], "casablanca")
        self.assertEqual(len(norm["titles"]), 1)
        self.assertEqual(norm["titles"][0]["role_family"], "backend")

        self.assertEqual(len(norm["experiences"]), 2)
        self.assertEqual(norm["experiences"][0]["work_schedule"], "full_time")
        self.assertEqual(norm["experiences"][0]["date_range"]["status"], "ongoing")
        self.assertEqual(norm["experiences"][1]["relationship"], "internship")
        self.assertEqual(norm["experiences"][1]["date_range"]["status"], "bounded")

        self.assertEqual(len(norm["projects"]), 1)
        self.assertEqual(len(norm["education"]), 1)
        self.assertEqual(len(norm["certifications"]), 1)

        skill_keys = {s["canonical_key"] for s in norm["skills"]}
        self.assertTrue({"java", "spring_boot", "postgresql", "react", "docker", "python"} <= skill_keys)

        lang_by_code = {lang["code"]: lang for lang in norm["languages"]}
        self.assertIn("fr", lang_by_code)
        self.assertIn("en", lang_by_code)
        self.assertIn("B2", lang_by_code["en"]["cefr_levels"])

    def test_profile_without_passages_raises_mapping_error(self) -> None:
        raw = {
            "id": "ACoAAEmpty",
            "firstName": "Only",
            "lastName": "Name",
            "headline": "Consultant",
        }
        with self.assertRaises(LinkedInMappingError):
            ingest_linkedin_profile_v2(raw, embedder=_fake_embedder)

    def test_draft_and_blocks_ground_every_fact_literally(self) -> None:
        draft, blocks = build_linkedin_draft_and_blocks(_sample_apify_profile())
        self.assertEqual(draft.identity_block_ids, [1])
        self.assertEqual(draft.name.text, "Sara Bennani")
        self.assertGreaterEqual(len(blocks), 7)

    def test_api_route_ingest_linkedin_v2_returns_200_and_422(self) -> None:
        client = TestClient(app)
        with patch("app.cv.linkedin_mapper.embed_texts", side_effect=_fake_embedder):
            ok = client.post("/ingest-linkedin-v2", json={"profile": _sample_apify_profile()})
            self.assertEqual(ok.status_code, 200)
            body = ok.json()
            self.assertEqual(body["profile"]["extraction_v2"]["model"], LINKEDIN_V2_MODEL)

            empty = client.post(
                "/ingest-linkedin-v2",
                json={"profile": {"id": "no-exp", "firstName": "A", "lastName": "B"}},
            )
            self.assertEqual(empty.status_code, 422)


class TestEmbeddingRetry(unittest.TestCase):
    def test_retries_on_429_with_retry_after_and_succeeds(self) -> None:
        vec = [1.0] + [0.0] * (OPENROUTER_EMBED_DIMENSION - 1)
        responses = [
            httpx.Response(429, headers={"Retry-After": "2"}, json={"error": "rate limit"}),
            httpx.Response(503, json={"error": "upstream busy"}),
            httpx.Response(
                200,
                json={
                    "model": OPENROUTER_EMBED_MODEL,
                    "data": [{"index": 0, "embedding": vec}],
                },
            ),
        ]
        slept: list[float] = []

        class FakeClient:
            def __init__(self, *args, **kwargs):
                pass

            def __enter__(self):
                return self

            def __exit__(self, *args):
                return False

            def post(self, *args, **kwargs):
                return responses.pop(0)

        with (
            patch("app.core.embedding_client.openrouter_api_key", return_value="test-key"),
            patch("app.core.embedding_client.httpx.Client", FakeClient),
        ):
            vectors = openrouter_embeddings(
                ["hello world"],
                max_attempts=4,
                initial_backoff_s=1.0,
                sleep_fn=slept.append,
            )

        self.assertEqual(len(vectors), 1)
        self.assertEqual(slept, [2.0, 2.0])

    def test_raises_pipeline_error_after_exhausting_retries(self) -> None:
        slept: list[float] = []

        class Always429Client:
            def __init__(self, *args, **kwargs):
                pass

            def __enter__(self):
                return self

            def __exit__(self, *args):
                return False

            def post(self, *args, **kwargs):
                return httpx.Response(429, json={"error": "rate limit"})

        with (
            patch("app.core.embedding_client.openrouter_api_key", return_value="test-key"),
            patch("app.core.embedding_client.httpx.Client", Always429Client),
        ):
            with self.assertRaises(PipelineError):
                openrouter_embeddings(
                    ["hello world"],
                    max_attempts=3,
                    initial_backoff_s=0.5,
                    sleep_fn=slept.append,
                )

        self.assertEqual(slept, [0.5, 1.0])


if __name__ == "__main__":
    unittest.main()
