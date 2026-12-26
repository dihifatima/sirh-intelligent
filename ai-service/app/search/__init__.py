"""Phase B — Recruiter search planning, query embeddings, and candidate verification."""

from app.core.config import (
    DEFAULT_SEARCH_V2_MAX_TOKENS,
    DEFAULT_SEARCH_V2_MODEL,
    SearchV2ConfigurationError,
    SearchV2Settings,
    load_search_v2_settings,
)

from .planning import (
    EmbedSearchV2Request,
    PlanAtomV2,
    SEARCH_PLAN_SCHEMA_VERSION,
    SearchPlanDraftV2,
    SearchPlanExecutionResult,
    SearchPlanV2,
    embed_search_hints_v2,
    prepare_search_plan_v2,
)
from .verification import (
    VERIFICATION_V2_PROMPT_VERSION,
    VERIFICATION_V2_SCHEMA_VERSION,
    VerifyCandidateV2Request,
    VerifyCandidateV2Response,
    verify_candidate_v2,
)

__all__ = [
    "DEFAULT_SEARCH_V2_MAX_TOKENS",
    "DEFAULT_SEARCH_V2_MODEL",
    "EmbedSearchV2Request",
    "PlanAtomV2",
    "SEARCH_PLAN_SCHEMA_VERSION",
    "SearchPlanDraftV2",
    "SearchPlanExecutionResult",
    "SearchPlanV2",
    "SearchV2ConfigurationError",
    "SearchV2Settings",
    "VERIFICATION_V2_PROMPT_VERSION",
    "VERIFICATION_V2_SCHEMA_VERSION",
    "VerifyCandidateV2Request",
    "VerifyCandidateV2Response",
    "embed_search_hints_v2",
    "load_search_v2_settings",
    "prepare_search_plan_v2",
    "verify_candidate_v2",
]
