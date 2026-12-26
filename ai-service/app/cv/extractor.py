"""V2 single-pass OpenRouter extraction with strict validation and one corrective retry."""

from __future__ import annotations

import json
import logging
import time
from dataclasses import dataclass
from pathlib import Path
from typing import Any

from pydantic import ValidationError

from app.core.config import (
    CvExtractionSettings,
    load_cv_extraction_settings,
    openrouter_api_key,
)
from app.core.errors import PipelineError
from app.core.llm_client import openrouter_completion

from .prompts import (
    CV_V2_PROMPT_VERSION,
    CV_V2_SCHEMA_NAME,
    CV_V2_SCHEMA_VERSION,
    build_v2_correction_messages,
    build_v2_extraction_messages,
)
from .schemas import ProfileDraftV2, profile_draft_v2_json_schema
from .validator import ExtractionValidationError, validate_extraction_references

logger = logging.getLogger(__name__)
MAX_SANITISED_ISSUES = 8
_STATIC_MODEL_RULES = frozenset(
    {
        "Evidence text must not be empty or whitespace-only.",
        "Education entry must contain at least one grounded field.",
        "Experience section must contain experience details.",
        "Experience details are only allowed in an experience section.",
        "Project section must contain project details.",
        "Project details are only allowed in a project section.",
        "Declared skills are only allowed in skills or summary sections.",
        "Language entries are only allowed in languages or summary sections.",
        "Education entries are only allowed in an education section.",
        "Certification entries are only allowed in education or other sections.",
    }
)


class _DuplicateKeyError(ValueError):
    """Raised when a JSON object contains duplicate keys."""


@dataclass(frozen=True)
class V2ExtractionResult:
    """Validated V2 extraction output plus safe execution telemetry."""

    draft: ProfileDraftV2
    unassigned_block_ids: list[int]
    model: str
    schema_version: str
    prompt_version: str
    attempts: int
    usage: dict[str, int]
    elapsed_ms: int


def build_v2_wire_schema() -> dict[str, Any]:
    """Return the JSON Schema sent to OpenRouter for V2 structured outputs."""
    return profile_draft_v2_json_schema()


def _parse_strict_json_object(raw: str) -> dict[str, Any]:
    """Parse JSON while rejecting duplicate keys and non-object roots."""

    def _no_duplicates(pairs: list[tuple[str, Any]]) -> dict[str, Any]:
        result: dict[str, Any] = {}
        for key, value in pairs:
            if key in result:
                raise _DuplicateKeyError(key)
            result[key] = value
        return result

    parsed = json.loads(raw, object_pairs_hook=_no_duplicates)
    if not isinstance(parsed, dict):
        raise ValueError("root_not_object")
    return parsed


def _format_loc(loc: tuple[Any, ...]) -> str:
    parts: list[str] = []
    for item in loc:
        if isinstance(item, int):
            if parts:
                parts[-1] = f"{parts[-1]}[{item}]"
            else:
                parts.append(f"[{item}]")
        else:
            parts.append(str(item))
    return ".".join(parts) if parts else "root"


def _sanitize_validation_error(error: Exception) -> tuple[str, str]:
    """Return (error_category, sanitized_summary) free of CV text or model values."""
    if isinstance(error, _DuplicateKeyError):
        return "duplicate_json_key", "Duplicate JSON key detected."
    if isinstance(error, json.JSONDecodeError):
        return "invalid_json", "Response is not valid JSON."
    if isinstance(error, ValidationError):
        issues: list[str] = []
        for item in error.errors(include_url=False, include_input=False)[:MAX_SANITISED_ISSUES]:
            loc = _format_loc(item.get("loc", ()))
            err_type = str(item.get("type", "validation_error"))
            if err_type == "value_error":
                msg = str(item.get("msg", "")).removeprefix("Value error, ").strip()
                if msg in _STATIC_MODEL_RULES:
                    issues.append(f"{loc}: {msg}")
                    continue
            issues.append(f"{loc}: {err_type}")
        summary = "; ".join(issues) if issues else "schema_validation_failed"
        return "schema_validation", summary
    if isinstance(error, ExtractionValidationError):
        # ExtractionValidationError messages contain only field paths and block IDs.
        return "source_validation", str(error)
    return "invalid_structure", "Root JSON value must be an object."


