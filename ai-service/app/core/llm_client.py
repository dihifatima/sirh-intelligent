"""Shared OpenRouter chat-completions client and JSON file helper."""

from __future__ import annotations

import json
from pathlib import Path
from typing import Any

import httpx
from pydantic import BaseModel

from .config import OPENROUTER_URL, openrouter_api_key
from .errors import PipelineError


def write_json(path: Path, value: Any) -> None:
    path.write_text(json.dumps(value, ensure_ascii=False, indent=2), encoding="utf-8")


def openrouter_completion(
    messages: list[dict],
    model: str,
    *,
    schema: type[BaseModel] | None = None,
    schema_name: str = "structured_output",
    max_tokens: int = 4096,
    json_schema: dict | None = None,
    usage_out: dict | None = None,
) -> tuple[str, str]:
    """Send structured-output messages to the configured OpenRouter model."""
    key = openrouter_api_key()
    if not model.strip():
        raise PipelineError("The OpenRouter model ID must not be empty.")
    if json_schema is None and schema is None:
        raise PipelineError("A Pydantic schema or json_schema must be supplied.")
    resolved_schema = json_schema if json_schema is not None else schema.model_json_schema()  # type: ignore[union-attr]
    payload = {
        "model": model,
        "messages": messages,
        "stream": False,
        "temperature": 0,
        "max_tokens": max_tokens,
        "reasoning": {"enabled": False},
        "response_format": {
            "type": "json_schema",
            "json_schema": {
                "name": schema_name,
                "strict": True,
                "schema": resolved_schema,
            },
        },
        "provider": {"require_parameters": True},
    }
    try:
        with httpx.Client(
            timeout=httpx.Timeout(180, connect=20),
            trust_env=False,
            follow_redirects=False,
        ) as http:
            response = http.post(
                OPENROUTER_URL,
                headers={"Authorization": f"Bearer {key}", "Content-Type": "application/json"},
                json=payload,
            )
    except httpx.TimeoutException:
        raise PipelineError(
            "OpenRouter timed out. No automatic network retry was made; try again later."
        ) from None
    except httpx.RequestError:
        raise PipelineError(
            "Cannot connect to OpenRouter. Check your internet connection and retry."
        ) from None

    if not response.is_success:
        # Do not echo the provider's body: it may contain request text or secrets.
        hints = {
            400: "Check the model ID and its structured-output support.",
            401: "Check OPENROUTER_API_KEY.",
            402: "Check your OpenRouter credits.",
            403: "Check your API key permissions and provider access.",
            404: "Check the model ID and availability of schema-capable providers.",
            429: "Rate limit reached; retry later.",
        }
        hint = hints.get(
            response.status_code,
            "The service could not complete the request; retry later.",
        )
        raise PipelineError(f"OpenRouter HTTP {response.status_code}. {hint}")

    try:
        body = response.json()
        if not isinstance(body, dict) or body.get("error"):
            raise ValueError("Invalid envelope")
        choice = body["choices"][0]
        message = choice["message"]
        if message.get("refusal") or choice.get("finish_reason") == "content_filter":
            raise PipelineError("OpenRouter declined this extraction request.")
        raw = message["content"]
        finish = choice.get("finish_reason", "stop")
        if not isinstance(raw, str) or not raw.strip():
            raise ValueError("No text content")
        if usage_out is not None and isinstance(body.get("usage"), dict):
            for metric in ("prompt_tokens", "completion_tokens", "total_tokens"):
                count = body["usage"].get(metric)
                if type(count) is int and count >= 0:
                    usage_out[metric] = count
    except (ValueError, KeyError, IndexError, TypeError, AttributeError) as error:
        if isinstance(error, PipelineError):
            raise
        raise PipelineError(
            "OpenRouter returned an invalid response or no extraction text."
        ) from None
    return raw, finish
