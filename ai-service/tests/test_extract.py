import json
from pathlib import Path

import httpx
from fastapi.testclient import TestClient

from app.main import app, ollama_timeout_seconds


def test_legacy_raw_capture_flag_cannot_write_cv_data(monkeypatch):
    monkeypatch.setenv("AI_CAPTURE_OLLAMA_RAW", "1")
    directory = Path(__file__).resolve().parents[1] / ".diagnostics"
    before = {path.name for path in directory.glob("*")} if directory.exists() else set()
    def forbidden_write(*args, **kwargs):
        raise AssertionError("Diagnostic file write attempted")
    monkeypatch.setattr(Path, "write_text", forbidden_write)
    async def fake_post(self, url, **kwargs):
        result = {"identity": {}, "education": [], "internships": [], "experience": [],
                  "projects": [], "certifications": [], "skills": ["Python"]}
        return httpx.Response(200, json={"message": {"content": json.dumps(result)}},
                              request=httpx.Request("POST", url))
    monkeypatch.setattr(httpx.AsyncClient, "post", fake_post)
    response = TestClient(app).post("/extract", json={"text": "Python"})
    assert response.status_code == 200
    after = {path.name for path in directory.glob("*")} if directory.exists() else set()
    assert after == before


def test_extract_with_mocked_ollama(monkeypatch):
    result = {"identity": {"name": "Nora", "email": None, "phone": None, "location": None},
              "education": [], "internships": [], "experience": [], "projects": [],
              "certifications": [], "skills": ["Python"], "warnings": []}

    async def fake_post(self, url, **kwargs):
        assert url.endswith("/api/chat")
        assert kwargs["json"]["model"] == "qwen2.5:1.5b-instruct"
        assert kwargs["json"]["options"]["temperature"] == 0
        assert kwargs["json"]["format"]["additionalProperties"] is False
        return httpx.Response(200, json={"message": {"content": json.dumps(result)}},
                              request=httpx.Request("POST", url))

    monkeypatch.setattr(httpx.AsyncClient, "post", fake_post)
    response = TestClient(app).post("/extract", json={"text": "Nora — Python"})
    assert response.status_code == 200
    assert response.json() == result


def test_invalid_ollama_response_is_reported(monkeypatch):
    async def fake_post(self, url, **kwargs):
        return httpx.Response(200, json={"message": {"content": "{}"}},
                              request=httpx.Request("POST", url))

    monkeypatch.setattr(httpx.AsyncClient, "post", fake_post)
    response = TestClient(app).post("/extract", json={"text": "CV"})
    assert response.status_code == 502


def test_partial_rejection_preserves_distinct_events(monkeypatch):
    cv = "Licence Informatique, Université Cadi Ayyad, 2021-2024. Stage développeur Java chez HPS, juin-août 2025. Projet académique Spring Boot. Compétences : Java, Spring Boot, SQL."
    def event(title, evidence, organization=None, start=None, end=None):
        return {"title": title, "organization": organization, "start_date": start,
                "end_date": end, "description": None, "evidence": evidence}
    education = "Licence Informatique, Université Cadi Ayyad, 2021-2024"
    internship = "Stage développeur Java chez HPS, juin-août 2025"
    project = "Projet académique Spring Boot"
    result = {"identity": {"name": "CV"},
              "education": [event("Licence Informatique", education, "Université Cadi Ayyad", "2021", "2024")],
              "internships": [event("Stage développeur Java", internship, "HPS", "2025-06", "2025-08")],
              "experience": [event("Projet académique Spring Boot", project)],
              "projects": [event("Projet académique Spring Boot", project)],
              "certifications": [event("Licence Informatique", education, "Université Cadi Ayyad")],
              "skills": ["Java", "Spring Boot", "SQL"]}
    async def fake_post(self, url, **kwargs):
        return httpx.Response(200, json={"message": {"content": json.dumps(result)}},
                              request=httpx.Request("POST", url))
    monkeypatch.setattr(httpx.AsyncClient, "post", fake_post)
    response = TestClient(app).post("/extract", json={"text": cv})
    assert response.status_code == 200
    body = response.json()
    assert [len(body[key]) for key in ("education", "internships", "projects", "skills", "experience", "certifications")] == [1, 1, 1, 3, 0, 0]
    assert body["internships"][0]["start_date"] == "2025-06"
    assert body["warnings"]


def test_invented_day_rejected_but_other_event_survives(monkeypatch):
    result = {"identity": {}, "education": [], "internships": [], "experience": [],
              "projects": [{"title": "Projet Java", "organization": None, "start_date": None,
                            "end_date": None, "description": None, "evidence": "Projet Java"}],
              "certifications": [{"title": "Projet Java", "organization": None,
                                  "start_date": "2025-01-01", "end_date": None,
                                  "description": None, "evidence": "Projet Java"}], "skills": []}
    async def fake_post(self, url, **kwargs):
        return httpx.Response(200, json={"message": {"content": json.dumps(result)}},
                              request=httpx.Request("POST", url))
    monkeypatch.setattr(httpx.AsyncClient, "post", fake_post)
    response = TestClient(app).post("/extract", json={"text": "Projet Java"})
    assert response.status_code == 200
    assert response.json()["certifications"] == []
    assert "date" in response.json()["warnings"][0]


def test_ollama_timeout_configuration_and_response(monkeypatch):
    monkeypatch.delenv("OLLAMA_TIMEOUT_SECONDS", raising=False)
    assert ollama_timeout_seconds() == 120
    assert ollama_timeout_seconds() < 180
    monkeypatch.setenv("OLLAMA_TIMEOUT_SECONDS", "75")
    assert ollama_timeout_seconds() == 75

    seen = []

    class TimedOutClient:
        def __init__(self, *, timeout):
            seen.append(timeout)

        async def __aenter__(self):
            return self

        async def __aexit__(self, *args):
            return None

        async def post(self, url, **kwargs):
            raise httpx.ReadTimeout("Ollama did not respond")

    monkeypatch.setattr(httpx, "AsyncClient", TimedOutClient)
    response = TestClient(app).post("/extract", json={"text": "CV fictif"})
    assert seen == [75]
    assert response.status_code == 504
    assert response.json()["detail"] == "Ollama timed out after 75 seconds"
