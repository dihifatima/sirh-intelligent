"""Typed Pydantic v2 models for deterministic V2 CV normalization and experience bounds."""

from __future__ import annotations

from datetime import date
from typing import Literal

from pydantic import BaseModel, ConfigDict, Field

NORMALIZATION_VERSION = "1"
NORMALIZATION_RULES_VERSION = "1"

DatePrecision = Literal["year", "month", "day"]
DateEndpointState = Literal["exact", "ongoing", "unknown", "invalid"]
DateRangeStatus = Literal["bounded", "ongoing", "incomplete", "invalid"]

EmploymentRelationship = Literal[
    "employment",
    "internship",
    "apprenticeship",
    "freelance",
    "unknown",
]
ContractType = Literal["cdi", "cdd", "permanent", "fixed_term"]
WorkSchedule = Literal["full_time", "part_time"]
ProjectCategory = Literal["academic", "personal", "open_source", "professional", "unknown"]
ActivityKind = Literal[
    "employment",
    "internship",
    "apprenticeship",
    "freelance",
    "project",
    "unknown",
]
SkillContextKind = Literal[
    "declared_skill",
    "employment",
    "internship",
    "apprenticeship",
    "freelance",
    "unknown_experience",
    "project",
]
SkillClaimFlag = Literal["negated", "aspirational_or_learning"]
CefrLevel = Literal["A1", "A2", "B1", "B2", "C1", "C2"]
ExperienceCompleteness = Literal["no_qualifying_evidence", "complete", "incomplete"]


class StrictNormModel(BaseModel):
    """Base model for deterministic normalized structures."""

    model_config = ConfigDict(extra="forbid", frozen=True)


class EvidenceRef(StrictNormModel):
    """Pointer resolving a normalized fact back to an exact untouched V2 draft field."""

    json_pointer: str = Field(min_length=1)
    block_id: int = Field(ge=1)


class NormalizationIssue(StrictNormModel):
    """Controlled, PII-free diagnostic emitted during deterministic normalization."""

    code: str = Field(min_length=1)
    record_id: str | None = None
    evidence_ref: EvidenceRef | None = None


class NormalizedDateEndpoint(StrictNormModel):
    """Parsed start or end date endpoint preserving original precision and state."""

    state: DateEndpointState
    value: str | None = None
    precision: DatePrecision | None = None
    evidence_ref: EvidenceRef | None = None


class NormalizedDateRange(StrictNormModel):
    """Normalized start/end pair for an experience or project."""

    status: DateRangeStatus
    start: NormalizedDateEndpoint
    end: NormalizedDateEndpoint
    issue_codes: list[str] = Field(default_factory=list)


class NormalizedResidence(StrictNormModel):
    """Normalized current residence derived strictly from the Step 02 approved location."""

    city_key: str
    city_display: str
    city_ref: EvidenceRef
    country_key: str | None = None
    country_display: str | None = None
    country_ref: EvidenceRef | None = None


class RoleSignal(StrictNormModel):
    """Derived retrieval signal backed by a named rule and explicit draft references."""

    signal: str
    rule_id: str
    assertion_level: Literal["retrieval_signal_only"] = "retrieval_signal_only"
    supporting_refs: list[EvidenceRef]


class NormalizedTitle(StrictNormModel):
    """Normalized declared professional title kept separate from held positions."""

    id: str
    normalized_text: str
    role_family: str | None = None
    evidence_ref: EvidenceRef
    derived_signals: list[RoleSignal] = Field(default_factory=list)


class NormalizedExperience(StrictNormModel):
    """Normalized experience record scoped by original draft section index."""

    id: str
    section_index: int = Field(ge=0)
    relationship: EmploymentRelationship
    contract_type: ContractType | None = None
    work_schedule: WorkSchedule | None = None
    company_ref: EvidenceRef | None = None
    position_ref: EvidenceRef | None = None
    employment_type_ref: EvidenceRef | None = None
    work_city_key: str | None = None
    work_city_display: str | None = None
    work_city_ref: EvidenceRef | None = None
    date_range: NormalizedDateRange
    skill_keys: list[str] = Field(default_factory=list)
    skill_refs: list[EvidenceRef] = Field(default_factory=list)
    responsibility_refs: list[EvidenceRef] = Field(default_factory=list)


