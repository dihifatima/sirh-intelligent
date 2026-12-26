"""Server-controlled V9 capability registry and Step 03 canonicalization bridge.

The LLM draft never selects SQL tables, columns, joins, weights, or operators.
This module maps validated logical criteria to their authoritative V9 schema
targets while reusing Step 03 canonicalizers directly so CV ingestion and
search plans always agree on keys.
"""

from __future__ import annotations

import re
from dataclasses import dataclass

from app.normalization.aliases import (
    CITY_ALIASES,
    COUNTRY_ALIASES,
    LANGUAGE_ALIASES,
    SKILL_ALIASES,
    normalize_certification_label,
    normalize_city_name,
    normalize_country_name,
    normalize_education_label,
    normalize_language_name,
    normalize_language_proficiency,
    normalize_skill_name,
    normalize_title_and_signals,
)
from app.normalization.models import CefrLevel, EvidenceRef

CEFR_ORDER: tuple[CefrLevel, ...] = ("A1", "A2", "B1", "B2", "C1", "C2")
CEFR_INDEX: dict[CefrLevel, int] = {level: idx for idx, level in enumerate(CEFR_ORDER)}

ALL_PRACTICAL_SKILL_CONTEXTS: tuple[str, ...] = (
    "employment",
    "internship",
    "apprenticeship",
    "freelance",
    "unknown_experience",
    "project",
)
ALL_DECLARED_OR_PRACTICAL_SKILL_CONTEXTS: tuple[str, ...] = (
    "declared_skill",
    *ALL_PRACTICAL_SKILL_CONTEXTS,
)
ALL_PROJECT_CATEGORIES: tuple[str, ...] = (
    "academic",
    "personal",
    "open_source",
    "professional",
    "unknown",
)


@dataclass(frozen=True)
class CapabilitySpec:
    """Authoritative V9 schema metadata for one logical criterion kind."""

    kind: str
    v9_target: str
    v9_columns: tuple[str, ...]
    safeguard: str


V9_CAPABILITY_REGISTRY: dict[str, CapabilitySpec] = {
    "residence": CapabilitySpec(
        kind="residence",
        v9_target="cv_residences",
        v9_columns=("city_key", "country_key"),
        safeguard="Approved current residence only; never workplace, university, or origin.",
    ),
    "role": CapabilitySpec(
        kind="role",
        v9_target="cv_roles",
        v9_columns=("origin", "role_key", "normalized_text", "role_family", "assertion_level"),
        safeguard=(
            "Declared titles stay distinct from retrieval_signal_only signals; "
            "practical capability still requires activity evidence."
        ),
    ),
    "skill": CapabilitySpec(
        kind="skill",
        v9_target="cv_skill_occurrences",
        v9_columns=("canonical_key", "context", "activity_id", "activity_kind", "needs_review"),
        safeguard=(
            "Preserves declared_skill vs practical/project/employment contexts; "
            "needs_review rows remain unresolved evidence."
        ),
    ),
    "experience_duration": CapabilitySpec(
        kind="experience_duration",
        v9_target="cv_activities",
        v9_columns=(
            "activity_id",
            "activity_kind",
            "relationship",
            "project_category",
            "date_range_status",
            "start_earliest_day",
            "start_latest_day",
            "end_state",
            "end_earliest_day",
            "end_latest_day",
        ),
        safeguard=(
            "Linked to cv_skill_occurrences via (candidate_id, activity_id, activity_kind) "
            "when subject-scoped; keeps relationships separate and preserves associated-window limits."
        ),
    ),
    "language": CapabilitySpec(
        kind="language",
        v9_target="cv_languages",
        v9_columns=("language_code", "cefr_level", "descriptive_level", "has_conflict"),
        safeguard=(
            "Explicit CEFR ordering (A1..C2) stays separate from descriptive wording "
            "such as Courant; conflicting rows remain flagged."
        ),
    ),
    "education": CapabilitySpec(
        kind="education",
        v9_target="cv_education",
        v9_columns=("qualification_label", "institution_text", "dates_raw"),
        safeguard="Preserves explicit qualification text without inventing degree equivalence.",
    ),
    "certification": CapabilitySpec(
        kind="certification",
        v9_target="cv_certifications",
        v9_columns=("label", "issuer_text", "date_raw"),
        safeguard="Requires explicit certification credential; never inferred from skills.",
    ),
    "semantic_capability": CapabilitySpec(
        kind="semantic_capability",
        v9_target="cv_passages",
        v9_columns=("section", "text", "embedding"),
        safeguard="Source-grounded activity wording for passage retrieval and verification.",
    ),
}

