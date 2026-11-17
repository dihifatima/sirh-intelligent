from fastapi.testclient import TestClient

from app.main import app, compute_score

client = TestClient(app)


def test_health():
    response = client.get("/health")
    assert response.status_code == 200
    assert response.json()["status"] == "UP"


def test_compute_score_partial_match():
    assert compute_score(["React", "TypeScript"], ["react", "java"]) == 0.5


def test_match_endpoint():
    response = client.post(
        "/match",
        json={"required_skills": ["React"], "candidate_skills": ["React", "CSS"]},
    )
    assert response.json()["score"] == 1.0