class NormalizedProject(StrictNormModel):
    """Normalized project record kept strictly distinct from salaried employment."""

    id: str
    section_index: int = Field(ge=0)
    category: ProjectCategory
    name_ref: EvidenceRef | None = None
    project_type_ref: EvidenceRef | None = None
    date_range: NormalizedDateRange
    skill_keys: list[str] = Field(default_factory=list)
    skill_refs: list[EvidenceRef] = Field(default_factory=list)
    activity_refs: list[EvidenceRef] = Field(default_factory=list)


class SkillOccurrence(StrictNormModel):
    """Single grounded occurrence of a canonical skill inside a specific activity or declaration."""

    context: SkillContextKind
    activity_id: str | None = None
    evidence_ref: EvidenceRef
    needs_review: bool = False
    claim_flag: SkillClaimFlag | None = None


class NormalizedSkill(StrictNormModel):
    """Aggregated canonical skill with all deduplicated source occurrences."""

    canonical_key: str
    display_name: str
    known_alias: bool
    declared: bool
    contexts: list[SkillContextKind]
    activity_ids: list[str]
    needs_review: bool = False
    occurrences: list[SkillOccurrence]


class LanguageOccurrence(StrictNormModel):
    """Single grounded language mention preserving explicit CEFR or descriptive wording."""

    id: str
    cefr_level: CefrLevel | None = None
    descriptive_level: str | None = None
    name_ref: EvidenceRef
    level_ref: EvidenceRef | None = None


class NormalizedLanguage(StrictNormModel):
    """Aggregated language record preserving conflicting proficiency claims without guessing."""

    code: str
    display_name: str
    known_code: bool
    cefr_levels: list[CefrLevel] = Field(default_factory=list)
    descriptive_levels: list[str] = Field(default_factory=list)
    has_conflict: bool = False
    occurrences: list[LanguageOccurrence]


class NormalizedEducation(StrictNormModel):
    """Normalized education record preserving original evidence without inferring equivalence."""

    id: str
    section_index: int = Field(ge=0)
    qualification_label: str | None = None
    qualification_ref: EvidenceRef | None = None
    institution_ref: EvidenceRef | None = None
    dates_ref: EvidenceRef | None = None


class NormalizedCertification(StrictNormModel):
    """Normalized certification record preserving issuer and date references."""

    id: str
    section_index: int = Field(ge=0)
    label: str
    name_ref: EvidenceRef
    issuer_ref: EvidenceRef | None = None
    date_ref: EvidenceRef | None = None


class NormalizedProfileV1(StrictNormModel):
    """Versioned, deterministic normalized representation stored under extraction_v2.normalized."""

    version: str = NORMALIZATION_VERSION
    rules_version: str = NORMALIZATION_RULES_VERSION
    residence: NormalizedResidence | None = None
    titles: list[NormalizedTitle] = Field(default_factory=list)
    experiences: list[NormalizedExperience] = Field(default_factory=list)
    projects: list[NormalizedProject] = Field(default_factory=list)
    skills: list[NormalizedSkill] = Field(default_factory=list)
    languages: list[NormalizedLanguage] = Field(default_factory=list)
    education: list[NormalizedEducation] = Field(default_factory=list)
    certifications: list[NormalizedCertification] = Field(default_factory=list)
    issues: list[NormalizationIssue] = Field(default_factory=list)


class ActivityEvaluation(StrictNormModel):
    """Per-activity explanation emitted by calculate_experience."""

    activity_id: str
    activity_kind: ActivityKind
    status: Literal["included", "unresolved", "excluded"]
    reason_code: str


class ExperienceBounds(StrictNormModel):
    """Conservative calendar-month activity coverage bounds for an explicit as_of date."""

    as_of: date
    scope: list[ActivityKind]
    canonical_subject: str | None = None
    guaranteed_activity_months: int = Field(ge=0)
    known_possible_activity_months: int = Field(ge=0)
    possible_activity_months: int | None = None
    has_qualifying_evidence: bool
    completeness: ExperienceCompleteness
    coverage_label: Literal["activity_window_coverage"] = "activity_window_coverage"
    subject_evidence_limitation: str | None = None
    included_activity_ids: list[str] = Field(default_factory=list)
    unresolved_activity_ids: list[str] = Field(default_factory=list)
    excluded_activity_ids: list[str] = Field(default_factory=list)
    evaluations: list[ActivityEvaluation] = Field(default_factory=list)
