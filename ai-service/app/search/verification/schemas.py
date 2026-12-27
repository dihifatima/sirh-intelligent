"""Typed Pydantic v2 contracts for STEP 08 selective, evidence-grounded verification.

Separates:
1. ``ModelVerificationDraftV2`` — strict OpenRouter LLM output schema (criterion
   assessments + literal quotes against known evidence IDs only; never page numbers,
   durations, rankings, or final candidate acceptance).
2. ``VerifyCandidateV2Request`` / ``VerifyCandidateV2Response`` — internal private
   wire contract between Spring Boot and FastAPI ``POST /verify-candidate-v2``.
"""

from __future__ import annotations

from datetime import date
from typing import Any, Literal

from pydantic import BaseModel, ConfigDict, Field, model_validator

from app.search.planning.schemas import CriterionKind, SearchPlanV2

VERIFICATION_V2_SCHEMA_VERSION: Literal["verification.v2"] = "verification.v2"
VERIFICATION_V2_PROMPT_VERSION = "2026-12-27.v1"

AtomVerdict = Literal["satisfied", "not_established", "uncertain"]
DecisionMethod = Literal[
    "deterministic",
    "model_assisted",
    "skipped_short_circuit",
    "unassessed_preference",
    "deferred_budget",
    "unresolved_no_evidence",
    "technical_error",
]
CandidateFinalStatus = Literal[
    "matched",
    "needs_review",
    "partial_match",
    "not_matched",
    "incomplete",
]
OperationalStatus = Literal[
    "completed",
    "deferred_budget",
    "technical_error",
    "stale_revision",
    "not_found",
    "unauthorized",
    "unprocessed",
]
VerificationErrorCategory = Literal[
    "provider_timeout",
    "provider_rate_limit",
    "provider_http_error",
    "provider_refusal",
    "provider_length_cutoff",
    "provider_transport_error",
    "invalid_model_output",
    "citation_validation_failed",
    "budget_exhausted_before_correction",
    "invalid_candidate_data",
]


# ---------------------------------------------------------------------------
# 1. Strict LLM-facing output schema (explicit keys -> OpenRouter strict mode)
# ---------------------------------------------------------------------------


class _StrictDraftBase(BaseModel):
    model_config = ConfigDict(extra="forbid", strict=True)


class ModelEvidenceClaimV2(_StrictDraftBase):
    evidence_id: str
    quote: str


class ModelAtomAssessmentV2(_StrictDraftBase):
    criterion_id: str
    status: AtomVerdict
    reason: str
    demonstrated_action: str | None
    evidence: list[ModelEvidenceClaimV2]


class ModelVerificationDraftV2(_StrictDraftBase):
    """Strict structured output returned by DeepSeek V4.1 Flash for one candidate."""

    assessments: list[ModelAtomAssessmentV2]


def verification_v2_model_json_schema() -> dict[str, Any]:
    """Return strict JSON Schema for OpenRouter structured output."""
    return ModelVerificationDraftV2.model_json_schema()


# ---------------------------------------------------------------------------
# 2. Internal wire contract (Spring Boot <-> FastAPI POST /verify-candidate-v2)
# ---------------------------------------------------------------------------


class _StrictWireBase(BaseModel):
    model_config = ConfigDict(extra="forbid")


class EvidenceReferenceV2(_StrictWireBase):
    """Server-grounded evidence reference backed by original CV provenance."""

    evidence_id: str = Field(min_length=1)
    section: str = Field(min_length=1)
    activity_id: str | None = None
    activity_kind: Literal["experience", "project"] | None = None
    relationship: str | None = None
    block_ids: list[int] = Field(default_factory=list)
    pages: list[int] = Field(default_factory=list)
    draft_pointer: str | None = None
    quote: str = Field(min_length=1)

    @model_validator(mode="after")
    def _validate_quote(self) -> EvidenceReferenceV2:
        if not self.quote.strip():
            raise ValueError("Evidence quote must not be whitespace-only.")
        return self


class DurationAuditV2(_StrictWireBase):
    """Deterministic Step 03 calendar-month bounds audit attached to duration atoms."""

    as_of: date
    guaranteed_months: int = Field(ge=0)
    known_possible_months: int = Field(ge=0)
    possible_months: int | None = Field(default=None, ge=0)
    completeness: Literal["no_qualifying_evidence", "complete", "incomplete"]
    comparison: Literal["eq", "gte", "gt", "lte", "lt"]
    threshold_months: int = Field(ge=0)
    included_activity_ids: list[str] = Field(default_factory=list)
    unresolved_activity_ids: list[str] = Field(default_factory=list)
    excluded_activity_ids: list[str] = Field(default_factory=list)
    subject_limitation: str | None = None


class AtomVerificationResultV2(_StrictWireBase):
    """Auditable per-atom verification outcome."""

    atom_id: str = Field(min_length=1)
    kind: CriterionKind
    verdict: AtomVerdict | None = None
    decision_method: DecisionMethod
    reason_code: str = Field(min_length=1)
    explanation: str = Field(min_length=1, max_length=600)
    evidence: list[EvidenceReferenceV2] = Field(default_factory=list)
    duration_audit: DurationAuditV2 | None = None
    witness_activity_ids: list[str] = Field(default_factory=list)

    @model_validator(mode="after")
    def _validate_atom_invariants(self) -> AtomVerificationResultV2:
        if self.verdict == "satisfied" and not self.evidence and self.reason_code != "exclusion_supported":
            raise ValueError("Satisfied positive atom must carry traceable evidence.")
        if self.decision_method in ("deterministic", "model_assisted") and self.verdict is None:
            raise ValueError("Completed deterministic/model-assisted atom requires a verdict.")
        if self.decision_method in (
            "skipped_short_circuit",
            "unassessed_preference",
            "deferred_budget",
            "technical_error",
        ) and self.verdict is not None:
            raise ValueError("Skipped, deferred, unassessed, or failed atoms must not carry an evidence verdict.")
        return self


