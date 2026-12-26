"""FastAPI entrypoint (supports both ``uvicorn app.main:app`` and ``uvicorn app.api:app``)."""

from .api import app, create_app

__all__ = ["app", "create_app"]
