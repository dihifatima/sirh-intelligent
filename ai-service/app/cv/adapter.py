"""Pure adapter projecting validated V2 CV drafts onto the legacy profile contract."""

from __future__ import annotations

import re
from collections import Counter
from collections.abc import Iterator
from dataclasses import dataclass
from pathlib import Path
from typing import Any

from app.core.config import CvExtractionSettings
from app.core.llm_client import write_json
from app.normalization.models import NormalizedProfileV1

from .extractor import V2ExtractionResult, extract_v2_draft
from .normalizer import normalize_profile_v2
from .schemas import ProfileDraftV2
from .validator import validate_extraction_references

_CLAUSE_SPLIT_RE = re.compile(r"[\n;.|()—–]+")

_EXPLICIT_RESIDENCE_RE = re.compile(
    r"\b(?:"
    r"r[ée]sid(?:e|ant|ente?)\s+(?:[àa]|en|au|aux)"
    r"|domicili[ée]e?\s+(?:[àa]|en|au|aux)"
    r"|habit(?:e|ant)\s+(?:[àa]|en|au|aux)"
    r"|bas[ée]e?\s+(?:[àa]|en|au|aux)"
    r"|situ[ée]e?\s+(?:[àa]|en|au|aux)"
    r"|currently\s+(?:based|living|located|residing)\s+in"
    r"|currently\s+in"
    r"|(?:based|located|living|residing)\s+in"
    r"|(?:r[ée]sidence\s+actuelle|current\s+residence)\s*:"
    r"|(?:adresse|address|ville|city|localisation|location)\s*:"
    r")\s*([^,;\n.|()—–]+)",
    re.I,
)

_DISQUALIFYING_CONTEXT_RE = re.compile(
    r"\b(?:"
    r"originaire|n[ée]e?\s+[àa]|originally\s+from|born\s+in|native\s+of"
    r"|nationalit[ée]|nationality"
    r"|mobilit[ée]|relocat\w*|souhaite\w*|disponible\s+pour\s+d[ée]m[ée]nager"
    r"|target|desired|poste\s+[àa]|vis[ée]e?"
    r"|[ée]cole|universit[ée]|facult[ée]|institut|school|university|college"
    r"|entreprise|soci[ée]t[ée]|company|employer|stage|internship|projet|project"
    r"|bureau|office|lieu\s+de\s+travail|work\s+location|travaille|working"
    r")\b",
    re.I,
)

_MULTI_CITY_SPLIT_RE = re.compile(r"\s*(?:/|\bou\b|\bor\b|\bet\b|\band\b|&)\s*", re.I)


@dataclass(frozen=True)
class V2AnalysisResult:
    """Combined internal V2 extraction result, normalized facts, and legacy profile."""

    profile: dict[str, Any]
    extraction: V2ExtractionResult
    normalized: NormalizedProfileV1


def _normalize_place(text: str) -> str:
    return re.sub(r"\s+", " ", text.strip()).casefold()


def _mentions_city(text: str, city: str) -> bool:
    escaped = re.escape(city.strip())
    return re.search(rf"(?<!\w){escaped}(?!\w)", text, re.I) is not None


def _extract_residence_targets(text: str) -> list[str]:
    """Extract conservative current-residence target phrases from a single block."""
    targets: list[str] = []
    text = re.sub(
        r"\s+(?:et|and|mais|but)\s+(?=(?:travaille|works?|working|(?:le\s+)?poste|(?:the\s+)?job)\b)",
        "; ", text, flags=re.I,
    )
    for clause in _CLAUSE_SPLIT_RE.split(text):
        stripped = clause.strip()
        if not stripped:
            continue
        for match in _EXPLICIT_RESIDENCE_RE.finditer(stripped):
            prefix = stripped[: match.start()]
            # Check only the sub-clause immediately preceding the residence phrase
            # (after the last comma) so "Originaire de Rabat, réside à Marrakech"
            # keeps "réside à Marrakech" while rejecting "École basée à Rabat".
            local_prefix = prefix.rsplit(",", 1)[-1]
            target = match.group(1).strip()
            if not target:
                continue
            if _DISQUALIFYING_CONTEXT_RE.search(local_prefix) or _DISQUALIFYING_CONTEXT_RE.search(target):
                continue
            targets.append(target)
    return targets


def _split_target_candidates(target: str) -> list[str]:
    parts = [part.strip() for part in _MULTI_CITY_SPLIT_RE.split(target) if part.strip()]
    return parts if parts else [target.strip()]


def resolve_current_residence_city(
    draft: ProfileDraftV2,
    blocks: list[dict[str, Any]],
) -> str | None:
    """Conservatively project ``residence_city`` to legacy ``profile.location``.

    Returns the verbatim city only when:
    1. ``draft.residence_city`` exists and points to an identity or summary block.
    2. An explicit current-residence phrase in that cited block directly names the
       city without disqualifying origin/school/employer/relocation context.
    3. No conflicting current-residence city appears in any identity/summary block.

    Returns ``None`` for ambiguous, implicit, or conflicting cases.
    """
    if draft.residence_city is None:
        return None

    lookup = {block["id"]: block["text"] for block in blocks}
    identity_and_summary = set(draft.identity_block_ids) | {
        block_id
        for section in draft.sections
        if section.kind == "summary"
        for block_id in section.block_ids
    }

    cited_block_id = draft.residence_city.block_id
    if cited_block_id not in identity_and_summary or cited_block_id not in lookup:
        return None

    city = draft.residence_city.text.strip()
    if not city:
        return None

    cited_targets = _extract_residence_targets(lookup[cited_block_id])
    if not any(_mentions_city(target, city) for target in cited_targets):
        return None

    # Check every identity/summary block for conflicting current-residence cities.
    all_targets: list[str] = []
    for block_id in sorted(identity_and_summary):
        if block_id in lookup:
            all_targets.extend(_extract_residence_targets(lookup[block_id]))

    normalized_city = _normalize_place(city)
    for target in all_targets:
        parts = _split_target_candidates(target)
        if len(parts) > 1:
            # Phrases like "Marrakech / Casablanca" or "Marrakech et Rabat" are conflicting.
            distinct_parts = {_normalize_place(part) for part in parts}
            if len(distinct_parts) > 1:
                return None
        if not _mentions_city(target, city) and _normalize_place(target) != normalized_city:
            return None

    return draft.residence_city.text


