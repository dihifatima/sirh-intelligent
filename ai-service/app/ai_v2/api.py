import logging
import tempfile
from pathlib import Path
from time import perf_counter
from typing import Annotated

from fastapi import APIRouter, File, HTTPException, UploadFile

from ..cv_mvp.pipeline import PipelineError
from . import PIPELINE_VERSION
from .entity_review import ReviewRequest, suggest
from .ingestion import ReviewRequired, analyze_blocks, analyze_document
from .metrics import observe
from .schemas import SearchRequest, Strict
from .search import RerankRequest, VectorRequest, parse, rerank, vectors

router = APIRouter(prefix="/v2")
logger = logging.getLogger(__name__)
MAX_PDF_BYTES = 10 * 1024 * 1024


class BackfillRequest(Strict):
    blocks: list[dict]


def run(stage, operation):
    started = perf_counter()
    outcome = "success"
    try:
        return operation()
    except ReviewRequired as error:
        outcome = "review"
        if stage in {"ingestion", "backfill"}:
            return {"status": "NEEDS_REVIEW", "reason": str(error), "pipeline_version": PIPELINE_VERSION}
        raise HTTPException(502, "AI returned an invalid result") from None
    except PipelineError as error:
        outcome = "provider_or_document_error"
        logger.warning("AI V2 %s failed: %s", stage, error.code)
        raise HTTPException(502, "AI processing unavailable") from None
    except Exception as error:  # noqa: BLE001 - exception messages can contain source content.
        outcome = "error"
        logger.error("AI V2 %s failed: %s", stage, type(error).__name__)
        raise HTTPException(500, "AI processing failed") from None
    finally:
        observe(stage, outcome, perf_counter() - started)


@router.post("/analyze-pdf")
def analyze(file: Annotated[UploadFile, File()]):
    if file.content_type != "application/pdf" or not (file.filename or "").lower().endswith(".pdf"):
        raise HTTPException(415, "PDF file required")
    data = file.file.read(MAX_PDF_BYTES + 1)
    if len(data) > MAX_PDF_BYTES:
        raise HTTPException(413, "PDF exceeds 10 MiB")
    if not data.startswith(b"%PDF-"):
        raise HTTPException(422, "Invalid PDF header")
    with tempfile.TemporaryDirectory(prefix="sirh-v2-") as work:
        pdf = Path(work) / "source.pdf"
        pdf.write_bytes(data)
        return run("ingestion", lambda: analyze_document(pdf, pdf.parent))


@router.post("/backfill")
def backfill(request: BackfillRequest):
    return run("backfill", lambda: analyze_blocks(request.blocks))


@router.post("/parse-search")
def parse_search(request: SearchRequest):
    return run("parse", lambda: parse(request.query))


@router.post("/vectors")
def search_vectors(request: VectorRequest):
    return run("retrieval_vectors", lambda: vectors(request))


@router.post("/rerank")
def search_rerank(request: RerankRequest):
    return run("rerank", lambda: rerank(request))


@router.post("/suggest-entity")
def suggest_entity(request: ReviewRequest):
    return run("entity_suggestion", lambda: suggest(request))
