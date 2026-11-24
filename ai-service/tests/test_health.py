from fastapi.testclient import TestClient

from app.main import app


def test_health_does_not_call_ollama(monkeypatch):
    def forbidden(*args, **kwargs):
        raise AssertionError("Ollama should not be called")

    monkeypatch.setattr("httpx.AsyncClient.post", forbidden)
    response = TestClient(app).get("/health")
    assert response.status_code == 200
    assert response.json() == {"status": "UP"}
