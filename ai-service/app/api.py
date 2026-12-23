"""HTTP boundary for the evidence-grounded CV MVP.

Spring Boot owns persistence. This service performs PDF analysis and OpenRouter
calls, and returns data that Spring can validate and store in PostgreSQL.
"""

from __future__ import annotations

import hmac
import json
import os
import tempfile
import logging
from datetime import date
from pathlib import Path

from fastapi import Depends, FastAPI, File, Header, HTTPException, UploadFile
from pydantic import BaseModel, ConfigDict, Field

from .cv_mvp.pipeline import (
    OPENROUTER_EMBED_DIMENSION,
    OPENROUTER_EMBED_MODEL,
    PipelineError,
    build_passages,
    embed_query,
    embed_texts,
    extract_profile,
    read_pdf,
)
from .cv_mvp.safety import scan_untrusted
from .cv_mvp.verification import Requirement, candidate_status, extract_requirements, verify_candidate


MAX_PDF_BYTES = 10 * 1024 * 1024
MAX_REQUIREMENTS = 50
MAX_PROFILE_CHARS = 200_000
app = FastAPI(title="SIRH CV analysis")
logger = logging.getLogger(__name__)


def require_service_token(x_service_token: str | None = Header(default=None, alias="X-Service-Token")) -> None:
    """Reject calls that do not carry the shared backend service token.

    An empty AI_SERVICE_TOKEN keeps local development possible; production
    deployments must set it on both the backend and this service.
    """
    expected = os.getenv("AI_SERVICE_TOKEN", "").strip()
    if not expected:
        return
    if not x_service_token or not hmac.compare_digest(x_service_token, expected):
        raise HTTPException(status_code=401, detail="Service authentication required")


class StrictModel(BaseModel):
    model_config = ConfigDict(extra="forbid")


class PrepareSearchRequest(StrictModel):
    query: str = Field(min_length=1, max_length=1500)


class VerifyCandidateRequest(StrictModel):
    requirements: list[Requirement]
    profile: dict
    identity_blocks: list[dict] = Field(default_factory=list)
    as_of: date | None = None


class EmbedRequest(StrictModel):
    texts: list[str] = Field(min_length=1, max_length=100)


@app.get("/health")
def health() -> dict[str, str]:
    return {"status": "UP"}


@app.post("/analyze-pdf", dependencies=[Depends(require_service_token)])
def analyze_pdf(file: UploadFile = File(...)) -> dict:
    if file.content_type != "application/pdf" or not file.filename or not file.filename.lower().endswith(".pdf"):
        raise HTTPException(415, "PDF file required")
    data = file.file.read(MAX_PDF_BYTES + 1)
    if len(data) > MAX_PDF_BYTES:
        raise HTTPException(413, "PDF exceeds 10 MiB")
    if b"%PDF-" not in data[:1024]:
        raise HTTPException(422, "Invalid PDF header")
    try:
        with tempfile.TemporaryDirectory(prefix="sirh-cv-") as work:
            folder = Path(work)
            pdf = folder / "source.pdf"
            pdf.write_bytes(data)
            blocks = read_pdf(pdf, folder)
            safety = scan_untrusted("\n".join(block["text"] for block in blocks))
            if safety["risk"] != "low":
                logger.warning("PDF contained suspicious text: %s", safety["flags"])
            profile = extract_profile(blocks, folder)
            passages = build_passages(profile, blocks)
            vectors = embed_texts([passage["text"] for passage in passages])
            for passage, vector in zip(passages, vectors, strict=True):
                passage["embedding"] = vector
            return {
                "profile": profile,
                "blocks": blocks,
                "passages": passages,
                "embedding_model": OPENROUTER_EMBED_MODEL,
                "embedding_dimensions": OPENROUTER_EMBED_DIMENSION,
                "safety": safety,
            }
    except PipelineError as error:
        # Provider or CV text can appear inside validation failures. Do not echo it.
        raise HTTPException(502, "CV analysis failed validation or OpenRouter is unavailable") from error


@app.post("/prepare-search", dependencies=[Depends(require_service_token)])
def prepare_search(request: PrepareSearchRequest) -> dict:
    safety = scan_untrusted(request.query)
    if safety["risk"] == "high":
        raise HTTPException(422, "Search query rejected: untrusted instructions detected")
    stage = "requirement extraction"
    try:
        draft = extract_requirements(request.query)
        result = {
            "requirements": [item.model_dump() for item in draft.requirements],
            "needs_clarification": draft.needs_clarification,
            "clarification": draft.clarification,
            "embedding_model": OPENROUTER_EMBED_MODEL,
            "embedding_dimensions": OPENROUTER_EMBED_DIMENSION,
            "safety": safety,
        }
        if not draft.needs_clarification:
            stage = "query embedding"
            result["query_embedding"] = embed_query(request.query)
        return result
    except PipelineError as error:
        logger.warning("prepare-search failed during %s: %s", stage, error)
        raise HTTPException(502, "Search preparation failed validation or OpenRouter is unavailable") from error


@app.post("/embed-passages", dependencies=[Depends(require_service_token)])
def embed_passages(request: EmbedRequest) -> dict:
    """Embed provider passages without calling the language model.

    Used by the recruiter enrichment flow: profiles imported from a data
    provider are already structured, so only the vectors are needed.
    """
    if any(len(text) > 4000 for text in request.texts):
        raise HTTPException(413, "Passage too large")
    if any(not text.strip() for text in request.texts):
        raise HTTPException(422, "Empty passage")
    try:
        vectors = embed_texts(request.texts)
    except PipelineError as error:
        logger.warning("embed-passages failed: %s", error)
        if "HTTP 429" in str(error):
            raise HTTPException(429, "OpenRouter rate limit reached; retry later") from error
        raise HTTPException(502, "Embedding failed or OpenRouter is unavailable") from error
    return {
        "embeddings": vectors,
        "embedding_model": OPENROUTER_EMBED_MODEL,
        "embedding_dimensions": OPENROUTER_EMBED_DIMENSION,
    }


@app.post("/verify-candidate", dependencies=[Depends(require_service_token)])
def verify(request: VerifyCandidateRequest) -> dict:
    if len(request.requirements) > MAX_REQUIREMENTS:
        raise HTTPException(422, "Too many requirements")
    profile_text = json.dumps(request.profile, ensure_ascii=False)
    if len(profile_text) > MAX_PROFILE_CHARS:
        raise HTTPException(413, "Profile too large")
    safety = scan_untrusted(profile_text, max_chars=MAX_PROFILE_CHARS)
    if safety["risk"] != "low":
        logger.warning("Candidate profile contained suspicious text: %s", safety["flags"])
    try:
        assessments = verify_candidate(
            request.requirements,
            request.profile,
            identity_blocks=request.identity_blocks,
            as_of=request.as_of or date.today(),
        )
        return {
            "assessments": assessments,
            "final_status": candidate_status(request.requirements, assessments),
            "safety": safety,
        }
    except PipelineError as error:
        raise HTTPException(502, "Candidate verification failed validation or OpenRouter is unavailable") from error
