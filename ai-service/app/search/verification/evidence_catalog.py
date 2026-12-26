"""Isolated per-candidate evidence catalog, provenance resolver, and PII sanitizer for STEP 08.

Builds a deterministic, candidate-local evidence index from saved ``cv_analyses``
(``profile`` + ``blocks``). Never shares evidence across candidates, never exposes
email/phone/contact identifiers to DeepSeek or citations, and tracks payload
truncation explicitly so omitted evidence never becomes a negative full-CV verdict.
"""

from __future__ import annotations

import re
from dataclasses import dataclass, field
from typing import Any

from app.cv.adapter import resolve_current_residence_city
from app.cv.normalizer import resolve_draft_pointer
from app.cv.schemas import ProfileDraftV2
from app.normalization.models import NormalizedProfileV1
from app.search.planning.schemas import PlanAtomV2, SearchPlanV2

from .schemas import EvidenceReferenceV2, SemanticPassageHintV2

_EMAIL_RE = re.compile(r"[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}")
_PHONE_RE = re.compile(r"(?:\+?\d[\d\s().-]{7,}\d)")
_URL_PROFILE_RE = re.compile(r"https?://\S+", re.I)
_ADDRESS_PREFIX_RE = re.compile(
    r"\b(?:rue|avenue|av\.|boulevard|bd\.|quartier|lot\.?|imm\.?|appt?\.?|n°\s*\d+|\d{1,4}\s+(?:rue|av|bd|street|road|ave))\b",
    re.I,
)
_CLAUSE_SPLIT_RE = re.compile(r"[\n;|—–]+")


@dataclass(frozen=True)
class CatalogSegment:
    """One server-owned evidence unit addressable by ``evidence_id``."""

    evidence_id: str
    section: str
    section_index: int | None
    activity_id: str | None
    activity_kind: str | None
    relationship: str | None
    project_category: str | None
    block_ids: list[int]
    pages: list[int]
    raw_text: str
    llm_safe_text: str


