"""Hybrid V2 search planning, hint embedding, and candidate verification routes."""

from __future__ import annotations

import logging

from fastapi import APIRouter, HTTPException
from pydantic import BaseModel, ConfigDict, Field, field_validator

from app.core.config import SearchV2ConfigurationError, load_search_v2_settings
from app.core.errors import PipelineError
from app.search.planning.embeddings import EmbedSearchV2Request, embed_search_hints_v2
from app.search.planning.planner import prepare_search_plan_v2
from app.search.planning.schemas import ClarificationAnswerV2
from app.search.verification.ai_verifier import verify_candidate_v2
from app.search.verification.schemas import VerifyCandidateV2Request

logger = logging.getLogger(__name__)
router = APIRouter(tags=["search"])


class PrepareSearchV2Request(BaseModel):
    model_config = ConfigDict(extra="forbid")

    query: str = Field(min_length=1, max_length=1500)
    clarifications: list[ClarificationAnswerV2] = Field(default_factory=list, max_length=5)
    force_ready: bool = False

    @field_validator("query")
    @classmethod
    def _reject_blank_query(cls, value: str) -> str:
        # Preserve exact original characters and spacing for source span grounding.
        if not value.strip():
            raise ValueError("Search query must contain at least one non-blank character.")
        return value


@router.post("/prepare-search-v2")
def prepare_search_v2(request: PrepareSearchV2Request) -> dict:
    try:
        settings = load_search_v2_settings()
    except SearchV2ConfigurationError as error:
        logger.warning("search_plan configuration_error: %s", error)
        raise HTTPException(500, "Invalid V2 search planner configuration") from error
    try:
        result = prepare_search_plan_v2(
            request.query,
            settings=settings,
            clarifications=request.clarifications,
            force_ready=request.force_ready,
        )
        return result.plan.model_dump()
    except PipelineError as error:
        logger.warning("prepare-search-v2 failed: %s", error)
        raise HTTPException(
            502, "V2 search preparation failed validation or OpenRouter is unavailable"
        ) from error


@router.post("/embed-search-v2")
def embed_search_v2(request: EmbedSearchV2Request) -> dict:
    try:
        return embed_search_hints_v2(request.hints)
    except PipelineError as error:
        logger.warning("embed-search-v2 failed: %s", error)
        raise HTTPException(
            502, "V2 semantic hint embedding failed validation or OpenRouter is unavailable"
        ) from error


@router.post("/verify-candidate-v2")
def verify_v2(request: VerifyCandidateV2Request) -> dict:
    try:
        settings = load_search_v2_settings()
    except SearchV2ConfigurationError as error:
        logger.warning("verify_v2 configuration_error: %s", error)
        raise HTTPException(500, "Invalid V2 verification configuration") from error
    try:
        response = verify_candidate_v2(request, settings=settings)
        return response.model_dump(mode="json")
    except PipelineError as error:
        logger.warning("verify-candidate-v2 failed: %s", error)
        raise HTTPException(
            502, "V2 candidate verification failed or OpenRouter is unavailable"
        ) from error
