"""CV PDF ingestion router (POST /analyze-pdf)."""

from __future__ import annotations

import logging
import tempfile
from pathlib import Path

from fastapi import APIRouter, File, HTTPException, UploadFile

from app.core.config import (
    OPENROUTER_EMBED_DIMENSION,
    OPENROUTER_EMBED_MODEL,
    CvConfigurationError,
    load_cv_extraction_settings,
)
from app.core.embedding_client import embed_texts
from app.core.errors import PipelineError
from app.core.pdf_reader import read_pdf
from app.cv.adapter import extract_profile_v2
from app.cv.passages import build_passages

MAX_PDF_BYTES = 10 * 1024 * 1024

logger = logging.getLogger(__name__)
router = APIRouter(tags=["cv"])


@router.post("/analyze-pdf")
def analyze_pdf(file: UploadFile = File(...)) -> dict:
    if (
        file.content_type != "application/pdf"
        or not file.filename
        or not file.filename.lower().endswith(".pdf")
    ):
        raise HTTPException(415, "PDF file required")
    data = file.file.read(MAX_PDF_BYTES + 1)
    if len(data) > MAX_PDF_BYTES:
        raise HTTPException(413, "PDF exceeds 10 MiB")
    if b"%PDF-" not in data[:1024]:
        raise HTTPException(422, "Invalid PDF header")
    try:
        settings = load_cv_extraction_settings()
    except CvConfigurationError as error:
        logger.warning("cv_extraction configuration_error: %s", error)
        raise HTTPException(500, "Invalid CV extraction configuration") from error
    try:
        with tempfile.TemporaryDirectory(prefix="sirh-cv-") as work:
            folder = Path(work)
            pdf = folder / "source.pdf"
            pdf.write_bytes(data)
            blocks = read_pdf(pdf, folder)
            profile = extract_profile_v2(blocks, folder, settings=settings).profile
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
            }
    except PipelineError as error:
        # Provider or CV text can appear inside validation failures. Do not echo it.
        raise HTTPException(
            502, "CV analysis failed validation or OpenRouter is unavailable"
        ) from error
