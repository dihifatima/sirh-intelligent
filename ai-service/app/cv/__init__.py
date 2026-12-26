"""Phase A — CV ingestion, source validation, normalization, and passage chunking."""

from app.core.config import (
    CVExtractionVersion,
    CvConfigurationError,
    CvExtractionSettings,
    DEFAULT_CV_EXTRACTION_VERSION,
    DEFAULT_CV_V2_MAX_TOKENS,
    DEFAULT_CV_V2_MODEL,
    MAX_CV_V2_MAX_TOKENS,
    MIN_CV_V2_MAX_TOKENS,
    load_cv_extraction_settings,
)
from app.normalization.models import (
    ActivityKind,
    EvidenceRef,
    ExperienceBounds,
    NORMALIZATION_RULES_VERSION,
    NORMALIZATION_VERSION,
    NormalizationIssue,
    NormalizedProfileV1,
)

from .adapter import (
    V2AnalysisResult,
    adapt_v2_to_legacy_profile,
    extract_profile_v2,
    re_normalize_stored_draft,
    resolve_current_residence_city,
)
from .extractor import V2ExtractionResult, build_v2_wire_schema, extract_v2_draft
from .normalizer import calculate_experience, normalize_profile_v2, resolve_draft_pointer
from .passages import SEARCH_SECTIONS, build_passages, split_text
from .schemas import (
    CertificationDraftV2,
    EducationDraftV2,
    EvidenceFact,
    ExperienceDraftV2,
    LanguageDraftV2,
    ProfileDraftV2,
    ProjectDraftV2,
    SectionDraftV2,
    SectionKindV2,
    StrictV2Model,
    profile_draft_v2_json_schema,
)
from .validator import ExtractionValidationError, validate_extraction_references

__all__ = [
    "ActivityKind",
    "CVExtractionVersion",
    "CertificationDraftV2",
    "CvConfigurationError",
    "CvExtractionSettings",
    "DEFAULT_CV_EXTRACTION_VERSION",
    "DEFAULT_CV_V2_MAX_TOKENS",
    "DEFAULT_CV_V2_MODEL",
    "EducationDraftV2",
    "EvidenceFact",
    "EvidenceRef",
    "ExperienceBounds",
    "ExperienceDraftV2",
    "ExtractionValidationError",
    "LanguageDraftV2",
    "MAX_CV_V2_MAX_TOKENS",
    "MIN_CV_V2_MAX_TOKENS",
    "NORMALIZATION_RULES_VERSION",
    "NORMALIZATION_VERSION",
    "NormalizationIssue",
    "NormalizedProfileV1",
    "ProfileDraftV2",
    "ProjectDraftV2",
    "SEARCH_SECTIONS",
    "SectionDraftV2",
    "SectionKindV2",
    "StrictV2Model",
    "V2AnalysisResult",
    "V2ExtractionResult",
    "adapt_v2_to_legacy_profile",
    "build_passages",
    "build_v2_wire_schema",
    "calculate_experience",
    "extract_profile_v2",
    "extract_v2_draft",
    "load_cv_extraction_settings",
    "normalize_profile_v2",
    "profile_draft_v2_json_schema",
    "re_normalize_stored_draft",
    "resolve_current_residence_city",
    "resolve_draft_pointer",
    "split_text",
    "validate_extraction_references",
]
