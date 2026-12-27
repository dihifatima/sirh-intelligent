import { CandidateApiError } from "./candidates-api";
import { csrfHeaders, notifySessionExpired } from "./conseiller-auth-api";

export interface ClarificationAnswerV2 {
  reason_code: string;
  question: string;
  selected_option: string;
  option_value?: string | null;
}

export interface SearchV2Request {
  query: string;
  clarifications?: ClarificationAnswerV2[];
  forceReady?: boolean;
  asOf?: string;
  page?: number;
  size?: number;
  sqlWindow?: number;
  semanticWindow?: number;
  rrfK?: number;
  maxCandidatesToVerify?: number;
  maxPaidModelCalls?: number;
  maxConcurrency?: number;
  allowCorrectionRetry?: boolean;
  maxEvidenceChars?: number;
}

export interface SourceSpanV2 {
  text: string;
  start: number;
  end: number;
}

export interface ClarificationOptionV2 {
  label: string;
  value: string | null;
}

export interface ClarificationV2 {
  reason_code: string;
  question: string;
  options: string[];
  structured_options?: ClarificationOptionV2[];
}

export interface PlanBranchV2 {
  all_of: string[];
}

export interface PlanGroupV2 {
  id: string;
  any_of: PlanBranchV2[];
}

export interface SharedActivityConstraintV2 {
  id: string;
  atom_ids: string[];
  allowed_activity_kinds: string[];
  source_spans: SourceSpanV2[];
}

export interface SemanticHintV2 {
  id: string;
  text: string;
  atom_ids: string[];
  group_id: string;
  branch_index: number;
}

export type CriterionKindV2 =
  | "residence"
  | "role"
  | "skill"
  | "experience_duration"
  | "language"
  | "education"
  | "certification"
  | "semantic_capability";

export interface PlanAtomV2 {
  id: string;
  kind: CriterionKindV2;
  polarity: "positive" | "exclude";
  source_spans: SourceSpanV2[];
  evidence_policy: string;
  retrieval_mode: string;
  v9_target: string;
  condition: Record<string, unknown>;
}

export interface SearchPlanV2 {
  schema_version: string;
  planner_model: string;
  prompt_version: string;
  normalization_rules_version: string;
  query_language: "fr" | "en";
  original_query: string;
  status: "ready" | "needs_clarification";
  clarification: ClarificationV2 | null;
  required_groups: PlanGroupV2[];
  preference_groups: PlanGroupV2[];
  atoms: PlanAtomV2[];
  shared_activity_constraints: SharedActivityConstraintV2[];
  semantic_hints: SemanticHintV2[];
}

export interface EvidenceReferenceV2 {
  evidence_id: string;
  section: string;
  activity_id: string | null;
  activity_kind: "experience" | "project" | null;
  relationship: string | null;
  block_ids: number[];
  pages: number[];
  draft_pointer: string | null;
  quote: string;
}

export interface DurationAuditV2 {
  as_of: string;
  guaranteed_months: number;
  known_possible_months: number;
  possible_months: number | null;
  completeness: "no_qualifying_evidence" | "complete" | "incomplete";
  comparison: "eq" | "gte" | "gt" | "lte" | "lt";
  threshold_months: number;
  included_activity_ids: string[];
  unresolved_activity_ids: string[];
  excluded_activity_ids: string[];
  subject_limitation: string | null;
}

export type AtomVerdictV2 = "satisfied" | "not_established" | "uncertain";
export type DecisionMethodV2 =
  | "deterministic"
  | "model_assisted"
  | "skipped_short_circuit"
  | "unassessed_preference"
  | "deferred_budget"
  | "unresolved_no_evidence"
  | "technical_error";

export interface AtomResultV2 {
  atom_id: string;
  kind: CriterionKindV2;
  verdict: AtomVerdictV2 | null;
  decision_method: DecisionMethodV2;
  reason_code: string;
  explanation: string;
  evidence: EvidenceReferenceV2[];
  duration_audit: DurationAuditV2 | null;
  witness_activity_ids: string[];
}

export interface SharedActivityResultV2 {
  constraint_id: string;
  atom_ids: string[];
  verdict: AtomVerdictV2 | null;
  reason_code: string;
  witness_activity_ids: string[];
  explanation: string;
}

export interface BranchResultV2 {
  branch_index: number;
  atom_ids: string[];
  verdict: AtomVerdictV2 | null;
  complete: boolean;
  skipped: boolean;
}

export interface GroupResultV2 {
  group_id: string;
  preference: boolean;
  verdict: AtomVerdictV2 | null;
  complete: boolean;
  assessed: boolean;
  branches: BranchResultV2[];
}

export type OperationalStatusV2 =
  | "completed"
  | "deferred_budget"
  | "technical_error"
  | "stale_revision"
  | "not_found"
  | "unauthorized"
  | "unprocessed";

export type CandidateFinalStatusV2 =
  | "matched"
  | "needs_review"
  | "partial_match"
  | "not_matched"
  | "incomplete";

