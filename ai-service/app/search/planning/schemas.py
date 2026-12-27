"""Pydantic v2 contracts for STEP 05 V2 recruiter search query planning.

Separates two models strictly:
1. ``SearchPlanDraftV2`` — compact LLM-facing schema capturing literal query
   phrases, logical grouping, criterion kinds, and explicit qualifiers only.
   It never exposes SQL tables, columns, joins, weights, or internal policies.
2. ``SearchPlanV2`` — trusted, versioned compiled plan emitted by Python and
   validated identically by Spring Boot before any future retrieval step.

Offset indexing convention:
``SourceSpanV2.start`` and ``SourceSpanV2.end`` are 0-based Unicode code-point
indices into ``original_query`` (``start`` inclusive, ``end`` exclusive), matching
Python ``str`` slicing and Java ``String.offsetByCodePoints`` / ``codePointCount``.
"""

from __future__ import annotations

from typing import Annotated, Any, Literal, Union

from pydantic import BaseModel, ConfigDict, Field, model_validator

from app.normalization.models import CefrLevel

SEARCH_PLAN_SCHEMA_VERSION: Literal["search_plan.v2"] = "search_plan.v2"

MAX_ATOMS = 32
MAX_REQUIRED_GROUPS = 16
MAX_PREFERENCE_GROUPS = 16
MAX_BRANCHES_PER_GROUP = 8
MAX_SOURCE_SPANS_PER_ATOM = 8

PlanStatus = Literal["ready", "needs_clarification"]
QueryLanguage = Literal["fr", "en"]
CriterionKind = Literal[
    "residence",
    "role",
    "skill",
    "experience_duration",
    "language",
    "education",
    "certification",
    "semantic_capability",
]
AtomPolarity = Literal["positive", "exclude"]
DurationComparison = Literal["eq", "gte", "gt", "lte", "lt"]
LanguageComparison = Literal["gte", "eq"]
DraftActivityScope = Literal[
    "employment",
    "internship",
    "apprenticeship",
    "freelance",
    "project_academic",
    "project_personal",
    "project_open_source",
    "project_professional",
    "project_any",
    "unspecified",
]
DraftLocationRelation = Literal[
    "current_residence",
    "job_location",
    "origin",
    "ambiguous_from",
    "workplace",
]
DraftSkillEvidence = Literal["declared_or_practical", "practical_only"]
EvidencePolicy = Literal[
    "approved_residence",
    "declared_skill",
    "practical_activity",
    "professional_employment",
    "specific_activity_scope",
    "explicit_language",
    "declared_title_exact",
    "credential",
    "semantic_passage",
]
RetrievalMode = Literal[
    "structured_only",
    "structured_with_verification",
    "hybrid_structured_and_semantic",
    "semantic_and_verification",
]
V9Target = Literal[
    "cv_residences",
    "cv_roles",
    "cv_skill_occurrences",
    "cv_activities",
    "cv_languages",
    "cv_education",
    "cv_certifications",
    "cv_passages",
]
ClarificationReasonCode = Literal[
    "ambiguous_experience_scope",
    "ambiguous_location_origin_vs_residence",
    "job_location_not_residence",
    "unsupported_origin_criterion",
    "preferences_only",
    "conflicting_constraints",
    "no_valid_recruitment_criteria",
    "unsupported_criteria",
    "unsupported_fractional_duration",
    "ambiguous_duration_pooling",
    "ambiguous_negation",
    "complexity_limit_exceeded",
    "ambiguous_query",
]


# ---------------------------------------------------------------------------
# 1. LLM-facing draft schema (explicit keys, no defaults -> OpenRouter strict)
# ---------------------------------------------------------------------------


class _DraftBase(BaseModel):
    model_config = ConfigDict(extra="forbid", strict=True)


class DraftClarification(_DraftBase):
    reason_code: ClarificationReasonCode
    question: str
    options: list[str]


class DraftCriterion(_DraftBase):
    temp_id: str
    kind: CriterionKind
    source_spans: list[str]
    subject: str | None
    negated: bool
    exact_title_only: bool
    seniority_text: str | None
    version_text: str | None
    duration_text: str | None
    duration_comparison: DurationComparison | None
    duration_months: int | None
    activity_scopes: list[DraftActivityScope]
    shared_activity_group: str | None
    skill_evidence: DraftSkillEvidence | None
    location_relation: DraftLocationRelation | None
    language_level_raw: str | None
    language_comparison: LanguageComparison | None
    capability_text: str | None


class DraftBranch(_DraftBase):
    all_of: list[str]


class DraftGroup(_DraftBase):
    any_of: list[DraftBranch]


