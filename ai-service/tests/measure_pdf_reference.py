"""Measure the real PDF endpoint without persisting CV content."""
import json
import pathlib
import time

import httpx
from fastapi.testclient import TestClient

from app.main import app

metrics = []
original_post = httpx.AsyncClient.post


async def measured_post(self, url, **kwargs):
    started = time.perf_counter()
    response = await original_post(self, url, **kwargs)
    data = response.json()
    metrics.append({
        "elapsed_seconds": round(time.perf_counter() - started, 3),
        "prompt_chars": len(kwargs["json"]["messages"][0]["content"]),
        "schema_chars": len(json.dumps(kwargs["json"]["format"])),
        "load_seconds": data.get("load_duration", 0) / 1e9,
        "input_tokens": data.get("prompt_eval_count"),
        "input_seconds": data.get("prompt_eval_duration", 0) / 1e9,
        "output_tokens": data.get("eval_count"),
        "generation_seconds": data.get("eval_duration", 0) / 1e9,
    })
    return response


httpx.AsyncClient.post = measured_post
pdf = pathlib.Path("../tests/fixtures/cv-reference-ten-events.pdf")
started = time.perf_counter()
response = TestClient(app).post("/extract-pdf", files={"file": (pdf.name, pdf.read_bytes(), "application/pdf")})
body = response.json()
print(json.dumps({"status": response.status_code,
                  "elapsed_seconds": round(time.perf_counter() - started, 3),
                  "ollama_calls": metrics,
                  "counts": {field: len(body.get("extraction", {}).get(field, []))
                             for field in ("education", "internships", "experience", "projects", "certifications", "skills")},
                  "warning_count": len(body.get("warnings", []))}))
