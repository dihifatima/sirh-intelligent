"""FastAPI application factory and mounted HTTP routers."""

from __future__ import annotations

from fastapi import FastAPI
from prometheus_fastapi_instrumentator import Instrumentator

from .cv_routes import router as cv_router
from .health import router as health_router
from .search_routes import router as search_router


def create_app() -> FastAPI:
    application = FastAPI(title="SIRH CV analysis")
    application.include_router(health_router)
    application.include_router(cv_router)
    application.include_router(search_router)
    Instrumentator(
        should_group_status_codes=False,
        should_instrument_requests_inprogress=True,
        excluded_handlers=["/metrics"],
    ).instrument(application).expose(application, endpoint="/metrics", include_in_schema=False)
    return application


app = create_app()

__all__ = ["app", "create_app"]