class SearchPlanDraftV2(_DraftBase):
    """Compact LLM-facing output schema before deterministic Python compilation."""

    status: PlanStatus
    query_language: QueryLanguage
    clarification: DraftClarification | None
    criteria: list[DraftCriterion]
    required_groups: list[DraftGroup]
    preference_groups: list[DraftGroup]
    unsupported_fragments: list[str]


def search_plan_draft_v2_json_schema() -> dict[str, Any]:
    """Return strict JSON Schema for OpenRouter structured output."""
    return SearchPlanDraftV2.model_json_schema()


# ---------------------------------------------------------------------------
# 2. Trusted compiled SearchPlanV2 contract (Python <-> Spring Boot wire shape)
# ---------------------------------------------------------------------------


class _PlanBase(BaseModel):
    model_config = ConfigDict(extra="forbid", frozen=True)


class SourceSpanV2(_PlanBase):
    """Exact literal substring of ``original_query`` with 0-based code-point indices."""

    text: str = Field(min_length=1)
    start: int = Field(ge=0)
    end: int = Field(gt=0)

    @model_validator(mode="after")
    def _validate_bounds(self) -> SourceSpanV2:
        if not self.text.strip():
            raise ValueError("Source span text must not be whitespace-only.")
        if self.end <= self.start or (self.end - self.start) != len(self.text):
            raise ValueError("Source span offsets must match text length in code points.")
        return self


class ClarificationOptionV2(_PlanBase):
    label: str = Field(min_length=1, max_length=300)
    value: str | None = Field(default=None, max_length=200)

    @model_validator(mode="after")
    def _validate_label(self) -> ClarificationOptionV2:
        if not self.label.strip():
            raise ValueError("Clarification option label must not be empty.")
        return self


class ClarificationAnswerV2(BaseModel):
    model_config = ConfigDict(extra="forbid")

    reason_code: ClarificationReasonCode
    question: str = Field(min_length=1, max_length=600)
    selected_option: str = Field(min_length=1, max_length=300)
    option_value: str | None = Field(default=None, max_length=200)

    @model_validator(mode="after")
    def _validate_non_blank(self) -> ClarificationAnswerV2:
        if not self.question.strip() or not self.selected_option.strip():
            raise ValueError("Clarification answer question and selected_option must be non-blank.")
        return self


class ClarificationV2(_PlanBase):
    reason_code: ClarificationReasonCode
    question: str = Field(min_length=1, max_length=600)
    options: list[str] = Field(default_factory=list, max_length=6)
    structured_options: list[ClarificationOptionV2] = Field(default_factory=list, max_length=6)

    @model_validator(mode="after")
    def _validate_text(self) -> ClarificationV2:
        if not self.question.strip():
            raise ValueError("Clarification question must not be empty.")
        for option in self.options:
            if not option.strip():
                raise ValueError("Clarification options must not contain blank items.")
        return self


class ResidenceConditionV2(_PlanBase):
    type: Literal["residence"] = "residence"
    city_key: str | None = None
    city_display: str | None = None
    country_key: str | None = None
    country_display: str | None = None

    @model_validator(mode="after")
    def _validate_target(self) -> ResidenceConditionV2:
        if not self.city_key and not self.country_key:
            raise ValueError("Residence condition requires city_key or country_key.")
        return self


class RoleConditionV2(_PlanBase):
    type: Literal["role"] = "role"
    normalized_text: str = Field(min_length=1)
    role_family: str | None = None
    match_mode: Literal["practical_capability", "exact_declared_title"]
    allowed_role_signals: list[str] = Field(default_factory=list)
    seniority_text: str | None = None
    requires_activity_evidence: bool

    @model_validator(mode="after")
    def _validate_mode(self) -> RoleConditionV2:
        if self.match_mode == "exact_declared_title" and self.allowed_role_signals:
            raise ValueError("Exact declared title requests must not allow derived role signals.")
        if self.match_mode == "practical_capability" and not self.requires_activity_evidence:
            raise ValueError("Practical role capability must require activity evidence.")
        return self


class SkillConditionV2(_PlanBase):
    type: Literal["skill"] = "skill"
    canonical_key: str = Field(min_length=1)
    display_name: str = Field(min_length=1)
    known_alias: bool
    allow_declared: bool
    allowed_contexts: list[
        Literal[
            "declared_skill",
            "employment",
            "internship",
            "apprenticeship",
            "freelance",
            "unknown_experience",
            "project",
        ]
    ] = Field(min_length=1)
    version_constraint: str | None = None
    seniority_text: str | None = None
    requires_verification: bool = False


