FROM python:3.12-slim

WORKDIR /app

COPY --from=ghcr.io/astral-sh/uv:latest /uv /usr/local/bin/uv

ENV PYTHONUNBUFFERED=1
ENV UV_HTTP_TIMEOUT=120
ENV UV_HTTP_RETRIES=10
ENV UV_LINK_MODE=copy

COPY requirements.lock .

RUN --mount=type=cache,target=/root/.cache/uv \
    uv pip sync --system requirements.lock

RUN python -m pip check

COPY app ./app

EXPOSE 8000

CMD ["uvicorn", "app.main:app", "--host", "0.0.0.0", "--port", "8000"]