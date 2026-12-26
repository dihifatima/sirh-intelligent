"""HTTP boundary for the evidence-grounded CV MVP.

Spring Boot owns persistence. This service performs PDF analysis and OpenRouter
calls, and returns data that Spring can validate and store in PostgreSQL.
"""

from __future__ import annotations

import tempfile
import logging
import re
from datetime import date
from pathlib import Path

from fastapi import FastAPI, File, HTTPException, UploadFile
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
from .cv_mvp.verification import Requirement, candidate_status, extract_requirements, verify_candidate
from .ai_v2.api import router as v2_router
from .ai_v2.metrics import metrics


MAX_PDF_BYTES = 10 * 1024 * 1024
app = FastAPI(title="SIRH CV analysis")
app.include_router(v2_router)
app.add_api_route("/metrics", metrics, methods=["GET"], include_in_schema=False)
logger = logging.getLogger(__name__)


class StrictModel(BaseModel):
    model_config = ConfigDict(extra="forbid")


class PrepareSearchRequest(StrictModel):
    query: str = Field(min_length=1, max_length=1500)


class VerifyCandidateRequest(StrictModel):
    requirements: list[Requirement]
    profile: dict
    identity_blocks: list[dict] = Field(default_factory=list)
    as_of: date | None = None


@app.get("/health")
def health() -> dict[str, str]:
    return {"status": "UP"}


@app.post("/analyze-pdf")
def analyze_pdf(file: UploadFile = File(...)) -> dict:
    if file.content_type != "application/pdf" or not file.filename or not file.filename.lower().endswith(".pdf"):
        raise HTTPException(415, "PDF file required")
    data = file.file.read(MAX_PDF_BYTES + 1)
    if len(data) > MAX_PDF_BYTES:
        raise HTTPException(413, "PDF exceeds 10 MiB")
    if b"%PDF-" not in data[:1024]:
        raise HTTPException(422, "Invalid PDF header")
    stage = "PDF reading"
    try:
        with tempfile.TemporaryDirectory(prefix="sirh-cv-") as work:
            folder = Path(work)
            pdf = folder / "source.pdf"
            pdf.write_bytes(data)
            blocks = read_pdf(pdf, folder)
            stage = "profile extraction"
            profile = extract_profile(blocks, folder)
            stage = "passage construction"
            passages = build_passages(profile, blocks)
            stage = "passage embedding"
            vectors = embed_texts([passage["text"] for passage in passages])
            for passage, vector in zip(passages, vectors, strict=True):
                passage["embedding"] = vector
            return {
                "profile": profile,
                "blocks": blocks,
                "passages": passages,
                "embedding_model": OPENROUTER_EMBED_MODEL,
                "embedding_dimensions": OPENROUTER_EMBED_DIMENSION,
            }
    except PipelineError as error:
        # Provider or CV text can appear inside validation failures. Do not echo it.
        logger.warning("CV analysis failed during %s", stage)
        raise HTTPException(502, "CV analysis failed validation or OpenRouter is unavailable") from error


@app.post("/prepare-search")
def prepare_search(request: PrepareSearchRequest) -> dict:
    stage = "requirement extraction"
    try:
        draft = extract_requirements(request.query)
        result = {
            "requirements": [item.model_dump() for item in draft.requirements],
            "needs_clarification": draft.needs_clarification,
            "clarification": draft.clarification,
            "embedding_model": OPENROUTER_EMBED_MODEL,
            "embedding_dimensions": OPENROUTER_EMBED_DIMENSION,
        }
        if not draft.needs_clarification:
            stage = "query embedding"
            result["query_embedding"] = embed_query(request.query)
        return result
    except PipelineError as error:
        safe_status = re.match(
            r"OpenRouter (?:embeddings )?HTTP [1-5][0-9]{2}\b|"
            r"recruitment_requirements response failed schema validation\b",
            str(error),
        )
        logger.warning("prepare-search failed during %s%s", stage, f": {safe_status.group()}" if safe_status else "")
        raise HTTPException(502, "Search preparation failed validation or OpenRouter is unavailable") from error


@app.post("/verify-candidate")
def verify(request: VerifyCandidateRequest) -> dict:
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
        }
    except PipelineError as error:
        logger.warning("verify-candidate failed: %s", error.code)
        raise HTTPException(502, "Candidate verification failed validation or OpenRouter is unavailable") from None