class ExperienceDurationConditionV2(_PlanBase):
    type: Literal["experience_duration"] = "experience_duration"
    subject_skill_key: str | None = None
    subject_display: str | None = None
    subject_known_alias: bool | None = None
    comparison: DurationComparison
    months: int = Field(ge=0)
    allowed_relationships: list[
        Literal["employment", "internship", "apprenticeship", "freelance"]
    ] = Field(default_factory=list)
    allowed_project_categories: list[
        Literal["academic", "personal", "open_source", "professional", "unknown"]
    ] = Field(default_factory=list)
    exclude_ambiguous_unknown: bool = True
    activity_window_note: Literal["associated_activity_window"] = "associated_activity_window"

    @model_validator(mode="after")
    def _validate_scopes(self) -> ExperienceDurationConditionV2:
        if not self.allowed_relationships and not self.allowed_project_categories:
            raise ValueError("Experience duration must allow at least one explicit activity scope.")
        if self.subject_skill_key is None and (
            self.subject_display is not None or self.subject_known_alias is not None
        ):
            raise ValueError("Subject display/alias metadata requires subject_skill_key.")
        return self


class LanguageConditionV2(_PlanBase):
    type: Literal["language"] = "language"
    language_code: str = Field(min_length=1)
    display_name: str = Field(min_length=1)
    known_code: bool
    cefr_level: CefrLevel | None = None
    cefr_comparison: LanguageComparison | None = None
    ordered_allowed_cefr: list[CefrLevel] = Field(default_factory=list)
    descriptive_level: str | None = None

    @model_validator(mode="after")
    def _validate_cefr(self) -> LanguageConditionV2:
        if self.cefr_level is not None:
            if self.cefr_comparison is None or not self.ordered_allowed_cefr:
                raise ValueError("Explicit CEFR level requires comparison and ordered_allowed_cefr.")
        else:
            if self.cefr_comparison is not None or self.ordered_allowed_cefr:
                raise ValueError("CEFR comparison/allowed levels require an explicit cefr_level.")
        return self


class EducationConditionV2(_PlanBase):
    type: Literal["education"] = "education"
    qualification_label: str = Field(min_length=1)
    field_text: str | None = None
    no_automatic_equivalence: Literal[True] = True


class CertificationConditionV2(_PlanBase):
    type: Literal["certification"] = "certification"
    certification_label: str = Field(min_length=1)
    requires_explicit_credential: Literal[True] = True


class SemanticCapabilityConditionV2(_PlanBase):
    type: Literal["semantic_capability"] = "semantic_capability"
    capability_text: str = Field(min_length=1)
    seniority_text: str | None = None


AtomConditionV2 = Annotated[
    Union[
        ResidenceConditionV2,
        RoleConditionV2,
        SkillConditionV2,
        ExperienceDurationConditionV2,
        LanguageConditionV2,
        EducationConditionV2,
        CertificationConditionV2,
        SemanticCapabilityConditionV2,
    ],
    Field(discriminator="type"),
]


class PlanAtomV2(_PlanBase):
    id: str = Field(min_length=1, pattern=r"^r[1-9]\d*$")
    kind: CriterionKind
    polarity: AtomPolarity
    source_spans: list[SourceSpanV2] = Field(min_length=1, max_length=MAX_SOURCE_SPANS_PER_ATOM)
    evidence_policy: EvidencePolicy
    retrieval_mode: RetrievalMode
    v9_target: V9Target
    condition: AtomConditionV2

    @model_validator(mode="after")
    def _validate_kind_condition_match(self) -> PlanAtomV2:
        if self.condition.type != self.kind:
            raise ValueError("Atom kind and condition.type must match.")
        return self


class PlanBranchV2(_PlanBase):
    all_of: list[str] = Field(min_length=1, max_length=MAX_ATOMS)


class PlanGroupV2(_PlanBase):
    id: str = Field(min_length=1, pattern=r"^[gp][1-9]\d*$")
    any_of: list[PlanBranchV2] = Field(min_length=1, max_length=MAX_BRANCHES_PER_GROUP)


class SharedActivityConstraintV2(_PlanBase):
    id: str = Field(min_length=1, pattern=r"^sa[1-9]\d*$")
    atom_ids: list[str] = Field(min_length=2, max_length=MAX_ATOMS)
    allowed_activity_kinds: list[Literal["experience", "project"]] = Field(min_length=1)
    source_spans: list[SourceSpanV2] = Field(min_length=1, max_length=MAX_SOURCE_SPANS_PER_ATOM)


class SemanticHintV2(_PlanBase):
    id: str = Field(min_length=1, pattern=r"^h[1-9]\d*$")
    text: str = Field(min_length=1)
    atom_ids: list[str] = Field(min_length=1)
    group_id: str = Field(min_length=1)
    branch_index: int = Field(ge=0)


