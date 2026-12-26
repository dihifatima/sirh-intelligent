"""Qwen3 4096-dimensional embedding client via OpenRouter."""

from __future__ import annotations

import math
import time
from collections.abc import Callable

import httpx

from .config import (
    OPENROUTER_EMBED_DIMENSION,
    OPENROUTER_EMBED_MODEL,
    OPENROUTER_EMBED_URL,
    QUERY_INSTRUCTION,
    openrouter_api_key,
)
from .errors import PipelineError
from .llm_client import REAL_HTTPX_CLIENT, get_openrouter_http_client

RETRYABLE_EMBED_STATUSES = frozenset({429, 502, 503, 504})
DEFAULT_EMBED_MAX_ATTEMPTS = 4
DEFAULT_EMBED_INITIAL_BACKOFF_S = 1.0
MAX_EMBED_BACKOFF_S = 30.0


def _retry_delay_seconds(
    response: httpx.Response | None,
    attempt: int,
    initial_backoff_s: float,
) -> float:
    if response is not None:
        retry_after = response.headers.get("Retry-After", "").strip()
        if retry_after.isdigit():
            seconds = int(retry_after)
            if seconds > 0:
                return min(float(seconds), MAX_EMBED_BACKOFF_S)
    return min(initial_backoff_s * (2**attempt), MAX_EMBED_BACKOFF_S)


def unit_vector(values) -> list[float]:
    vector = [float(v) for v in values]
    if not vector or not all(math.isfinite(v) for v in vector):
        raise PipelineError("An embedding is empty or contains non-finite values.")
    norm = math.hypot(*vector)
    if norm == 0 or not math.isfinite(norm):
        raise PipelineError("An embedding has zero or non-finite length.")
    return [v / norm for v in vector]


def embedding_model(provider: str = "openrouter") -> str:
    if provider != "openrouter":
        raise PipelineError("Embedding provider must be openrouter.")
    return OPENROUTER_EMBED_MODEL


def openrouter_embeddings(
    texts: list[str],
    *,
    max_attempts: int = DEFAULT_EMBED_MAX_ATTEMPTS,
    initial_backoff_s: float = DEFAULT_EMBED_INITIAL_BACKOFF_S,
    sleep_fn: Callable[[float], None] = time.sleep,
) -> list[list[float]]:
    """Embed one batch with bounded backoff on transient errors; restore input order."""
    key = openrouter_api_key()
    attempts = max(1, max_attempts)
    response: httpx.Response | None = None
    headers = {"Authorization": f"Bearer {key}", "Content-Type": "application/json"}
    payload = {
        "model": OPENROUTER_EMBED_MODEL,
        "input": texts,
        "encoding_format": "float",
    }

    def _run_attempts(http: httpx.Client) -> httpx.Response:
        last_response: httpx.Response | None = None
        for attempt in range(attempts):
            try:
                last_response = http.post(
                    OPENROUTER_EMBED_URL,
                    headers=headers,
                    json=payload,
                )
            except httpx.TimeoutException:
                if attempt + 1 < attempts:
                    sleep_fn(_retry_delay_seconds(None, attempt, initial_backoff_s))
                    continue
                raise PipelineError(
                    "OpenRouter embeddings timed out after retries."
                ) from None
            except httpx.RequestError:
                if attempt + 1 < attempts:
                    sleep_fn(_retry_delay_seconds(None, attempt, initial_backoff_s))
                    continue
                raise PipelineError(
                    "Cannot connect to OpenRouter embeddings. Check your internet connection."
                ) from None

            if last_response.is_success:
                return last_response
            if last_response.status_code in RETRYABLE_EMBED_STATUSES and attempt + 1 < attempts:
                sleep_fn(_retry_delay_seconds(last_response, attempt, initial_backoff_s))
                continue

            hints = {
                401: "Check OPENROUTER_API_KEY in .env.",
                402: "Check your OpenRouter credits.",
                429: "Rate limit reached; retry later.",
            }
            hint = hints.get(
                last_response.status_code,
                "Check embedding model availability and provider access.",
            )
            raise PipelineError(
                f"OpenRouter embeddings HTTP {last_response.status_code}. {hint}"
            )
        assert last_response is not None
        return last_response

    if httpx.Client is REAL_HTTPX_CLIENT:
        response = _run_attempts(get_openrouter_http_client())
    else:
        with httpx.Client(
            timeout=httpx.Timeout(180, connect=20),
            trust_env=False,
            follow_redirects=False,
        ) as http:
            response = _run_attempts(http)

    def invalid(reason: str):
        # Only locally constructed diagnostics, never provider text or CV content.
        raise PipelineError(f"OpenRouter returned invalid embeddings: {reason}.") from None

    try:
        body = response.json()
    except ValueError:
        invalid("response is not valid JSON")
    if not isinstance(body, dict) or body.get("error"):
        invalid("response envelope is missing or reports an API error")
    model = body.get("model")
    # OpenRouter may return the upstream name "Qwen/Qwen3-Embedding-8B".
    if not isinstance(model, str) or model.casefold() != OPENROUTER_EMBED_MODEL.casefold():
        invalid("returned model does not match the requested Qwen3-Embedding-8B model")
    data = body.get("data")
    if not isinstance(data, list):
        invalid("data must be a list")
    if len(data) != len(texts):
        invalid(f"expected {len(texts)} vectors, received {len(data)}")
    indexed: dict[int, list[float]] = {}
    for position, item in enumerate(data):
        if not isinstance(item, dict):
            invalid(f"item {position} must be an object")
        index, vector = item.get("index"), item.get("embedding")
        if type(index) is not int or not 0 <= index < len(texts) or index in indexed:
            invalid(f"item {position} has a missing, duplicate or out-of-range index")
        if not isinstance(vector, list):
            invalid(f"vector {index} must be a numeric list")
        if len(vector) != OPENROUTER_EMBED_DIMENSION:
            invalid(
                f"vector {index} has {len(vector)} dimensions; expected {OPENROUTER_EMBED_DIMENSION}"
            )
        if any(type(v) not in (int, float) for v in vector):
            invalid(f"vector {index} contains non-numeric values")
        try:
            indexed[index] = unit_vector(vector)
        except (ValueError, OverflowError):
            invalid(f"vector {index} has non-finite values or an invalid norm")
    return [indexed[i] for i in range(len(texts))]


def embed_texts(texts: list[str], *, provider: str = "openrouter") -> list[list[float]]:
    embedding_model(provider)
    vectors: list[list[float]] = []
    for offset in range(0, len(texts), 16):
        batch = texts[offset : offset + 16]
        vectors.extend(openrouter_embeddings(batch))
    if len({len(v) for v in vectors}) > 1:
        raise PipelineError("Embedding dimensions are inconsistent.")
    return vectors


def embed_query(query: str, *, provider: str = "openrouter") -> list[float]:
    if not query.strip() or len(query) > 1500:
        raise PipelineError("The search query must contain 1-1500 characters.")
    return embed_texts(
        [f"Instruct: {QUERY_INSTRUCTION}\nQuery: {query.strip()}"],
        provider=provider,
    )[0]
