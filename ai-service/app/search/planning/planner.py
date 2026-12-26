"""Single-completion V2 search planner with at most one sanitized corrective retry."""

from __future__ import annotations

import json
import logging
import time
from collections.abc import Sequence
from dataclasses import dataclass
from typing import Any

from pydantic import ValidationError

from app.core.config import SearchV2Settings, load_search_v2_settings, openrouter_api_key
from app.core.errors import PipelineError
from app.core.llm_client import openrouter_completion

from .compiler import (
    SearchPlanValidationError,
    compile_search_plan,
    compose_effective_query,
)
from .prompts import (
    SEARCH_V2_PROMPT_VERSION,
    SEARCH_V2_SCHEMA_NAME,
    build_search_v2_correction_messages,
    build_search_v2_messages,
)
from .schemas import (
    ClarificationAnswerV2,
    SearchPlanDraftV2,
    SearchPlanV2,
    search_plan_draft_v2_json_schema,
)

logger = logging.getLogger(__name__)
MAX_SANITISED_ISSUES = 8


class _DuplicateKeyError(ValueError):
    """Raised when a JSON object contains duplicate keys."""


@dataclass(frozen=True)
class SearchPlanExecutionResult:
    """Validated V2 search plan plus safe execution telemetry (never containing query prose)."""

    plan: SearchPlanV2
    model: str
    prompt_version: str
    attempts: int
    usage: dict[str, int]
    elapsed_ms: int


def build_search_v2_wire_schema() -> dict[str, Any]:
    """Return the strict JSON Schema sent to OpenRouter for V2 query planning."""
    return search_plan_draft_v2_json_schema()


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
    """Return (error_category, sanitized_summary) free of query prose or secrets."""
    if isinstance(error, _DuplicateKeyError):
        return "duplicate_json_key", "Duplicate JSON key detected."
    if isinstance(error, json.JSONDecodeError):
        return "invalid_json", "Response is not valid JSON."
    if isinstance(error, ValidationError):
        issues: list[str] = []
        for item in error.errors(include_url=False, include_input=False)[:MAX_SANITISED_ISSUES]:
            loc = _format_loc(item.get("loc", ()))
            err_type = str(item.get("type", "validation_error"))
            issues.append(f"{loc}: {err_type}")
        summary = "; ".join(issues) if issues else "schema_validation_failed"
        return "schema_validation", summary
    if isinstance(error, SearchPlanValidationError):
        # SearchPlanValidationError messages are static, PII-free compiler diagnostics.
        return "plan_validation", str(error)
    return "invalid_structure", "Root JSON value must be an object."


def _merge_usage(total: dict[str, int], step: dict[str, Any]) -> None:
    for key in ("prompt_tokens", "completion_tokens", "total_tokens"):
        value = step.get(key)
        if type(value) is int and value >= 0:
            total[key] = total.get(key, 0) + value


def prepare_search_plan_v2(
    query: str,
    *,
    settings: SearchV2Settings | None = None,
    clarifications: Sequence[ClarificationAnswerV2] = (),
    force_ready: bool = False,
) -> SearchPlanExecutionResult:
    """Interpret one recruiter query (plus optional confirmed clarifications) into a SearchPlanV2.

    Uses one dedicated OpenRouter completion per successful query (both ``ready``
    and genuine ``needs_clarification`` return in 1 call), with at most one
    sanitized corrective retry on structural/grounding validation failure.
    Hard provider errors, refusals, filtering, and length cutoffs abort immediately.
    """
    if not isinstance(query, str) or not query.strip() or len(query) > 1500:
        raise PipelineError("The search query must contain 1-1500 non-blank characters.")

    effective_query = compose_effective_query(query, clarifications)
    resolved = settings if settings is not None else load_search_v2_settings()
    openrouter_api_key()
    wire_schema = build_search_v2_wire_schema()
    started = time.monotonic()
    total_usage: dict[str, int] = {}
    messages = build_search_v2_messages(
        effective_query,
        clarifications=clarifications,
        force_ready=force_ready,
    )

    for attempt in range(1, 3):
        step_usage: dict[str, Any] = {}
        try:
            raw, finish = openrouter_completion(
                messages,
                resolved.model,
                schema=SearchPlanDraftV2,
                schema_name=SEARCH_V2_SCHEMA_NAME,
                max_tokens=resolved.max_tokens,
                json_schema=wire_schema,
                usage_out=step_usage,
            )
        except PipelineError:
            elapsed_ms = int((time.monotonic() - started) * 1000)
            logger.warning(
                "search_plan version=v2 outcome=provider_error model=%s attempt=%d elapsed_ms=%d",
                resolved.model,
                attempt,
                elapsed_ms,
            )
            raise

        _merge_usage(total_usage, step_usage)

        if finish == "length":
            elapsed_ms = int((time.monotonic() - started) * 1000)
            logger.warning(
                "search_plan version=v2 outcome=length_cutoff model=%s attempt=%d elapsed_ms=%d usage=%s",
                resolved.model,
                attempt,
                elapsed_ms,
                total_usage,
            )
            raise PipelineError("OpenRouter V2 search planning reached its output token limit.")

        try:
            parsed = _parse_strict_json_object(raw)
            draft = SearchPlanDraftV2.model_validate(parsed)
            plan = compile_search_plan(
                effective_query,
                draft,
                planner_model=resolved.model,
                clarifications=clarifications,
                force_ready=force_ready,
            )
            elapsed_ms = int((time.monotonic() - started) * 1000)
            logger.info(
                "search_plan version=v2 outcome=succeeded status=%s model=%s attempts=%d "
                "atoms=%d required_groups=%d preference_groups=%d elapsed_ms=%d usage=%s",
                plan.status,
                resolved.model,
                attempt,
                len(plan.atoms),
                len(plan.required_groups),
                len(plan.preference_groups),
                elapsed_ms,
                total_usage,
            )
            return SearchPlanExecutionResult(
                plan=plan,
                model=resolved.model,
                prompt_version=SEARCH_V2_PROMPT_VERSION,
                attempts=attempt,
                usage=total_usage,
                elapsed_ms=elapsed_ms,
            )
        except (
            _DuplicateKeyError,
            json.JSONDecodeError,
            ValidationError,
            SearchPlanValidationError,
            ValueError,
        ) as error:
            category, summary = _sanitize_validation_error(error)
            elapsed_ms = int((time.monotonic() - started) * 1000)
            logger.warning(
                "search_plan version=v2 outcome=validation_failed category=%s issues=%s "
                "model=%s attempt=%d elapsed_ms=%d",
                category,
                summary,
                resolved.model,
                attempt,
                elapsed_ms,
            )
            if attempt == 2:
                raise PipelineError(
                    f"V2 search planning failed {category} validation after correction attempt."
                ) from None
            messages = build_search_v2_correction_messages(
                effective_query,
                summary,
                clarifications=clarifications,
                force_ready=force_ready,
            )

    raise PipelineError("V2 search planning did not complete.")  # pragma: no cover
