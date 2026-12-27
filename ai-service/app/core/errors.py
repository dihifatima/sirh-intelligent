"""Shared core exceptions for the SIRH AI service."""

from __future__ import annotations


class PipelineError(ValueError):
    """Actionable pipeline error raised without leaking CV text or secrets."""


class ProviderTransportError(PipelineError):
    """The configured model provider did not return a usable response."""