@dataclass
class CandidateEvidenceCatalog:
    """Complete, strictly isolated local evidence index for a single candidate."""

    candidate_id: int
    profile: dict[str, Any]
    blocks_by_id: dict[int, dict[str, Any]]
    draft: ProfileDraftV2 | None
    draft_dict: dict[str, Any] | None
    normalized: NormalizedProfileV1 | None
    approved_location: str | None
    facts_reliable: bool
    facts_missing: bool
    segments: dict[str, CatalogSegment] = field(default_factory=dict)
    section_index_to_evidence_id: dict[int, str] = field(default_factory=dict)
    activity_id_to_evidence_id: dict[str, str] = field(default_factory=dict)
    private_markers: list[str] = field(default_factory=list)

    def has_any_evidence(self) -> bool:
        return bool(self.segments) or bool(self.blocks_by_id)

    def has_narrative_activity_sections(self) -> bool:
        return any(
            seg.section in ("experience", "project") and seg.llm_safe_text.strip()
            for seg in self.segments.values()
        )

    def has_any_text_sections(self) -> bool:
        return any(seg.llm_safe_text.strip() for seg in self.segments.values())

    def pages_for_blocks(self, block_ids: list[int]) -> list[int]:
        pages: set[int] = set()
        for bid in block_ids:
            block = self.blocks_by_id.get(bid)
            if block and isinstance(block.get("pages"), list):
                for page in block["pages"]:
                    if type(page) is int and page >= 1:
                        pages.add(page)
        return sorted(pages)

    def resolve_draft_fact_text(self, json_pointer: str) -> str | None:
        if not self.draft_dict:
            return None
        try:
            target = resolve_draft_pointer(self.draft_dict, json_pointer)
        except (ValueError, KeyError, IndexError, TypeError):
            return None
        if isinstance(target, dict) and isinstance(target.get("text"), str):
            return target["text"]
        return None

    def build_evidence_ref(
        self,
        *,
        block_id: int | None = None,
        json_pointer: str | None = None,
        activity_id: str | None = None,
        section_index: int | None = None,
        fallback_section: str = "other",
        quote: str | None = None,
    ) -> EvidenceReferenceV2 | None:
        """Build a server-grounded EvidenceReferenceV2 sanitized of unrelated PII."""
        seg: CatalogSegment | None = None
        if activity_id and activity_id in self.activity_id_to_evidence_id:
            seg = self.segments.get(self.activity_id_to_evidence_id[activity_id])
        elif section_index is not None and section_index in self.section_index_to_evidence_id:
            seg = self.segments.get(self.section_index_to_evidence_id[section_index])
        elif block_id is not None:
            for candidate_seg in self.segments.values():
                if block_id in candidate_seg.block_ids:
                    seg = candidate_seg
                    break

        resolved_quote = quote
        if not resolved_quote and json_pointer:
            resolved_quote = self.resolve_draft_fact_text(json_pointer)
        if not resolved_quote and block_id is not None and block_id in self.blocks_by_id:
            resolved_quote = sanitize_contact_text(
                str(self.blocks_by_id[block_id].get("text", "")),
                self.private_markers,
            )
        if not resolved_quote and seg is not None:
            resolved_quote = seg.llm_safe_text[:240].strip()

        if not resolved_quote or not resolved_quote.strip():
            return None

        clean_quote = strip_private_markers_from_quote(resolved_quote.strip(), self.private_markers)
        if not clean_quote:
            return None

        block_ids = [block_id] if block_id is not None else (list(seg.block_ids) if seg else [])
        pages = self.pages_for_blocks(block_ids) if block_ids else (list(seg.pages) if seg else [])
        evidence_id = (
            seg.evidence_id
            if seg is not None
            else (f"i{block_id}" if block_id is not None else f"b_{fallback_section}")
        )
        section_name = seg.section if seg is not None else fallback_section
        return EvidenceReferenceV2(
            evidence_id=evidence_id,
            section=section_name,
            activity_id=activity_id or (seg.activity_id if seg else None),
            activity_kind=(
                seg.activity_kind
                if seg and seg.activity_kind in ("experience", "project")
                else None
            ),
            relationship=seg.relationship if seg else None,
            block_ids=block_ids,
            pages=pages,
            draft_pointer=json_pointer,
            quote=clean_quote,
        )


def _collect_private_markers(profile: dict[str, Any]) -> list[str]:
    """Collect explicit PII contact fields (email, phone, name) so they never leak."""
    markers: list[str] = []
    for key in ("email", "phone"):
        val = profile.get(key)
        if isinstance(val, str) and val.strip():
            markers.append(val.strip())
    extraction_v2 = profile.get("extraction_v2")
    if isinstance(extraction_v2, dict) and isinstance(extraction_v2.get("draft"), dict):
        draft = extraction_v2["draft"]
        for key in ("email", "phone"):
            fact = draft.get(key)
            if isinstance(fact, dict) and isinstance(fact.get("text"), str) and fact["text"].strip():
                if fact["text"].strip() not in markers:
                    markers.append(fact["text"].strip())
    return markers


def _is_sensitive_clause(clause: str, private_markers: list[str]) -> bool:
    if not clause.strip():
        return True
    for marker in private_markers:
        if marker and marker.casefold() in clause.casefold():
            return True
    if _EMAIL_RE.search(clause) or _PHONE_RE.search(clause):
        return True
    return False