def _evidence_spans(value: Any) -> Iterator[tuple[int, str]]:
    if isinstance(value, dict):
        if "block_id" in value and "text" in value:
            yield value["block_id"], value["text"]
        else:
            for child in value.values():
                yield from _evidence_spans(child)
    elif isinstance(value, list):
        for child in value:
            yield from _evidence_spans(child)


def adapt_v2_to_legacy_profile(
    extraction: V2ExtractionResult,
    blocks: list[dict[str, Any]],
    *,
    include_extraction_v2: bool = True,
) -> dict[str, Any]:
    """Convert a validated V2 extraction result into a V1-compatible profile dict.

    Reconstructs section text, sorted page numbers, warnings, and a single
    trailing ``other`` section for unassigned blocks directly from the original
    Docling blocks without calling the V1 LLM, while supporting sections that
    share a merged Docling block.
    """
    draft = extraction.draft
    unassigned = validate_extraction_references(draft, blocks)

    lookup = {block["id"]: block for block in blocks}
    warnings: list[str] = []
    profile: dict[str, Any] = {
        "name": draft.name.text if draft.name is not None else None,
        "email": draft.email.text if draft.email is not None else None,
        "phone": draft.phone.text if draft.phone is not None else None,
        "identity_block_ids": sorted(set(draft.identity_block_ids)),
        "sections": [],
    }
    owners = Counter(block_id for section in draft.sections for block_id in section.block_ids)
    for section in draft.sections:
        source = [lookup[block_id] for block_id in sorted(section.block_ids)]
        shared_spans = {str(block["id"]): [] for block in source if owners[block["id"]] > 1}
        if shared_spans:
            for block_id, quote in _evidence_spans(section.model_dump()):
                if str(block_id) in shared_spans and quote not in shared_spans[str(block_id)]:
                    shared_spans[str(block_id)].append(quote)
            for block_id, spans in shared_spans.items():
                spans.sort(key=lookup[int(block_id)]["text"].index)
        profile["sections"].append(
            {
                "kind": section.kind,
                "block_ids": [block["id"] for block in source],
                "text": "\n".join(
                    part
                    for block in source
                    for part in shared_spans.get(str(block["id"]), [block["text"]])
                ),
                "pages": sorted({page for block in source for page in block.get("pages", [])}),
                **({"shared_block_spans": shared_spans} if shared_spans else {}),
            }
        )
    if unassigned:
        warnings.append(f"{len(unassigned)} unclassified blocks preserved as other; not embedded.")
        profile["sections"].append(
            {
                "kind": "other",
                "block_ids": unassigned,
                "text": "\n".join(lookup[block_id]["text"] for block_id in unassigned),
                "pages": sorted(
                    {page for block_id in unassigned for page in lookup[block_id].get("pages", [])}
                ),
            }
        )
    profile["warnings"] = warnings

    # Preserve legacy scalar location contract conservatively (None if unconfirmed).
    approved_location = resolve_current_residence_city(draft, blocks)
    profile["location"] = approved_location

    if include_extraction_v2:
        normalized = normalize_profile_v2(
            draft,
            blocks=blocks,
            approved_location=approved_location,
        )
        profile["extraction_v2"] = {
            "schema_version": extraction.schema_version,
            "model": extraction.model,
            "draft": draft.model_dump(),
            "normalized": normalized.model_dump(mode="json"),
        }

    return profile


def re_normalize_stored_draft(
    draft_or_data: ProfileDraftV2 | dict[str, Any],
    *,
    blocks: list[dict[str, Any]],
) -> NormalizedProfileV1:
    """Re-validate and deterministically re-normalize a stored V2 draft offline."""
    draft = (
        draft_or_data
        if isinstance(draft_or_data, ProfileDraftV2)
        else ProfileDraftV2.model_validate(draft_or_data)
    )
    validate_extraction_references(draft, blocks)
    approved_location = resolve_current_residence_city(draft, blocks)
    return normalize_profile_v2(draft, blocks=blocks, approved_location=approved_location)


def extract_profile_v2(
    blocks: list[dict[str, Any]],
    folder: Path | None = None,
    *,
    settings: CvExtractionSettings | None = None,
) -> V2AnalysisResult:
    """Run V2 extraction, validate references, normalize deterministically, and adapt."""
    extraction = extract_v2_draft(blocks, folder, settings=settings)
    profile = adapt_v2_to_legacy_profile(extraction, blocks, include_extraction_v2=True)
    normalized = NormalizedProfileV1.model_validate(profile["extraction_v2"]["normalized"])
    if folder is not None:
        write_json(folder / "profile.json", profile)
    return V2AnalysisResult(profile=profile, extraction=extraction, normalized=normalized)