class SharedActivityVerificationV2(_StrictWireBase):
    """Joint per-activity evaluation for a Step 05 SharedActivityConstraintV2."""

    constraint_id: str = Field(min_length=1)
    atom_ids: list[str] = Field(min_length=2)
    verdict: AtomVerdict | None = None
    reason_code: str = Field(min_length=1)
    witness_activity_ids: list[str] = Field(default_factory=list)
    explanation: str = Field(min_length=1, max_length=600)


class BranchVerificationV2(_StrictWireBase):
    """Evaluation of one conjunctive (all_of) branch inside a group."""

    branch_index: int = Field(ge=0)
    atom_ids: list[str] = Field(min_length=1)
    verdict: AtomVerdict | None = None
    complete: bool
    skipped: bool = False


class GroupVerificationV2(_StrictWireBase):
    """Evaluation of one disjunctive (any_of) required or preference group."""

    group_id: str = Field(min_length=1)
    preference: bool
    verdict: AtomVerdict | None = None
    complete: bool
    assessed: bool
    branches: list[BranchVerificationV2] = Field(min_length=1)


class SqlAtomHintV2(_StrictWireBase):
    """Compact Step 06 SQL retrieval lead (navigation hint only, never authoritative)."""

    state: Literal["SUPPORTED", "UNKNOWN", "CONTRADICTED"]
    reason_code: str | None = None
    evidence_refs: list[str] = Field(default_factory=list)


class SemanticPassageHintV2(_StrictWireBase):
    """Compact Step 07 winning passage lead (navigation hint only, never proof)."""

    section: str | None = None
    winning_hint_id: str | None = None
    winning_atom_ids: list[str] = Field(default_factory=list)
    block_ids: list[int] = Field(default_factory=list)


class VerifyCandidateV2Request(_StrictWireBase):
    """Single-candidate verification request (strict candidate isolation)."""

    candidate_id: int = Field(ge=1)
    plan: SearchPlanV2
    as_of: date
    profile: dict[str, Any]
    blocks: list[dict[str, Any]] = Field(default_factory=list)
    facts_reliable: bool = True
    facts_missing: bool = False
    sql_atom_hints: dict[str, SqlAtomHintV2] = Field(default_factory=dict)
    semantic_hint: SemanticPassageHintV2 | None = None
    allow_ai: bool = True
    max_paid_attempts: int = Field(default=2, ge=0, le=2)
    max_evidence_chars: int = Field(default=12000, ge=500, le=40000)
    correction_feedback: str | None = Field(default=None, max_length=1000)

    @model_validator(mode="after")
    def _validate_ready_plan(self) -> VerifyCandidateV2Request:
        if self.plan.status != "ready":
            raise ValueError("VerifyCandidateV2Request requires a ready SearchPlanV2.")
        return self


class VerifyCandidateV2Response(_StrictWireBase):
    """Single-candidate verification response returned by FastAPI POST /verify-candidate-v2."""

    schema_version: Literal["verification.v2"] = VERIFICATION_V2_SCHEMA_VERSION
    prompt_version: str = VERIFICATION_V2_PROMPT_VERSION
    verification_model: str | None = None
    candidate_id: int = Field(ge=1)
    as_of: date
    operational_status: OperationalStatus
    final_status: CandidateFinalStatus | None = None
    assessment_complete: bool
    needs_ai_review: bool = False
    pending_ai_atom_ids: list[str] = Field(default_factory=list)
    satisfied_required_groups: int = Field(default=0, ge=0)
    total_required_groups: int = Field(default=0, ge=0)
    satisfied_preference_groups: int = Field(default=0, ge=0)
    assessed_preference_groups: int = Field(default=0, ge=0)
    total_preference_groups: int = Field(default=0, ge=0)
    atom_results: list[AtomVerificationResultV2] = Field(default_factory=list)
    shared_activity_results: list[SharedActivityVerificationV2] = Field(default_factory=list)
    required_group_results: list[GroupVerificationV2] = Field(default_factory=list)
    preference_group_results: list[GroupVerificationV2] = Field(default_factory=list)
    evidence_truncated: bool = False
    omitted_evidence_ids: list[str] = Field(default_factory=list)
    paid_model_attempts: int = Field(default=0, ge=0, le=2)
    correction_attempts: int = Field(default=0, ge=0, le=1)
    retryable_validation_failure: bool = False
    sanitized_retry_feedback: str | None = None
    error_category: VerificationErrorCategory | None = None
    error_message: str | None = None
    usage: dict[str, int] = Field(default_factory=dict)
    elapsed_ms: int = Field(default=0, ge=0)

    @model_validator(mode="after")
    def _validate_status_separation(self) -> VerifyCandidateV2Response:
        if self.operational_status != "completed" and self.final_status is not None:
            raise ValueError("Non-completed operational status must not emit a candidate final_status.")
        if self.operational_status == "completed" and self.final_status is None:
            raise ValueError("Completed verification must emit a candidate final_status.")
        return self