def sanitize_contact_text(text: str, private_markers: list[str]) -> str:
    """Remove contact lines/clauses while keeping literal original substrings for safe clauses."""
    if not text:
        return ""
    safe_lines: list[str] = []
    for raw_line in text.splitlines():
        if not raw_line.strip():
            continue
        if not _is_sensitive_clause(raw_line, private_markers) and not _URL_PROFILE_RE.search(raw_line):
            safe_lines.append(raw_line)
            continue
        # Preserve non-sensitive sub-clauses literally (preserving exact offsets/substrings).
        safe_parts: list[str] = []
        for part in _CLAUSE_SPLIT_RE.split(raw_line):
            cleaned = part.strip()
            if not cleaned:
                continue
            if (
                _is_sensitive_clause(cleaned, private_markers)
                or _URL_PROFILE_RE.search(cleaned)
                or _ADDRESS_PREFIX_RE.search(cleaned)
            ):
                continue
            safe_parts.append(cleaned)
        if safe_parts:
            safe_lines.append(" — ".join(safe_parts))
    return "\n".join(safe_lines).strip()


def strip_private_markers_from_quote(quote: str, private_markers: list[str]) -> str:
    """Ensure a quote never retains email, phone, or explicit private contact tokens."""
    if not _is_sensitive_clause(quote, private_markers) and not _ADDRESS_PREFIX_RE.search(quote):
        return quote
    sanitized = sanitize_contact_text(quote, private_markers)
    return sanitized


def build_candidate_evidence_catalog(
    *,
    candidate_id: int,
    profile: dict[str, Any],
    blocks: list[dict[str, Any]],
    facts_reliable: bool = True,
    facts_missing: bool = False,
) -> CandidateEvidenceCatalog:
    """Construct the strictly isolated local evidence catalog for one candidate."""
    blocks_by_id: dict[int, dict[str, Any]] = {}
    for block in blocks or []:
        if isinstance(block, dict) and type(block.get("id")) is int and block["id"] >= 1:
            blocks_by_id[block["id"]] = block

    private_markers = _collect_private_markers(profile)

    draft: ProfileDraftV2 | None = None
    draft_dict: dict[str, Any] | None = None
    normalized: NormalizedProfileV1 | None = None
    approved_location: str | None = (
        profile.get("location").strip()
        if isinstance(profile.get("location"), str) and profile["location"].strip()
        else None
    )

    extraction_v2 = profile.get("extraction_v2")
    if isinstance(extraction_v2, dict):
        raw_draft = extraction_v2.get("draft")
        if isinstance(raw_draft, dict):
            try:
                draft = ProfileDraftV2.model_validate(raw_draft)
                draft_dict = raw_draft
            except Exception:
                draft = None
                draft_dict = None
        raw_norm = extraction_v2.get("normalized")
        if isinstance(raw_norm, dict) and facts_reliable and not facts_missing:
            try:
                normalized = NormalizedProfileV1.model_validate(raw_norm)
            except Exception:
                normalized = None

    # Re-verify approved location conservatively when draft + blocks exist.
    if draft is not None and blocks_by_id:
        recomputed_loc = resolve_current_residence_city(draft, list(blocks_by_id.values()))
        if recomputed_loc is not None:
            approved_location = recomputed_loc
        elif approved_location is not None and draft.residence_city is not None:
            # Never trust an unapproved residence if draft + blocks explicitly fail Step 02 checks.
            approved_location = None

    exp_by_sec: dict[int, Any] = {}
    proj_by_sec: dict[int, Any] = {}
    if normalized is not None:
        for exp in normalized.experiences:
            exp_by_sec[exp.section_index] = exp
        for proj in normalized.projects:
            proj_by_sec[proj.section_index] = proj

    catalog = CandidateEvidenceCatalog(
        candidate_id=candidate_id,
        profile=profile,
        blocks_by_id=blocks_by_id,
        draft=draft,
        draft_dict=draft_dict,
        normalized=normalized,
        approved_location=approved_location,
        facts_reliable=facts_reliable and normalized is not None,
        facts_missing=facts_missing or normalized is None,
        private_markers=private_markers,
    )

    sections = profile.get("sections") if isinstance(profile.get("sections"), list) else []
    for idx, sec in enumerate(sections):
        if not isinstance(sec, dict):
            continue
        kind = str(sec.get("kind") or "other")
        raw_text = str(sec.get("text") or "")
        block_ids = [bid for bid in (sec.get("block_ids") or []) if type(bid) is int and bid >= 1]
        if not raw_text.strip() and block_ids:
            raw_text = "\n".join(
                str(blocks_by_id[bid].get("text", ""))
                for bid in block_ids
                if bid in blocks_by_id
            )
        if not raw_text.strip():
            continue
        pages = [p for p in (sec.get("pages") or []) if type(p) is int and p >= 1]
        if not pages and block_ids:
            pages = catalog.pages_for_blocks(block_ids)

        activity_id: str | None = None
        activity_kind: str | None = None
        relationship: str | None = None
        project_category: str | None = None
        if idx in exp_by_sec:
            exp = exp_by_sec[idx]
            activity_id = exp.id
            activity_kind = "experience"
            relationship = exp.relationship
        elif idx in proj_by_sec:
            proj = proj_by_sec[idx]
            activity_id = proj.id
            activity_kind = "project"
            project_category = proj.category
        elif kind == "experience":
            activity_id = f"exp_s{idx}"
            activity_kind = "experience"
        elif kind == "project":
            activity_id = f"proj_s{idx}"
            activity_kind = "project"

        ev_id = f"s{idx}"
        safe_text = sanitize_contact_text(raw_text, private_markers)
        if not safe_text:
            continue
        seg = CatalogSegment(
            evidence_id=ev_id,
            section=kind,
            section_index=idx,
            activity_id=activity_id,
            activity_kind=activity_kind,
            relationship=relationship,
            project_category=project_category,
            block_ids=block_ids,
            pages=sorted(set(pages)),
            raw_text=raw_text,
            llm_safe_text=safe_text,
        )
        catalog.segments[ev_id] = seg
        catalog.section_index_to_evidence_id[idx] = ev_id
        if activity_id:
            catalog.activity_id_to_evidence_id[activity_id] = ev_id

    # Index safe identity snippets (stripped of email/phone/name/street address) for local grounding only.
    identity_ids = [
        bid for bid in (profile.get("identity_block_ids") or []) if type(bid) is int and bid >= 1
    ]
    candidate_name = profile.get("name") if isinstance(profile.get("name"), str) else None
    identity_markers = list(private_markers)
    if candidate_name and candidate_name.strip():
        identity_markers.append(candidate_name.strip())

    for bid in sorted(set(identity_ids)):
        block = blocks_by_id.get(bid)
        if not block or not isinstance(block.get("text"), str):
            continue
        raw_text = block["text"]
        safe_text = sanitize_contact_text(raw_text, identity_markers)
        if not safe_text:
            continue
        ev_id = f"i{bid}"
        catalog.segments[ev_id] = CatalogSegment(
            evidence_id=ev_id,
            section="identity",
            section_index=None,
            activity_id=None,
            activity_kind=None,
            relationship=None,
            project_category=None,
            block_ids=[bid],
            pages=catalog.pages_for_blocks([bid]),
            raw_text=raw_text,
            llm_safe_text=safe_text,
        )

    return catalog


