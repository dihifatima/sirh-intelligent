"""CV PDF and LinkedIn V2 ingestion router (POST /analyze-pdf, POST /ingest-linkedin-v2)."""

from __future__ import annotations

import logging
import tempfile
from pathlib import Path
from typing import Any

from fastapi import APIRouter, File, HTTPException, UploadFile
from pydantic import BaseModel, ConfigDict

from app.core.config import (
    OPENROUTER_EMBED_DIMENSION,
    OPENROUTER_EMBED_MODEL,
    CvConfigurationError,
    load_cv_extraction_settings,
)
from app.core.embedding_client import embed_texts
from app.core.errors import PipelineError, ProviderTransportError
from app.core.pdf_reader import PdfInputError, read_pdf
from app.cv.adapter import extract_profile_v2
from app.cv.linkedin_mapper import LinkedInMappingError, ingest_linkedin_profile_v2
from app.cv.passages import NoIndexablePassagesError, build_passages
from app.cv.validator import ExtractionValidationError

MAX_PDF_BYTES = 10 * 1024 * 1024

logger = logging.getLogger(__name__)
router = APIRouter(tags=["cv"])


def cv_error(status: int, code: str, message: str) -> HTTPException:
    return HTTPException(status, {"code": code, "message": message})


class IngestLinkedInRequest(BaseModel):
    model_config = ConfigDict(extra="forbid")
    profile: dict[str, Any]


@router.post("/ingest-linkedin-v2")
def ingest_linkedin_v2(request: IngestLinkedInRequest) -> dict:
    """Deterministically normalize and embed one Apify LinkedIn profile into V2."""
    try:
        return ingest_linkedin_profile_v2(request.profile)
    except (LinkedInMappingError, ExtractionValidationError) as error:
        raise HTTPException(422, str(error)) from error
    except PipelineError as error:
        raise HTTPException(
            502, "LinkedIn profile embedding failed or OpenRouter is unavailable"
        ) from error


@router.post("/analyze-pdf")
def analyze_pdf(file: UploadFile = File(...)) -> dict:
    if (
        file.content_type != "application/pdf"
        or not file.filename
        or not file.filename.lower().endswith(".pdf")
    ):
        raise cv_error(415, "PDF_REQUIRED", "A PDF file is required.")
    data = file.file.read(MAX_PDF_BYTES + 1)
    if len(data) > MAX_PDF_BYTES:
        raise cv_error(413, "PDF_TOO_LARGE", "The PDF exceeds 10 MiB.")
    if b"%PDF-" not in data[:1024]:
        raise cv_error(422, "PDF_INVALID", "The PDF header is invalid.")
    try:
        settings = load_cv_extraction_settings()
    except CvConfigurationError as error:
        logger.warning("cv_extraction configuration_error: %s", error)
        raise cv_error(500, "CV_CONFIGURATION_FAILED", "CV extraction is not configured.") from error
    with tempfile.TemporaryDirectory(prefix="sirh-cv-") as work:
        folder = Path(work)
        pdf = folder / "source.pdf"
        pdf.write_bytes(data)
        try:
            blocks = read_pdf(pdf, folder)
        except PdfInputError as error:
            raise cv_error(error.status, error.code, str(error)) from None
        except Exception as error:
            logger.warning("cv_analysis stage=conversion error_type=%s", type(error).__name__)
            raise cv_error(502, "PDF_CONVERSION_FAILED", "PDF conversion failed.") from None
        try:
            profile = extract_profile_v2(blocks, folder, settings=settings).profile
            passages = build_passages(profile, blocks)
        except NoIndexablePassagesError:
            raise cv_error(422, "CV_NO_INDEXABLE_CONTENT", "No experience, project or skill passage was found.") from None
        except ProviderTransportError:
            logger.warning("cv_analysis stage=provider code=CV_PROVIDER_UNAVAILABLE")
            raise cv_error(502, "CV_PROVIDER_UNAVAILABLE", "The extraction provider could not respond.") from None
        except (PipelineError, ExtractionValidationError) as error:
            logger.warning("cv_analysis stage=extraction error_type=%s", type(error).__name__)
            raise cv_error(502, "CV_EXTRACTION_FAILED", "CV extraction or source validation failed.") from None
        try:
            vectors = embed_texts([passage["text"] for passage in passages])
            for passage, vector in zip(passages, vectors, strict=True):
                passage["embedding"] = vector
        except ValueError as error:
            logger.warning("cv_analysis stage=embedding error_type=%s", type(error).__name__)
            raise cv_error(502, "CV_EMBEDDING_FAILED", "CV indexing failed.") from None
        return {
            "profile": profile,
            "blocks": blocks,
            "passages": passages,
            "embedding_model": OPENROUTER_EMBED_MODEL,
            "embedding_dimensions": OPENROUTER_EMBED_DIMENSION,
        }