def _merge_usage(total: dict[str, int], step: dict[str, Any]) -> None:
    for key in ("prompt_tokens", "completion_tokens", "total_tokens"):
        value = step.get(key)
        if type(value) is int and value >= 0:
            total[key] = total.get(key, 0) + value


def extract_v2_draft(
    blocks: list[dict[str, Any]],
    folder: Path | None = None,
    *,
    settings: CvExtractionSettings | None = None,
) -> V2ExtractionResult:
    """Run V2 structured CV extraction with Step 01 validation and at most one correction.

    Hard transport/provider failures (timeouts, HTTP errors, refusals,
    ``finish_reason == 'length'``, malformed envelopes) abort immediately without
    retrying or falling back to V1.
    """
    resolved = settings if settings is not None else load_cv_extraction_settings()
    if resolved.version != "v2":
        raise PipelineError("V2 extraction was invoked without CV_EXTRACTION_VERSION=v2.")
    if not blocks:
        raise PipelineError("Cannot run V2 extraction on an empty block list.")

    openrouter_api_key()
    wire_schema = build_v2_wire_schema()
    started = time.monotonic()
    total_usage: dict[str, int] = {}
    messages = build_v2_extraction_messages(blocks)

    for attempt in range(1, 3):
        step_usage: dict[str, Any] = {}
        try:
            raw, finish = openrouter_completion(
                messages,
                resolved.v2_model,
                schema=ProfileDraftV2,
                schema_name=CV_V2_SCHEMA_NAME,
                max_tokens=resolved.v2_max_tokens,
                json_schema=wire_schema,
                usage_out=step_usage,
            )
        except PipelineError:
            elapsed_ms = int((time.monotonic() - started) * 1000)
            logger.warning(
                "cv_extraction version=v2 outcome=provider_error model=%s attempt=%d blocks=%d elapsed_ms=%d",
                resolved.v2_model,
                attempt,
                len(blocks),
                elapsed_ms,
            )
            raise

        _merge_usage(total_usage, step_usage)
        if folder is not None:
            (folder / f"openrouter-v2-response-{attempt}.json").write_text(raw, encoding="utf-8")

        if finish == "length":
            elapsed_ms = int((time.monotonic() - started) * 1000)
            logger.warning(
                "cv_extraction version=v2 outcome=length_cutoff model=%s attempt=%d blocks=%d elapsed_ms=%d usage=%s",
                resolved.v2_model,
                attempt,
                len(blocks),
                elapsed_ms,
                total_usage,
            )
            raise PipelineError("OpenRouter V2 extraction reached its output token limit.")

        try:
            parsed = _parse_strict_json_object(raw)
            draft = ProfileDraftV2.model_validate(parsed)
            unassigned = validate_extraction_references(draft, blocks)
            elapsed_ms = int((time.monotonic() - started) * 1000)
            logger.info(
                "cv_extraction version=v2 outcome=succeeded model=%s attempts=%d blocks=%d sections=%d unassigned=%d elapsed_ms=%d usage=%s",
                resolved.v2_model,
                attempt,
                len(blocks),
                len(draft.sections),
                len(unassigned),
                elapsed_ms,
                total_usage,
            )
            return V2ExtractionResult(
                draft=draft,
                unassigned_block_ids=unassigned,
                model=resolved.v2_model,
                schema_version=CV_V2_SCHEMA_VERSION,
                prompt_version=CV_V2_PROMPT_VERSION,
                attempts=attempt,
                usage=total_usage,
                elapsed_ms=elapsed_ms,
            )
        except (
            _DuplicateKeyError,
            json.JSONDecodeError,
            ValidationError,
            ExtractionValidationError,
            ValueError,
        ) as error:
            category, summary = _sanitize_validation_error(error)
            elapsed_ms = int((time.monotonic() - started) * 1000)
            logger.warning(
                "cv_extraction version=v2 outcome=validation_failed category=%s issues=%s model=%s attempt=%d blocks=%d elapsed_ms=%d",
                category,
                summary,
                resolved.v2_model,
                attempt,
                len(blocks),
                elapsed_ms,
            )
            if attempt == 2:
                raise PipelineError(
                    f"V2 CV extraction failed {category} validation after correction attempt."
                ) from None
            messages = build_v2_correction_messages(blocks, summary)

    raise AssertionError("unreachable")