class SearchPlanV2(_PlanBase):
    """Trusted, versioned V2 search plan shared across Python and Spring Boot."""

    schema_version: Literal["search_plan.v2"] = SEARCH_PLAN_SCHEMA_VERSION
    planner_model: str = Field(min_length=1)
    prompt_version: str = Field(min_length=1)
    normalization_rules_version: str = Field(min_length=1)
    query_language: QueryLanguage
    original_query: str = Field(min_length=1, max_length=1500)
    status: PlanStatus
    clarification: ClarificationV2 | None = None
    required_groups: list[PlanGroupV2] = Field(default_factory=list, max_length=MAX_REQUIRED_GROUPS)
    preference_groups: list[PlanGroupV2] = Field(default_factory=list, max_length=MAX_PREFERENCE_GROUPS)
    atoms: list[PlanAtomV2] = Field(default_factory=list, max_length=MAX_ATOMS)
    shared_activity_constraints: list[SharedActivityConstraintV2] = Field(default_factory=list)
    semantic_hints: list[SemanticHintV2] = Field(default_factory=list)

    @model_validator(mode="after")
    def _validate_plan_integrity(self) -> SearchPlanV2:
        if not self.original_query.strip():
            raise ValueError("original_query must not be blank.")

        if self.status == "needs_clarification":
            if self.clarification is None:
                raise ValueError("needs_clarification requires a clarification payload.")
            if (
                self.required_groups
                or self.preference_groups
                or self.atoms
                or self.shared_activity_constraints
                or self.semantic_hints
            ):
                raise ValueError(
                    "needs_clarification must not include executable criteria, groups, or semantic hints."
                )
            return self

        # status == "ready"
        if self.clarification is not None:
            raise ValueError("ready plan must not include a clarification payload.")
        if not self.required_groups:
            raise ValueError("ready plan must include at least one required group.")
        if not self.atoms:
            raise ValueError("ready plan must include at least one atom.")

        atom_ids = [atom.id for atom in self.atoms]
        if len(atom_ids) != len(set(atom_ids)):
            raise ValueError("Atom IDs must be unique.")
        atom_set = set(atom_ids)

        for atom in self.atoms:
            for span in atom.source_spans:
                if self.original_query[span.start : span.end] != span.text:
                    raise ValueError("Source span does not match original_query at the declared offsets.")

        group_ids: set[str] = set()
        group_branch_counts: dict[str, int] = {}
        referenced_atoms: set[str] = set()

        for expected_prefix, groups in (("g", self.required_groups), ("p", self.preference_groups)):
            for group in groups:
                if not group.id.startswith(expected_prefix):
                    raise ValueError(f"Group ID {group.id} has invalid prefix for its section.")
                if group.id in group_ids:
                    raise ValueError("Group IDs must be unique across required and preference groups.")
                group_ids.add(group.id)
                group_branch_counts[group.id] = len(group.any_of)
                for branch in group.any_of:
                    if len(branch.all_of) != len(set(branch.all_of)):
                        raise ValueError("Duplicate atom ID inside a single branch.")
                    for atom_id in branch.all_of:
                        if atom_id not in atom_set:
                            raise ValueError(f"Branch references unknown atom ID: {atom_id}")
                        referenced_atoms.add(atom_id)

        if referenced_atoms != atom_set:
            raise ValueError("Every atom must be reachable from at least one group branch.")

        sa_ids: set[str] = set()
        for constraint in self.shared_activity_constraints:
            if constraint.id in sa_ids:
                raise ValueError("Shared activity constraint IDs must be unique.")
            sa_ids.add(constraint.id)
            if len(constraint.atom_ids) != len(set(constraint.atom_ids)):
                raise ValueError("Shared activity constraint must reference distinct atom IDs.")
            for atom_id in constraint.atom_ids:
                if atom_id not in atom_set:
                    raise ValueError(f"Shared activity constraint references unknown atom ID: {atom_id}")
            for span in constraint.source_spans:
                if self.original_query[span.start : span.end] != span.text:
                    raise ValueError("Shared activity source span does not match original_query.")

        hint_ids: set[str] = set()
        for hint in self.semantic_hints:
            if hint.id in hint_ids:
                raise ValueError("Semantic hint IDs must be unique.")
            hint_ids.add(hint.id)
            if hint.group_id not in group_branch_counts:
                raise ValueError(f"Semantic hint references unknown group ID: {hint.group_id}")
            if hint.branch_index >= group_branch_counts[hint.group_id]:
                raise ValueError("Semantic hint branch_index out of range.")
            for atom_id in hint.atom_ids:
                if atom_id not in atom_set:
                    raise ValueError(f"Semantic hint references unknown atom ID: {atom_id}")

        return self


def search_plan_v2_json_schema() -> dict[str, Any]:
    """Return JSON Schema for the compiled SearchPlanV2 wire contract."""
    return SearchPlanV2.model_json_schema()
