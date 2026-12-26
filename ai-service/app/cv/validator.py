"""Deterministic source-reference validation for V2 CV extractions.

This validator performs structural and literal-provenance checks only:
- Block integrity (non-empty document, valid unique positive integer IDs, text).
- Unique block IDs within identity and within each section; identity remains
  disjoint from sections, while two sections may share a Docling block when one
  source block merges multiple section types (e.g. certifications + languages).
- Literal substring grounding for every ``EvidenceFact`` inside its owning
  section's Docling blocks.
- Allowed-section restrictions for identity fields, residence, and declared titles.
- Preservation of unassigned block IDs without mutating input blocks.

Note:
    Structural validation verifies that a quoted city literally appears inside
    an identity or summary block, but cannot establish the semantic meaning of
    that mention (e.g., residence vs. birthplace or nationality). Semantic
    residence validation is deferred to a later step.
"""

from __future__ import annotations

from collections.abc import Iterable
from typing import Any

from .schemas import (
    CertificationDraftV2,
    EducationDraftV2,
    EvidenceFact,
    ExperienceDraftV2,
    LanguageDraftV2,
    ProfileDraftV2,
    ProjectDraftV2,
    SectionDraftV2,
)


class ExtractionValidationError(ValueError):
    """Controlled validation error raised without leaking CV text or secrets."""


def _is_positive_int(value: Any) -> bool:
    return type(value) is int and value >= 1


def _validate_blocks(blocks: list[dict[str, Any]]) -> dict[int, str]:
    """Validate Docling source blocks without mutating them and return {id: text}."""
    if not isinstance(blocks, list) or not blocks:
        raise ExtractionValidationError("Source document must contain at least one block.")

    lookup: dict[int, str] = {}
    for index, block in enumerate(blocks):
        if not isinstance(block, dict):
            raise ExtractionValidationError(f"Source block at index {index} must be an object.")
        block_id = block.get("id")
        if not _is_positive_int(block_id):
            raise ExtractionValidationError(
                f"Source block at index {index} has an invalid block ID."
            )
        if block_id in lookup:
            raise ExtractionValidationError(f"Duplicate source block ID: {block_id}.")
        text = block.get("text")
        if not isinstance(text, str) or not text.strip():
            raise ExtractionValidationError(f"Source block {block_id} has invalid or empty text.")
        if "pages" in block:
            pages = block["pages"]
            if not isinstance(pages, list) or any(not _is_positive_int(page) for page in pages):
                raise ExtractionValidationError(
                    f"Source block {block_id} has invalid page references."
                )
        lookup[block_id] = text
    return lookup


def _validate_block_id_group(
    block_ids: list[int],
    lookup: dict[int, str],
    forbidden: set[int],
    owner_label: str,
) -> set[int]:
    """Verify block IDs exist, are unique within the owner, and avoid forbidden IDs."""
    local_seen: set[int] = set()
    for block_id in block_ids:
        if not _is_positive_int(block_id):
            raise ExtractionValidationError(f"{owner_label} contains an invalid block ID.")
        if block_id not in lookup:
            raise ExtractionValidationError(
                f"{owner_label} references nonexistent block ID {block_id}."
            )
        if block_id in local_seen:
            raise ExtractionValidationError(
                f"{owner_label} assigns block ID {block_id} more than once."
            )
        if block_id in forbidden:
            raise ExtractionValidationError(
                f"Block ID {block_id} is assigned to both identity and a section."
            )
        local_seen.add(block_id)
    return local_seen