def _allowed_sections_for_atom(atom: PlanAtomV2) -> set[str]:
    if atom.kind == "semantic_capability":
        return {"experience", "project", "summary", "other"}
    if atom.kind == "role":
        if atom.condition.match_mode == "exact_declared_title":
            return {"identity", "summary"}
        return {"experience", "project"}
    if atom.kind == "skill":
        if atom.evidence_policy == "professional_employment":
            return {"experience"}
        if atom.evidence_policy in ("practical_activity", "specific_activity_scope"):
            return {"experience", "project"}
        return {"experience", "project", "skills", "summary"}
    if atom.kind == "education":
        return {"education", "other"}
    if atom.kind == "certification":
        return {"education", "other", "summary"}
    if atom.kind == "language":
        return {"languages", "summary"}
    if atom.kind == "residence":
        return {"identity", "summary"}
    if atom.kind == "experience_duration":
        allowed: set[str] = set()
        if atom.condition.allowed_relationships:
            allowed.add("experience")
        if atom.condition.allowed_project_categories:
            allowed.add("project")
        return allowed or {"experience", "project"}
    return {"experience", "project", "summary", "other"}


def _keywords_for_atoms(atoms: list[PlanAtomV2]) -> list[str]:
    keywords: list[str] = []
    for atom in atoms:
        cond = atom.condition
        for attr in (
            "display_name",
            "canonical_key",
            "normalized_text",
            "capability_text",
            "qualification_label",
            "field_text",
            "certification_label",
            "subject_display",
        ):
            val = getattr(cond, attr, None)
            if isinstance(val, str) and len(val.strip()) >= 2:
                for token in re.findall(r"[A-Za-zÀ-ÿ0-9+#._-]{2,}", val):
                    low = token.casefold()
                    if low not in keywords:
                        keywords.append(low)
    return keywords