_TRAILING_VERSION_RE = re.compile(
    r"^(?P<base>.+?)\s+(?P<version>\d+(?:\.\d+){0,2})(?:\+)?$"
)
_DUMMY_EVIDENCE_REF = EvidenceRef(json_pointer="/query", block_id=1)


def split_skill_and_version(raw_subject: str) -> tuple[str, str | None]:
    """Separate an explicit trailing version token (e.g. 'Java 21', '.NET 8') safely.

    Protected tokens already present in ``SKILL_ALIASES`` (such as ``HTML5`` or ``CSS3``)
    are kept intact without splitting.
    """
    cleaned = re.sub(r"\s+", " ", raw_subject.strip())
    if cleaned.casefold() in SKILL_ALIASES:
        return cleaned, None
    match = _TRAILING_VERSION_RE.match(cleaned)
    if match:
        base = match.group("base").strip()
        version = match.group("version").strip()
        if base.casefold() in SKILL_ALIASES:
            return base, version
    return cleaned, None


def canonicalize_skill(raw_subject: str, explicit_version: str | None = None) -> tuple[str, str, bool, str | None]:
    """Canonicalize a skill using Step 03's exact dictionary while preserving version constraints."""
    base_name, detected_version = split_skill_and_version(raw_subject)
    canonical_key, display_name, known_alias = normalize_skill_name(base_name)
    version = explicit_version.strip() if explicit_version and explicit_version.strip() else detected_version
    return canonical_key, display_name, known_alias, version


def canonicalize_location(raw_place: str) -> tuple[str | None, str | None, str | None, str | None]:
    """Return ``(city_key, city_display, country_key, country_display)`` reusing Step 03 maps."""
    cleaned = re.sub(r"\s+", " ", raw_place.strip())
    city_key, city_display = normalize_city_name(cleaned)
    if not city_key.startswith("raw:"):
        return city_key, city_display, None, None
    country_key, country_display = normalize_country_name(cleaned)
    if not country_key.startswith("raw:"):
        return None, None, country_key, country_display
    # Unknown city preserved as raw:<folded> matching Step 03 cv_residences behavior.
    return city_key, city_display, None, None


def canonicalize_language(
    raw_language: str,
    raw_level: str | None,
    comparison: str | None,
) -> tuple[str, str, bool, CefrLevel | None, str | None, list[CefrLevel], str | None]:
    """Canonicalize language name and explicit CEFR/descriptive proficiency using Step 03."""
    code, display_name, known_code = normalize_language_name(raw_language)
    cefr_level, descriptive_level = normalize_language_proficiency(raw_level)
    ordered_allowed: list[CefrLevel] = []
    resolved_comparison: str | None = None
    if cefr_level is not None:
        resolved_comparison = "eq" if comparison == "eq" else "gte"
        idx = CEFR_INDEX[cefr_level]
        if resolved_comparison == "gte":
            ordered_allowed = list(CEFR_ORDER[idx:])
        else:
            ordered_allowed = [cefr_level]
    return (
        code,
        display_name,
        known_code,
        cefr_level,
        resolved_comparison,
        ordered_allowed,
        descriptive_level,
    )


def canonicalize_role(raw_role: str) -> tuple[str, str | None, list[str]]:
    """Reuse Step 03 title normalization and rule-backed retrieval signals."""
    cleaned, role_family, signals = normalize_title_and_signals(raw_role, _DUMMY_EVIDENCE_REF)
    return cleaned, role_family, [signal.signal for signal in signals]


def canonicalize_education(raw_qualification: str) -> str:
    """Reuse Step 03 education label normalization without degree equivalence."""
    return normalize_education_label(raw_qualification) or raw_qualification.strip()


def canonicalize_certification(raw_certification: str) -> str:
    """Reuse Step 03 certification label normalization."""
    return normalize_certification_label(raw_certification)


__all__ = [
    "ALL_DECLARED_OR_PRACTICAL_SKILL_CONTEXTS",
    "ALL_PRACTICAL_SKILL_CONTEXTS",
    "ALL_PROJECT_CATEGORIES",
    "CEFR_INDEX",
    "CEFR_ORDER",
    "CITY_ALIASES",
    "COUNTRY_ALIASES",
    "LANGUAGE_ALIASES",
    "SKILL_ALIASES",
    "V9_CAPABILITY_REGISTRY",
    "CapabilitySpec",
    "canonicalize_certification",
    "canonicalize_education",
    "canonicalize_language",
    "canonicalize_location",
    "canonicalize_role",
    "canonicalize_skill",
    "split_skill_and_version",
]
