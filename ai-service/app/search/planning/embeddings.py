"""Dedicated internal Qwen query-hint embedding helper for STEP 07 hybrid retrieval.

Reuses the existing ``QUERY_INSTRUCTION``, ``OPENROUTER_EMBED_MODEL``
(``qwen/qwen3-embedding-8b``), ``OPENROUTER_EMBED_DIMENSION`` (4096), and
batch-of-16 validated transport in ``app.core.embedding_client``.

Never invokes DeepSeek, parses recruiter queries, retrieves CVs, or logs
query text, vectors, or provider payloads.
"""

from __future__ import annotations

import logging
import math
import re
import time
from typing import Any

from pydantic import BaseModel, ConfigDict, Field, field_validator, model_validator

from app.core.config import (
    OPENROUTER_EMBED_DIMENSION,
    OPENROUTER_EMBED_MODEL,
    QUERY_INSTRUCTION,
)
from app.core.embedding_client import embed_texts
from app.core.errors import PipelineError

logger = logging.getLogger(__name__)

MAX_EMBED_HINTS = 32
MAX_HINT_TEXT_LENGTH = 500
EMBED_BATCH_SIZE = 16


def normalize_hint_text(text: str) -> str:
    """Collapse surrounding/internal whitespace while preserving exact meaning and punctuation."""
    return re.sub(r"\s+", " ", text.strip())


def format_qwen_query_hint(normalized_text: str) -> str:
    """Prepend the existing Qwen query instruction exactly once."""
    return f"Instruct: {QUERY_INSTRUCTION}\nQuery: {normalized_text}"


class EmbedSearchHintItem(BaseModel):
    model_config = ConfigDict(extra="forbid")

    id: str = Field(min_length=1, max_length=64)
    text: str = Field(min_length=1, max_length=MAX_HINT_TEXT_LENGTH)

    @field_validator("id", "text")
    @classmethod
    def _reject_blank(cls, value: str) -> str:
        if not value.strip():
            raise ValueError("Field must contain non-blank text.")
        return value


class EmbedSearchV2Request(BaseModel):
    model_config = ConfigDict(extra="forbid")

    hints: list[EmbedSearchHintItem] = Field(min_length=1, max_length=MAX_EMBED_HINTS)

    @model_validator(mode="after")
    def _validate_unique_ids(self) -> EmbedSearchV2Request:
        seen: set[str] = set()
        for hint in self.hints:
            if hint.id in seen:
                raise ValueError("Hint IDs must be unique.")
            seen.add(hint.id)
        return self


def embed_search_hints_v2(hints: list[EmbedSearchHintItem]) -> dict[str, Any]:
    """Deduplicate, format with Qwen query instruction, embed in batches of 16, and restore mapping."""
    if not hints or len(hints) > MAX_EMBED_HINTS:
        raise PipelineError(f"Expected 1 to {MAX_EMBED_HINTS} semantic hints.")

    started = time.monotonic()
    unique_texts: list[str] = []
    text_to_idx: dict[str, int] = {}
    hint_to_unique_idx: list[tuple[str, int]] = []

    for item in hints:
        norm = normalize_hint_text(item.text)
        if not norm:
            raise PipelineError("Semantic hint text must not be blank.")
        idx = text_to_idx.get(norm)
        if idx is None:
            idx = len(unique_texts)
            text_to_idx[norm] = idx
            unique_texts.append(norm)
        hint_to_unique_idx.append((item.id, idx))

    formatted_inputs = [format_qwen_query_hint(text) for text in unique_texts]
    vectors = embed_texts(formatted_inputs)
    if len(vectors) != len(unique_texts):
        raise PipelineError("Embedding vector count does not match unique hint count.")

    for vec in vectors:
        if len(vec) != OPENROUTER_EMBED_DIMENSION:
            raise PipelineError("Embedding vector dimension mismatch.")
        if any(not math.isfinite(v) for v in vec):
            raise PipelineError("Embedding vector contains non-finite values.")

    batch_count = (len(unique_texts) + EMBED_BATCH_SIZE - 1) // EMBED_BATCH_SIZE
    elapsed_ms = int((time.monotonic() - started) * 1000)
    logger.info(
        "search_embed version=v2 outcome=succeeded model=%s hints=%d unique=%d batches=%d elapsed_ms=%d",
        OPENROUTER_EMBED_MODEL,
        len(hints),
        len(unique_texts),
        batch_count,
        elapsed_ms,
    )

    return {
        "embedding_model": OPENROUTER_EMBED_MODEL,
        "embedding_dimensions": OPENROUTER_EMBED_DIMENSION,
        "unique_embedded_count": len(unique_texts),
        "provider_batch_count": batch_count,
        "embeddings": [
            {"id": hint_id, "embedding": vectors[u_idx]}
            for hint_id, u_idx in hint_to_unique_idx
        ],
    }
