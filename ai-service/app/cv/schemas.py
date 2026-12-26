"""Enriched V2 CV extraction Pydantic models with field-level evidence contracts.

Limitations:
- Each ``EvidenceFact`` points to a single contiguous text span inside one
  Docling block. Facts split across multiple Docling blocks cannot yet be
  represented as a single ``EvidenceFact``; original Docling blocks remain
  preserved for future multi-span handling.
- No normalized dates, durations, seniority levels, employment categories, or
  skill aliases are stored here; deterministic normalization is deferred to
  STEP 03.
"""

from __future__ import annotations

from typing import Annotated, Any, Literal

from pydantic import BaseModel, ConfigDict, Field, field_validator, model_validator

SectionKindV2 = Literal[
    "summary",
    "experience",
    "project",
    "skills",
    "education",
    "languages",
    "other",
]

PositiveBlockId = Annotated[int, Field(ge=1)]


class StrictV2Model(BaseModel):
    """Base model enforcing strict types and rejecting unexpected properties."""

    model_config = ConfigDict(extra="forbid", strict=True)


class EvidenceFact(StrictV2Model):
    """Single factual value grounded in one Docling source block."""

    text: str = Field(min_length=1)
    block_id: PositiveBlockId

    @field_validator("text")
    @classmethod
    def reject_whitespace_only_text(cls, value: str) -> str:
        if not value.strip():
            raise ValueError("Evidence text must not be empty or whitespace-only.")
        return value


class ExperienceDraftV2(StrictV2Model):
    """Structured factual draft for one professional experience or internship."""

    company: EvidenceFact | None
    position: EvidenceFact | None
    employment_type_raw: EvidenceFact | None
    work_city: EvidenceFact | None
    start_raw: EvidenceFact | None
    end_raw: EvidenceFact | None
    technologies: list[EvidenceFact]
    responsibilities: list[EvidenceFact]


class ProjectDraftV2(StrictV2Model):
    """Structured factual draft for one academic, personal, or work project."""

    name: EvidenceFact | None
    project_type_raw: EvidenceFact | None
    start_raw: EvidenceFact | None
    end_raw: EvidenceFact | None
    technologies: list[EvidenceFact]
    activities: list[EvidenceFact]


class LanguageDraftV2(StrictV2Model):
    """Explicitly stated language and optional raw proficiency wording."""

    name: EvidenceFact
    level_raw: EvidenceFact | None


class EducationDraftV2(StrictV2Model):
    """Explicitly stated degree/diploma entry."""

    qualification: EvidenceFact | None
    institution: EvidenceFact | None
    dates_raw: EvidenceFact | None

    @model_validator(mode="after")
    def require_at_least_one_field(self) -> EducationDraftV2:
        if self.qualification is None and self.institution is None and self.dates_raw is None:
            raise ValueError("Education entry must contain at least one grounded field.")
        return self


class CertificationDraftV2(StrictV2Model):
    """Explicitly stated certification entry."""

    name: EvidenceFact
    issuer: EvidenceFact | None
    date_raw: EvidenceFact | None


class SectionDraftV2(StrictV2Model):
    """Single CV section owning one or more Docling blocks and typed facts."""

    kind: SectionKindV2
    block_ids: list[PositiveBlockId] = Field(min_length=1)
    experience: ExperienceDraftV2 | None
    project: ProjectDraftV2 | None
    declared_skills: list[EvidenceFact]
    languages: list[LanguageDraftV2]
    education: list[EducationDraftV2]
    certifications: list[CertificationDraftV2]

    @model_validator(mode="after")
    def validate_section_payload(self) -> SectionDraftV2:
        if self.kind == "experience":
            if self.experience is None:
                raise ValueError("Experience section must contain experience details.")
        elif self.experience is not None:
            raise ValueError("Experience details are only allowed in an experience section.")

        if self.kind == "project":
            if self.project is None:
                raise ValueError("Project section must contain project details.")
        elif self.project is not None:
            raise ValueError("Project details are only allowed in a project section.")

        if self.declared_skills and self.kind not in ("skills", "summary"):
            raise ValueError(
                "Declared skills are only allowed in skills or summary sections."
            )

        if self.languages and self.kind not in ("languages", "summary"):
            raise ValueError(
                "Language entries are only allowed in languages or summary sections."
            )

        if self.education and self.kind != "education":
            raise ValueError("Education entries are only allowed in an education section.")

        if self.certifications and self.kind not in ("education", "other"):
            raise ValueError(
                "Certification entries are only allowed in education or other sections."
            )

        return self


class ProfileDraftV2(StrictV2Model):
    """Root V2 CV extraction contract with field-level block provenance."""

    name: EvidenceFact | None
    email: EvidenceFact | None
    phone: EvidenceFact | None
    residence_city: EvidenceFact | None
    residence_country: EvidenceFact | None
    declared_titles: list[EvidenceFact]
    identity_block_ids: list[PositiveBlockId]
    sections: list[SectionDraftV2]


def profile_draft_v2_json_schema() -> dict[str, Any]:
    """Return the Pydantic v2 JSON Schema for ``ProfileDraftV2``."""
    return ProfileDraftV2.model_json_schema()
