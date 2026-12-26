"""Hybrid V2 search planning, hint embedding, and candidate verification routes."""

from __future__ import annotations

import copy
import logging
import os
import threading
import time
from collections import OrderedDict
from typing import Any

import httpx
from fastapi import APIRouter, HTTPException
from pydantic import BaseModel, ConfigDict, Field, field_validator

from app.core.config import SearchV2ConfigurationError, load_search_v2_settings
from app.core.errors import PipelineError
from app.core.llm_client import REAL_HTTPX_CLIENT
from app.search.planning.embeddings import EmbedSearchV2Request, embed_search_hints_v2
from app.search.planning.planner import prepare_search_plan_v2
from app.search.planning.schemas import ClarificationAnswerV2
from app.search.verification.ai_verifier import verify_candidate_v2
from app.search.verification.schemas import VerifyCandidateV2Request

logger = logging.getLogger(__name__)
router = APIRouter(tags=["search"])

_REAL_PREPARE_PLAN = prepare_search_plan_v2
_REAL_EMBED_HINTS = embed_search_hints_v2
_CACHE_MAX_ENTRIES = 128


class _TtlLruCache:
    """Thread-safe bounded TTL cache returning deep copies to prevent mutation."""

    def __init__(self, max_entries: int = _CACHE_MAX_ENTRIES) -> None:
        self._max_entries = max_entries
        self._lock = threading.Lock()
        self._data: OrderedDict[Any, tuple[float, dict]] = OrderedDict()

    def _ttl_seconds(self) -> float:
        raw = os.getenv("SEARCH_V2_CACHE_TTL_SECONDS", "300").strip()
        try:
            return max(0.0, float(raw))
        except ValueError:
            return 300.0

    def get(self, key: Any) -> dict | None:
        if self._ttl_seconds() <= 0:
            return None
        now = time.monotonic()
        with self._lock:
            entry = self._data.get(key)
            if entry is None:
                return None
            expires_at, payload = entry
            if now >= expires_at:
                self._data.pop(key, None)
                return None
            self._data.move_to_end(key)
            return copy.deepcopy(payload)

    def set(self, key: Any, value: dict) -> None:
        ttl = self._ttl_seconds()
        if ttl <= 0:
            return
        expires_at = time.monotonic() + ttl
        with self._lock:
            self._data[key] = (expires_at, copy.deepcopy(value))
            self._data.move_to_end(key)
            while len(self._data) > self._max_entries:
                self._data.popitem(last=False)

    def clear(self) -> None:
        with self._lock:
            self._data.clear()


_PLAN_CACHE = _TtlLruCache()
_EMBED_CACHE = _TtlLruCache()


def clear_search_v2_caches() -> None:
    """Clear in-memory plan and embedding TTL caches."""
    _PLAN_CACHE.clear()
    _EMBED_CACHE.clear()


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

    use_cache = (
        httpx.Client is REAL_HTTPX_CLIENT
        and prepare_search_plan_v2 is _REAL_PREPARE_PLAN
    )
    cache_key = (
        request.query,
        tuple(
            (c.reason_code, c.selected_option, c.option_value)
            for c in request.clarifications
        ),
        request.force_ready,
        settings.model,
    )
    if use_cache:
        cached = _PLAN_CACHE.get(cache_key)
        if cached is not None:
            logger.info("prepare_search_v2 cache=hit elapsed_ms=0")
            return cached

    started = time.monotonic()
    try:
        result = prepare_search_plan_v2(
            request.query,
            settings=settings,
            clarifications=request.clarifications,
            force_ready=request.force_ready,
        )
        payload = result.plan.model_dump()
        if use_cache:
            _PLAN_CACHE.set(cache_key, payload)
        logger.info(
            "prepare_search_v2 cache=miss status=%s attempts=%d elapsed_ms=%d",
            payload.get("status"),
            result.attempts,
            int((time.monotonic() - started) * 1000),
        )
        return payload
    except PipelineError as error:
        logger.warning("prepare-search-v2 failed: %s", error)
        raise HTTPException(
            502, "V2 search preparation failed validation or OpenRouter is unavailable"
        ) from error


@router.post("/embed-search-v2")
def embed_search_v2(request: EmbedSearchV2Request) -> dict:
    use_cache = (
        httpx.Client is REAL_HTTPX_CLIENT
        and embed_search_hints_v2 is _REAL_EMBED_HINTS
    )
    cache_key = tuple((h.id, h.text) for h in request.hints)
    if use_cache:
        cached = _EMBED_CACHE.get(cache_key)
        if cached is not None:
            logger.info("embed_search_v2 cache=hit hints=%d elapsed_ms=0", len(request.hints))
            return cached

    started = time.monotonic()
    try:
        payload = embed_search_hints_v2(request.hints)
        if use_cache:
            _EMBED_CACHE.set(cache_key, payload)
        logger.info(
            "embed_search_v2 cache=miss hints=%d elapsed_ms=%d",
            len(request.hints),
            int((time.monotonic() - started) * 1000),
        )
        return payload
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
