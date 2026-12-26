"""Phase B2 — Deterministic and selective AI candidate verification."""

from .ai_verifier import verify_candidate_v2
from .deterministic import run_deterministic_verification
from .evidence_catalog import build_candidate_evidence_catalog
from .group_evaluator import (
    derive_final_status_from_groups,
    eval_and,
    eval_or,
    evaluate_groups_and_status,
)
from .schemas import (
    VERIFICATION_V2_PROMPT_VERSION,
    VERIFICATION_V2_SCHEMA_VERSION,
    VerifyCandidateV2Request,
    VerifyCandidateV2Response,
)

__all__ = [
    "VERIFICATION_V2_PROMPT_VERSION",
    "VERIFICATION_V2_SCHEMA_VERSION",
    "VerifyCandidateV2Request",
    "VerifyCandidateV2Response",
    "build_candidate_evidence_catalog",
    "derive_final_status_from_groups",
    "eval_and",
    "eval_or",
    "evaluate_groups_and_status",
    "run_deterministic_verification",
    "verify_candidate_v2",
]
