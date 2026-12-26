"""Unified server-side configuration for CV extraction, search planning, and OpenRouter."""

from __future__ import annotations

import os
from collections.abc import Mapping
from dataclasses import dataclass
from pathlib import Path
from typing import Literal

from dotenv import dotenv_values

from .errors import PipelineError

# OpenRouter endpoints & embedding constants
OPENROUTER_URL = "https://openrouter.ai/api/v1/chat/completions"
OPENROUTER_EMBED_URL = "https://openrouter.ai/api/v1/embeddings"
OPENROUTER_EMBED_MODEL = "qwen/qwen3-embedding-8b"
OPENROUTER_EMBED_DIMENSION = 4096
QUERY_INSTRUCTION = (
    "Given a recruitment search request, retrieve CV passages describing "
    "relevant professional experience, projects and technical skills."
)

# Local fallback .env paths (ai-service/.env and repository root .env)
_AI_SERVICE_ROOT = Path(__file__).resolve().parents[2]
DOTENV_PATHS: tuple[Path, ...] = (
    _AI_SERVICE_ROOT / ".env",
    _AI_SERVICE_ROOT.parent / ".env",
)

# CV extraction settings (V2 default)
CVExtractionVersion = Literal["v2"]
DEFAULT_CV_EXTRACTION_VERSION: CVExtractionVersion = "v2"
DEFAULT_CV_V2_MODEL = "deepseek/deepseek-v4.1-flash-1214"
DEFAULT_CV_V2_MAX_TOKENS = 16384
MIN_CV_V2_MAX_TOKENS = 4096
MAX_CV_V2_MAX_TOKENS = 32768

# Search planning & verification settings (V2)
DEFAULT_SEARCH_V2_MODEL = "deepseek/deepseek-v4.1-flash-1214"
DEFAULT_SEARCH_V2_MAX_TOKENS = 4096
MIN_SEARCH_V2_MAX_TOKENS = 1024
MAX_SEARCH_V2_MAX_TOKENS = 8192


class CvConfigurationError(ValueError):
    """Raised when CV extraction environment settings are invalid."""


class SearchV2ConfigurationError(ValueError):
    """Raised when V2 search planner or verifier environment settings are invalid."""


@dataclass(frozen=True)
class CvExtractionSettings:
    """Resolved, immutable CV extraction settings."""

    version: CVExtractionVersion = DEFAULT_CV_EXTRACTION_VERSION
    v2_model: str = DEFAULT_CV_V2_MODEL
    v2_max_tokens: int = DEFAULT_CV_V2_MAX_TOKENS


@dataclass(frozen=True)
class SearchV2Settings:
    """Resolved, immutable settings for V2 recruiter query planning and verification."""

    model: str = DEFAULT_SEARCH_V2_MODEL
    max_tokens: int = DEFAULT_SEARCH_V2_MAX_TOKENS


def _validate_dated_model_id(
    raw_model: str | None,
    *,
    default_model: str,
    env_name: str,
    error_cls: type[ValueError],
) -> str:
    model = (raw_model if raw_model is not None else default_model).strip()
    if not model or any(ch.isspace() for ch in model):
        raise error_cls(f"{env_name} must be a non-empty OpenRouter model identifier.")
    lowered = model.casefold()
    if lowered.endswith(":latest") or lowered.endswith("/latest") or lowered == "latest":
        raise error_cls(f"{env_name} must use a dated model ID, not a floating latest alias.")
    return model


def _validate_bounded_tokens(
    raw_tokens: str | None,
    *,
    default_tokens: int,
    min_tokens: int,
    max_tokens: int,
    env_name: str,
    error_cls: type[ValueError],
) -> int:
    if raw_tokens is None or not raw_tokens.strip():
        return default_tokens
    try:
        value = int(raw_tokens.strip())
    except ValueError as error:
        raise error_cls(f"{env_name} must be an integer.") from error
    if not min_tokens <= value <= max_tokens:
        raise error_cls(f"{env_name} must be between {min_tokens} and {max_tokens}.")
    return value


def load_cv_extraction_settings(
    env: Mapping[str, str] | None = None,
) -> CvExtractionSettings:
    """Resolve CV extraction settings from environment variables (V2 only)."""
    source = os.environ if env is None else env
    raw_version = source.get("CV_EXTRACTION_VERSION")
    version_text = (raw_version or DEFAULT_CV_EXTRACTION_VERSION).strip().casefold()

    if version_text != "v2":
        raise CvConfigurationError(
            "Unsupported CV_EXTRACTION_VERSION. Expected 'v2'."
        )

    v2_model = _validate_dated_model_id(
        source.get("CV_V2_MODEL"),
        default_model=DEFAULT_CV_V2_MODEL,
        env_name="CV_V2_MODEL",
        error_cls=CvConfigurationError,
    )
    v2_max_tokens = _validate_bounded_tokens(
        source.get("CV_V2_MAX_TOKENS"),
        default_tokens=DEFAULT_CV_V2_MAX_TOKENS,
        min_tokens=MIN_CV_V2_MAX_TOKENS,
        max_tokens=MAX_CV_V2_MAX_TOKENS,
        env_name="CV_V2_MAX_TOKENS",
        error_cls=CvConfigurationError,
    )
    return CvExtractionSettings(
        version="v2",
        v2_model=v2_model,
        v2_max_tokens=v2_max_tokens,
    )


def load_search_v2_settings(
    env: Mapping[str, str] | None = None,
) -> SearchV2Settings:
    """Resolve V2 search planner and verifier settings from environment variables."""
    source = os.environ if env is None else env
    raw_model = source.get("SEARCH_V2_MODEL")
    model = _validate_dated_model_id(
        raw_model if raw_model is not None and raw_model.strip() else None,
        default_model=DEFAULT_SEARCH_V2_MODEL,
        env_name="SEARCH_V2_MODEL",
        error_cls=SearchV2ConfigurationError,
    )
    max_tokens = _validate_bounded_tokens(
        source.get("SEARCH_V2_MAX_TOKENS"),
        default_tokens=DEFAULT_SEARCH_V2_MAX_TOKENS,
        min_tokens=MIN_SEARCH_V2_MAX_TOKENS,
        max_tokens=MAX_SEARCH_V2_MAX_TOKENS,
        env_name="SEARCH_V2_MAX_TOKENS",
        error_cls=SearchV2ConfigurationError,
    )
    return SearchV2Settings(model=model, max_tokens=max_tokens)


def openrouter_api_key() -> str:
    """Return OPENROUTER_API_KEY from environment or local .env fallback."""
    key = os.getenv("OPENROUTER_API_KEY", "").strip()
    if key:
        return key
    for dotenv_path in DOTENV_PATHS:
        if not dotenv_path.is_file():
            continue
        try:
            values = dotenv_values(dotenv_path, interpolate=False, encoding="utf-8-sig")
        except (OSError, UnicodeError):
            raise PipelineError(
                f"Cannot read {dotenv_path}. Save it as a UTF-8 text file."
            ) from None
        candidate = (values.get("OPENROUTER_API_KEY") or "").strip()
        if candidate:
            return candidate
    raise PipelineError(
        "Set OPENROUTER_API_KEY in the environment or repository .env before ingestion or search."
    )