def _validate_fact(
    fact: EvidenceFact | None,
    *,
    field_name: str,
    allowed_block_ids: set[int],
    lookup: dict[int, str],
) -> None:
    """Validate that a fact points to an allowed existing block and matches literally."""
    if fact is None:
        return
    if not isinstance(fact.text, str) or not fact.text.strip():
        raise ExtractionValidationError(f"Field '{field_name}' contains empty evidence text.")
    if not _is_positive_int(fact.block_id) or fact.block_id not in lookup:
        raise ExtractionValidationError(
            f"Field '{field_name}' references nonexistent block ID {fact.block_id}."
        )
    if fact.block_id not in allowed_block_ids:
        raise ExtractionValidationError(
            f"Field '{field_name}' references block ID {fact.block_id} outside its allowed scope."
        )
    if fact.text not in lookup[fact.block_id]:
        raise ExtractionValidationError(
            f"Field '{field_name}' text was not found literally in block ID {fact.block_id}."
        )


def _validate_fact_list(
    facts: Iterable[EvidenceFact],
    *,
    field_name: str,
    allowed_block_ids: set[int],
    lookup: dict[int, str],
) -> None:
    for index, fact in enumerate(facts):
        _validate_fact(
            fact,
            field_name=f"{field_name}[{index}]",
            allowed_block_ids=allowed_block_ids,
            lookup=lookup,
        )


def _validate_experience(
    experience: ExperienceDraftV2,
    *,
    prefix: str,
    section_blocks: set[int],
    lookup: dict[int, str],
) -> None:
    for attr in (
        "company",
        "position",
        "employment_type_raw",
        "work_city",
        "start_raw",
        "end_raw",
    ):
        _validate_fact(
            getattr(experience, attr),
            field_name=f"{prefix}.experience.{attr}",
            allowed_block_ids=section_blocks,
            lookup=lookup,
        )
    _validate_fact_list(
        experience.technologies,
        field_name=f"{prefix}.experience.technologies",
        allowed_block_ids=section_blocks,
        lookup=lookup,
    )
    _validate_fact_list(
        experience.responsibilities,
        field_name=f"{prefix}.experience.responsibilities",
        allowed_block_ids=section_blocks,
        lookup=lookup,
    )


def _validate_project(
    project: ProjectDraftV2,
    *,
    prefix: str,
    section_blocks: set[int],
    lookup: dict[int, str],
) -> None:
    for attr in ("name", "project_type_raw", "start_raw", "end_raw"):
        _validate_fact(
            getattr(project, attr),
            field_name=f"{prefix}.project.{attr}",
            allowed_block_ids=section_blocks,
            lookup=lookup,
        )
    _validate_fact_list(
        project.technologies,
        field_name=f"{prefix}.project.technologies",
        allowed_block_ids=section_blocks,
        lookup=lookup,
    )
    _validate_fact_list(
        project.activities,
        field_name=f"{prefix}.project.activities",
        allowed_block_ids=section_blocks,
        lookup=lookup,
    )


def _validate_languages(
    languages: list[LanguageDraftV2],
    *,
    prefix: str,
    section_blocks: set[int],
    lookup: dict[int, str],
) -> None:
    for index, entry in enumerate(languages):
        _validate_fact(
            entry.name,
            field_name=f"{prefix}.languages[{index}].name",
            allowed_block_ids=section_blocks,
            lookup=lookup,
        )
        _validate_fact(
            entry.level_raw,
            field_name=f"{prefix}.languages[{index}].level_raw",
            allowed_block_ids=section_blocks,
            lookup=lookup,
        )


def _validate_education(
    education: list[EducationDraftV2],
    *,
    prefix: str,
    section_blocks: set[int],
    lookup: dict[int, str],
) -> None:
    for index, entry in enumerate(education):
        for attr in ("qualification", "institution", "dates_raw"):
            _validate_fact(
                getattr(entry, attr),
                field_name=f"{prefix}.education[{index}].{attr}",
                allowed_block_ids=section_blocks,
                lookup=lookup,
            )


def _validate_certifications(
    certifications: list[CertificationDraftV2],
    *,
    prefix: str,
    section_blocks: set[int],
    lookup: dict[int, str],
) -> None:
    for index, entry in enumerate(certifications):
        for attr in ("name", "issuer", "date_raw"):
            _validate_fact(
                getattr(entry, attr),
                field_name=f"{prefix}.certifications[{index}].{attr}",
                allowed_block_ids=section_blocks,
                lookup=lookup,
            )


