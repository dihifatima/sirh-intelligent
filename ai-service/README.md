# SIRH CV analysis service

FastAPI runs the evidence-grounded CV pipeline adapted from `cv-mvp`. Docling
reads PDF files locally. OpenRouter handles CV section classification, Qwen3
Embedding 8B vectors, recruiter requirement extraction, and candidate
verification. The service has no candidate database: Spring Boot persists its
responses in PostgreSQL.

Python 3.12 is used by Docker, the dependency lock and CI. From `ai-service/`:

```powershell
py -3.12 -m venv .venv
.\.venv\Scripts\python.exe -m pip install -r requirements.lock
$env:OPENROUTER_API_KEY = 'YOUR_KEY'
.\.venv\Scripts\python.exe -m uvicorn app.main:app --host 127.0.0.1 --port 8000
```

In Docker Compose, set `OPENROUTER_API_KEY` in the root `.env` instead. CV text,
contact information, passages, and recruiter queries are sent to OpenRouter and
its model providers. The key remains in the Python service and is not sent to
the browser or Spring API clients.

## Endpoints

- `GET /health`: process health; it does not spend API credits or test the key.
- `POST /analyze-pdf`: multipart field `file`, maximum 10 MiB, returns grounded
  profile, Docling blocks, passages, Qwen vectors, and model/dimension metadata.
- `POST /prepare-search`: JSON `{"query":"Java developer"}`; returns structured
  requirements plus a 4,096-value query vector, or a clarification request.
- `POST /verify-candidate`: JSON with `requirements`, `profile`, and
  `identity_blocks`; returns evidence verdicts and final candidate status.

The source modules are `app/cv_mvp/pipeline.py` and
`app/cv_mvp/verification.py`. Request artifacts are created in a temporary
directory and discarded when analysis completes. No SQLite file is used.
For local mocked tests:

```powershell
python -m unittest discover -s tests -p test_api.py -v
```

Docling may download public model weights on first use. The versioned AI V2
ingestion endpoint supports OCR. See the [AI V2 architecture](../docs/ai/ARCHITECTURE_V2.md)
for the Spring integration, activation settings and evaluation.