@dataclass(frozen=True)
class SelectedLlmEvidence:
    """Bounded, PII-sanitized evidence subset ready for one DeepSeek completion."""

    segments: list[CatalogSegment]
    evidence_truncated: bool
    omitted_evidence_ids: list[str]
    total_chars: int


def select_evidence_for_llm(
    catalog: CandidateEvidenceCatalog,
    plan: SearchPlanV2,
    requested_atom_ids: list[str],
    *,
    max_evidence_chars: int,
    semantic_hint: SemanticPassageHintV2 | None = None,
) -> SelectedLlmEvidence:
    """Search the complete local catalog and select complete relevant sections within budget.

    Never drops sections silently: if any potentially relevant section exceeds
    ``max_evidence_chars``, sets ``evidence_truncated=True`` and lists its ID in
    ``omitted_evidence_ids`` so absence in the subset cannot trigger ``not_established``.
    """
    atoms_by_id = {atom.id: atom for atom in plan.atoms}
    target_atoms = [atoms_by_id[aid] for aid in requested_atom_ids if aid in atoms_by_id]

    relevant_sections: set[str] = set()
    for atom in target_atoms:
        relevant_sections.update(_allowed_sections_for_atom(atom))

    keywords = _keywords_for_atoms(target_atoms)
    hint_blocks = set(semantic_hint.block_ids) if semantic_hint else set()
    hint_section = semantic_hint.section if semantic_hint else None

    candidates: list[tuple[tuple[int, int, int, str], CatalogSegment]] = []
    for seg in catalog.segments.values():
        if not seg.llm_safe_text.strip():
            continue
        # Never send identity blocks to the LLM unless an unresolved residence/title atom requests them.
        if seg.section == "identity" and "identity" not in relevant_sections:
            continue
        if seg.section not in relevant_sections:
            continue

        folded = seg.llm_safe_text.casefold()
        kw_hits = sum(1 for kw in keywords if kw in folded)
        hint_boost = 1 if (hint_blocks.intersection(seg.block_ids) or (hint_section and seg.section == hint_section)) else 0
        # Prefer experience/project narrative sections first, then keyword hits, then Step 07 navigation hint.
        section_priority = 2 if seg.section in ("experience", "project") else 1
        sort_key = (-section_priority, -kw_hits, -hint_boost, seg.evidence_id)
        candidates.append((sort_key, seg))

    candidates.sort(key=lambda item: item[0])

    selected: list[CatalogSegment] = []
    omitted: list[str] = []
    total_chars = 0

    for _, seg in candidates:
        seg_cost = len(seg.llm_safe_text) + 80
        if total_chars + seg_cost <= max_evidence_chars:
            selected.append(seg)
            total_chars += seg_cost
        else:
            omitted.append(seg.evidence_id)

    # Sort selected deterministically by evidence_id for reproducible prompt layout.
    selected.sort(key=lambda item: item.evidence_id)
    omitted.sort()

    return SelectedLlmEvidence(
        segments=selected,
        evidence_truncated=bool(omitted),
        omitted_evidence_ids=omitted,
        total_chars=total_chars,
    )