export interface VerifiedCandidateEntryV2 {
  candidateId: number;
  candidateName: string | null;
  candidateCity: string | null;
  fusedPosition: number;
  rrfScore: number;
  sqlRank: number | null;
  semanticRank: number | null;
  retrievedBySql: boolean;
  retrievedBySemantic: boolean;
  operationalStatus: OperationalStatusV2;
  finalStatus: CandidateFinalStatusV2 | null;
  assessmentComplete: boolean;
  satisfiedRequiredGroups: number;
  totalRequiredGroups: number;
  satisfiedPreferenceGroups: number;
  assessedPreferenceGroups: number;
  totalPreferenceGroups: number;
  evidenceTruncated: boolean;
  omittedEvidenceIds: string[];
  paidModelAttempts: number;
  correctionAttempts: number;
  errorCategory: string | null;
  errorMessage: string | null;
  atomResults: AtomResultV2[];
  sharedActivityResults: SharedActivityResultV2[];
  requiredGroupResults: GroupResultV2[];
  preferenceGroupResults: GroupResultV2[];
}

export interface MatchedPageV2 {
  items: VerifiedCandidateEntryV2[];
  page: number;
  size: number;
  totalElements: number;
  totalPages: number;
  hasNext: boolean;
  nextPage: number | null;
}

export interface RetrievalCoverageV2 {
  sqlSourceTotal: number;
  sqlWindowSize: number;
  sqlWindowReturned: number;
  sqlTruncated: boolean;
  semanticSourceTotal: number;
  semanticWindowSize: number;
  semanticWindowReturned: number;
  semanticTruncated: boolean;
  candidatesWithoutCompatiblePassages: number;
  unionSize: number;
  rrfK: number;
}

export interface VerificationCoverageV2 {
  shortlistSize: number;
  selectedForVerification: number;
  inspectedCount: number;
  fullyEvaluatedCount: number;
  deterministicOnlyCount: number;
  modelAssistedCount: number;
  matchedCount: number;
  needsReviewCount: number;
  partialMatchCount: number;
  notMatchedCount: number;
  incompleteCount: number;
  failedCount: number;
  deferredBudgetCount: number;
  staleOrMissingCount: number;
  unauthorizedCount: number;
  unprocessedCount: number;
  verificationComplete: boolean;
  preferenceCoverageUniform: boolean;
}

export interface SearchV2Telemetry {
  plannerCalls: number;
  embeddingBatchCalls: number;
  dbEvidenceBatchQueries: number;
  pythonVerificationRequests: number;
  paidVerificationAttempts: number;
  correctionAttempts: number;
  timeouts: number;
  promptTokens: number;
  completionTokens: number;
  totalTokens: number;
  elapsedMs: number;
}

export type OverallSearchStatusV2 =
  | "MATCHES_FOUND"
  | "NO_VERIFIED_MATCH_IN_WINDOW"
  | "CLARIFICATION_REQUIRED"
  | "RETRIEVAL_UNAVAILABLE"
  | "EMPTY_SHORTLIST";

export interface VerifiedSearchV2Result {
  schemaVersion: string;
  referenceDate: string;
  overallStatus: OverallSearchStatusV2;
  plan: SearchPlanV2 | null;
  clarification: ClarificationV2 | null;
  diagnosticMessage: string | null;
  retrievalCoverage: RetrievalCoverageV2;
  verificationCoverage: VerificationCoverageV2;
  telemetry: SearchV2Telemetry;
  matchedPage: MatchedPageV2;
  allMatched: VerifiedCandidateEntryV2[];
  needsReview: VerifiedCandidateEntryV2[];
  partialMatches: VerifiedCandidateEntryV2[];
  notMatched: VerifiedCandidateEntryV2[];
  incomplete: VerifiedCandidateEntryV2[];
  operationalIssues: VerifiedCandidateEntryV2[];
  unprocessedCandidateIds: number[];
}

const VALID_OVERALL_STATUSES = new Set<OverallSearchStatusV2>([
  "MATCHES_FOUND",
  "NO_VERIFIED_MATCH_IN_WINDOW",
  "CLARIFICATION_REQUIRED",
  "RETRIEVAL_UNAVAILABLE",
  "EMPTY_SHORTLIST",
]);

export async function searchV2(
  request: SearchV2Request,
  fetcher: typeof fetch = fetch,
): Promise<VerifiedSearchV2Result> {
  let response: Response;
  try {
    response = await fetcher("/api/candidates/search/v2", {
      method: "POST",
      cache: "no-store",
      signal: AbortSignal.timeout(200000),
      headers: {
        "Content-Type": "application/json",
        Accept: "application/json",
        ...csrfHeaders(),
      },
      body: JSON.stringify(request),
    });
  } catch (error) {
    const timeout = error instanceof Error && error.name === "TimeoutError";
    throw new CandidateApiError(
      timeout ? 504 : 503,
      timeout
        ? "La vérification V2 prend trop de temps. Réessayez."
        : "Recherche hybride V2 indisponible.",
    );
  }
  if (!response.ok) {
    if (response.status === 401) notifySessionExpired();
    const body = (await response.json().catch(() => null)) as { error?: string } | null;
    throw new CandidateApiError(
      response.status,
      body?.error || `Erreur de recherche V2 (HTTP ${response.status}).`,
    );
  }
  const body = (await response.json().catch(() => null)) as VerifiedSearchV2Result | null;
  if (
    !body ||
    body.schemaVersion !== "verification.v2" ||
    !VALID_OVERALL_STATUSES.has(body.overallStatus) ||
    !body.matchedPage ||
    !Array.isArray(body.allMatched) ||
    !Array.isArray(body.needsReview) ||
    !Array.isArray(body.partialMatches) ||
    !Array.isArray(body.notMatched) ||
    !Array.isArray(body.operationalIssues)
  ) {
    throw new CandidateApiError(502, "Réponse de recherche V2 invalide.");
  }
  return body;
}