def _validate_section(
    section: SectionDraftV2,
    *,
    index: int,
    section_blocks: set[int],
    lookup: dict[int, str],
) -> None:
    prefix = f"sections[{index}]"
    if section.experience is not None:
        _validate_experience(
            section.experience,
            prefix=prefix,
            section_blocks=section_blocks,
            lookup=lookup,
        )
    if section.project is not None:
        _validate_project(
            section.project,
            prefix=prefix,
            section_blocks=section_blocks,
            lookup=lookup,
        )
    _validate_fact_list(
        section.declared_skills,
        field_name=f"{prefix}.declared_skills",
        allowed_block_ids=section_blocks,
        lookup=lookup,
    )
    _validate_languages(
        section.languages,
        prefix=prefix,
        section_blocks=section_blocks,
        lookup=lookup,
    )
    _validate_education(
        section.education,
        prefix=prefix,
        section_blocks=section_blocks,
        lookup=lookup,
    )
    _validate_certifications(
        section.certifications,
        prefix=prefix,
        section_blocks=section_blocks,
        lookup=lookup,
    )


def validate_extraction_references(
    draft: ProfileDraftV2,
    blocks: list[dict[str, Any]],
) -> list[int]:
    """Validate all block ownership and literal evidence references for a V2 draft.

    Args:
        draft: Parsed ``ProfileDraftV2`` instance to verify.
        blocks: Docling block dictionaries containing at least ``id`` and ``text``.

    Returns:
        Sorted list of block IDs present in ``blocks`` that were not assigned to
        ``identity_block_ids`` or any section.

    Raises:
        ExtractionValidationError: If block integrity, disjoint ownership,
            section scope, or literal substring grounding fails.
    """
    if not isinstance(draft, ProfileDraftV2):
        raise ExtractionValidationError("Extraction draft must be a ProfileDraftV2 instance.")

    lookup = _validate_blocks(blocks)
    empty_forbidden: set[int] = set()

    identity_blocks = _validate_block_id_group(
        draft.identity_block_ids,
        lookup,
        empty_forbidden,
        "identity_block_ids",
    )
    assigned: set[int] = set(identity_blocks)

    section_block_sets: list[set[int]] = []
    summary_blocks: set[int] = set()
    for index, section in enumerate(draft.sections):
        if not section.block_ids:
            raise ExtractionValidationError(f"sections[{index}] must own at least one block.")
        # Sections may share a merged Docling block, but cannot reuse identity blocks.
        owned = _validate_block_id_group(
            section.block_ids,
            lookup,
            identity_blocks,
            f"sections[{index}]",
        )
        assigned.update(owned)
        section_block_sets.append(owned)
        if section.kind == "summary":
            summary_blocks.update(owned)

    # Identity contact facts must come strictly from identity blocks.
    for attr in ("name", "email", "phone"):
        _validate_fact(
            getattr(draft, attr),
            field_name=attr,
            allowed_block_ids=identity_blocks,
            lookup=lookup,
        )

    # Residence and declared titles may come from identity or summary blocks only.
    identity_or_summary = identity_blocks | summary_blocks
    for attr in ("residence_city", "residence_country"):
        _validate_fact(
            getattr(draft, attr),
            field_name=attr,
            allowed_block_ids=identity_or_summary,
            lookup=lookup,
        )
    _validate_fact_list(
        draft.declared_titles,
        field_name="declared_titles",
        allowed_block_ids=identity_or_summary,
        lookup=lookup,
    )

    for index, (section, owned) in enumerate(zip(draft.sections, section_block_sets, strict=True)):
        _validate_section(section, index=index, section_blocks=owned, lookup=lookup)

    return sorted(lookup.keys() - assigned)
