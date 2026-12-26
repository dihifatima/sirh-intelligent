package ma.sirh.backend.search.v2.verification;

import com.fasterxml.jackson.annotation.JsonFormat;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.JsonNode;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import ma.sirh.backend.search.v2.planning.SearchPlanV2;

/**
 * Strict wire DTOs for FastAPI private endpoint {@code POST /verify-candidate-v2}.
 *
 * <p>Mirrors {@code ai-service/app/search_v2/verification_models.py} 1:1 and enforces
 * strict client-side validation of candidate correlation, known IDs, allowed verdicts,
 * traceable evidence, and group-to-status truth table consistency before Spring exposes
 * any result.</p>
 */
public final class VerificationV2WireModels {
    public static final String EXPECTED_SCHEMA_VERSION = "verification.v2";

    private static final Set<String> VALID_VERDICTS = Set.of("satisfied", "not_established", "uncertain");
    private static final Set<String> VALID_DECISION_METHODS = Set.of(
            "deterministic", "model_assisted", "skipped_short_circuit",
            "unassessed_preference", "deferred_budget", "unresolved_no_evidence", "technical_error");
    private static final Set<String> VALID_FINAL_STATUSES = Set.of(
            "matched", "needs_review", "partial_match", "not_matched", "incomplete");
    private static final Set<String> VALID_OPERATIONAL_STATUSES = Set.of(
            "completed", "deferred_budget", "technical_error",
            "stale_revision", "not_found", "unauthorized", "unprocessed");

    private VerificationV2WireModels() {}

    @JsonIgnoreProperties(ignoreUnknown = false)
    public record SqlAtomHint(
            @JsonProperty("state") String state,
            @JsonProperty("reason_code") String reasonCode,
            @JsonProperty("evidence_refs") List<String> evidenceRefs) {}

    @JsonIgnoreProperties(ignoreUnknown = false)
    public record SemanticPassageHint(
            @JsonProperty("section") String section,
            @JsonProperty("winning_hint_id") String winningHintId,
            @JsonProperty("winning_atom_ids") List<String> winningAtomIds,
            @JsonProperty("block_ids") List<Integer> blockIds) {}

    @JsonIgnoreProperties(ignoreUnknown = false)
    public record VerifyRequest(
            @JsonProperty("candidate_id") long candidateId,
            @JsonProperty("plan") SearchPlanV2 plan,
            @JsonProperty("as_of") @JsonFormat(shape = JsonFormat.Shape.STRING, pattern = "yyyy-MM-dd") LocalDate asOf,
            @JsonProperty("profile") JsonNode profile,
            @JsonProperty("blocks") JsonNode blocks,
            @JsonProperty("facts_reliable") boolean factsReliable,
            @JsonProperty("facts_missing") boolean factsMissing,
            @JsonProperty("sql_atom_hints") Map<String, SqlAtomHint> sqlAtomHints,
            @JsonProperty("semantic_hint") SemanticPassageHint semanticHint,
            @JsonProperty("allow_ai") boolean allowAi,
            @JsonProperty("max_paid_attempts") int maxPaidAttempts,
            @JsonProperty("max_evidence_chars") int maxEvidenceChars,
            @JsonProperty("correction_feedback") String correctionFeedback) {}

    @JsonIgnoreProperties(ignoreUnknown = false)
    public record EvidenceReference(
            @JsonProperty("evidence_id") String evidenceId,
            @JsonProperty("section") String section,
            @JsonProperty("activity_id") String activityId,
            @JsonProperty("activity_kind") String activityKind,
            @JsonProperty("relationship") String relationship,
            @JsonProperty("block_ids") List<Integer> blockIds,
            @JsonProperty("pages") List<Integer> pages,
            @JsonProperty("draft_pointer") String draftPointer,
            @JsonProperty("quote") String quote) {}

    @JsonIgnoreProperties(ignoreUnknown = false)
    public record DurationAudit(
            @JsonProperty("as_of") @JsonFormat(shape = JsonFormat.Shape.STRING, pattern = "yyyy-MM-dd") LocalDate asOf,
            @JsonProperty("guaranteed_months") int guaranteedMonths,
            @JsonProperty("known_possible_months") int knownPossibleMonths,
            @JsonProperty("possible_months") Integer possibleMonths,
            @JsonProperty("completeness") String completeness,
            @JsonProperty("comparison") String comparison,
            @JsonProperty("threshold_months") int thresholdMonths,
            @JsonProperty("included_activity_ids") List<String> includedActivityIds,
            @JsonProperty("unresolved_activity_ids") List<String> unresolvedActivityIds,
            @JsonProperty("excluded_activity_ids") List<String> excludedActivityIds,
            @JsonProperty("subject_limitation") String subjectLimitation) {}

    @JsonIgnoreProperties(ignoreUnknown = false)
    public record AtomResult(
            @JsonProperty("atom_id") String atomId,
            @JsonProperty("kind") String kind,
            @JsonProperty("verdict") String verdict,
            @JsonProperty("decision_method") String decisionMethod,
            @JsonProperty("reason_code") String reasonCode,
            @JsonProperty("explanation") String explanation,
            @JsonProperty("evidence") List<EvidenceReference> evidence,
            @JsonProperty("duration_audit") DurationAudit durationAudit,
            @JsonProperty("witness_activity_ids") List<String> witnessActivityIds) {}

    @JsonIgnoreProperties(ignoreUnknown = false)
    public record SharedActivityResult(
            @JsonProperty("constraint_id") String constraintId,
            @JsonProperty("atom_ids") List<String> atomIds,
            @JsonProperty("verdict") String verdict,
            @JsonProperty("reason_code") String reasonCode,
            @JsonProperty("witness_activity_ids") List<String> witnessActivityIds,
            @JsonProperty("explanation") String explanation) {}

    @JsonIgnoreProperties(ignoreUnknown = false)
    public record BranchResult(
            @JsonProperty("branch_index") int branchIndex,
            @JsonProperty("atom_ids") List<String> atomIds,
            @JsonProperty("verdict") String verdict,
            @JsonProperty("complete") boolean complete,
            @JsonProperty("skipped") boolean skipped) {}

    @JsonIgnoreProperties(ignoreUnknown = false)
    public record GroupResult(
            @JsonProperty("group_id") String groupId,
            @JsonProperty("preference") boolean preference,
            @JsonProperty("verdict") String verdict,
            @JsonProperty("complete") boolean complete,
            @JsonProperty("assessed") boolean assessed,
            @JsonProperty("branches") List<BranchResult> branches) {}

    @JsonIgnoreProperties(ignoreUnknown = false)
    public record VerifyResponse(
            @JsonProperty("schema_version") String schemaVersion,
            @JsonProperty("prompt_version") String promptVersion,
            @JsonProperty("verification_model") String verificationModel,
            @JsonProperty("candidate_id") long candidateId,
            @JsonProperty("as_of") @JsonFormat(shape = JsonFormat.Shape.STRING, pattern = "yyyy-MM-dd") LocalDate asOf,
            @JsonProperty("operational_status") String operationalStatus,
            @JsonProperty("final_status") String finalStatus,
            @JsonProperty("assessment_complete") boolean assessmentComplete,
            @JsonProperty("needs_ai_review") boolean needsAiReview,
            @JsonProperty("pending_ai_atom_ids") List<String> pendingAiAtomIds,
            @JsonProperty("satisfied_required_groups") int satisfiedRequiredGroups,
            @JsonProperty("total_required_groups") int totalRequiredGroups,
            @JsonProperty("satisfied_preference_groups") int satisfiedPreferenceGroups,
            @JsonProperty("assessed_preference_groups") int assessedPreferenceGroups,
            @JsonProperty("total_preference_groups") int totalPreferenceGroups,
            @JsonProperty("atom_results") List<AtomResult> atomResults,
            @JsonProperty("shared_activity_results") List<SharedActivityResult> sharedActivityResults,
            @JsonProperty("required_group_results") List<GroupResult> requiredGroupResults,
            @JsonProperty("preference_group_results") List<GroupResult> preferenceGroupResults,
            @JsonProperty("evidence_truncated") boolean evidenceTruncated,
            @JsonProperty("omitted_evidence_ids") List<String> omittedEvidenceIds,
            @JsonProperty("paid_model_attempts") int paidModelAttempts,
            @JsonProperty("correction_attempts") int correctionAttempts,
            @JsonProperty("retryable_validation_failure") boolean retryableValidationFailure,
            @JsonProperty("sanitized_retry_feedback") String sanitizedRetryFeedback,
            @JsonProperty("error_category") String errorCategory,
            @JsonProperty("error_message") String errorMessage,
            @JsonProperty("usage") Map<String, Integer> usage,
            @JsonProperty("elapsed_ms") int elapsedMs) {

        /**
         * Validate response integrity against the original candidate ID, pinned as_of,
         * and validated SearchPlanV2 before Spring exposes any result.
         */
        public void validateAgainstRequest(long expectedCandidateId, LocalDate expectedAsOf, SearchPlanV2 plan) {
            if (!EXPECTED_SCHEMA_VERSION.equals(schemaVersion)) {
                throw new IllegalArgumentException("Unsupported verification schema_version: " + schemaVersion);
            }
            if (candidateId != expectedCandidateId) {
                throw new IllegalArgumentException(
                        "Candidate correlation mismatch: expected " + expectedCandidateId + ", got " + candidateId);
            }
            if (!expectedAsOf.equals(asOf)) {
                throw new IllegalArgumentException("Reference date as_of mismatch in verification response");
            }
            if (operationalStatus == null || !VALID_OPERATIONAL_STATUSES.contains(operationalStatus)) {
                throw new IllegalArgumentException("Invalid operational_status: " + operationalStatus);
            }
            if ("completed".equals(operationalStatus)) {
                if (finalStatus == null || !VALID_FINAL_STATUSES.contains(finalStatus)) {
                    throw new IllegalArgumentException("Completed response requires valid final_status");
                }
            } else if (finalStatus != null) {
                throw new IllegalArgumentException(
                        "Non-completed operational_status must not emit final_status");
            }
            if (paidModelAttempts < 0 || paidModelAttempts > 2 || correctionAttempts < 0 || correctionAttempts > 1) {
                throw new IllegalArgumentException("Invalid paid/correction attempt counts");
            }

            Set<String> expectedAtoms = new HashSet<>();
            for (SearchPlanV2.Atom a : plan.atoms()) {
                expectedAtoms.add(a.id());
            }
            if (atomResults == null || atomResults.size() != expectedAtoms.size()) {
                throw new IllegalArgumentException("Atom verification coverage mismatch");
            }
            Set<String> seenAtoms = new HashSet<>();
            for (AtomResult ar : atomResults) {
                if (ar == null || ar.atomId() == null || !expectedAtoms.contains(ar.atomId())
                        || !seenAtoms.add(ar.atomId())) {
                    throw new IllegalArgumentException("Unknown or duplicate atom_id in verification response");
                }
                if (ar.decisionMethod() == null || !VALID_DECISION_METHODS.contains(ar.decisionMethod())) {
                    throw new IllegalArgumentException("Invalid decision_method for atom " + ar.atomId());
                }
                if (ar.verdict() != null && !VALID_VERDICTS.contains(ar.verdict())) {
                    throw new IllegalArgumentException("Invalid verdict for atom " + ar.atomId());
                }
                if ("satisfied".equals(ar.verdict())
                        && !"exclusion_supported".equals(ar.reasonCode())
                        && (ar.evidence() == null || ar.evidence().isEmpty())) {
                    throw new IllegalArgumentException("Satisfied positive atom lacks evidence: " + ar.atomId());
                }
                if (ar.evidence() != null) {
                    for (EvidenceReference ref : ar.evidence()) {
                        if (ref == null || ref.quote() == null || ref.quote().isBlank()) {
                            throw new IllegalArgumentException("Blank evidence quote for atom " + ar.atomId());
                        }
                    }
                }
            }

            // Validate shared activity IDs
            Set<String> expectedSa = new HashSet<>();
            for (SearchPlanV2.SharedActivityConstraint sa : plan.sharedActivityConstraints()) {
                expectedSa.add(sa.id());
            }
            if (sharedActivityResults == null || sharedActivityResults.size() != expectedSa.size()) {
                throw new IllegalArgumentException("Shared activity coverage mismatch");
            }
            for (SharedActivityResult sar : sharedActivityResults) {
                if (sar == null || !expectedSa.contains(sar.constraintId())) {
                    throw new IllegalArgumentException("Unknown shared_activity constraint_id");
                }
            }

            // Validate group IDs and group-to-status consistency
            validateGroups(plan.requiredGroups(), requiredGroupResults, false);
            validateGroups(plan.preferenceGroups(), preferenceGroupResults, true);

            if (totalRequiredGroups != plan.requiredGroups().size()
                    || totalPreferenceGroups != plan.preferenceGroups().size()) {
                throw new IllegalArgumentException("Group totals mismatch plan");
            }
            int actualSatReq = (int) requiredGroupResults.stream().filter(g -> "satisfied".equals(g.verdict())).count();
            int actualSatPref = (int) preferenceGroupResults.stream().filter(g -> "satisfied".equals(g.verdict())).count();
            if (actualSatReq != satisfiedRequiredGroups || actualSatPref != satisfiedPreferenceGroups) {
                throw new IllegalArgumentException("Satisfied group counts disagree with group verdicts");
            }

            if ("completed".equals(operationalStatus)) {
                String expectedStatus = deriveExpectedStatus(requiredGroupResults);
                if (!expectedStatus.equals(finalStatus)) {
                    throw new IllegalArgumentException(
                            "Group-to-status mismatch: expected " + expectedStatus + ", got " + finalStatus);
                }
            }
        }

        private static void validateGroups(
                List<SearchPlanV2.CriterionGroup> expected,
                List<GroupResult> actual,
                boolean preference) {
            if (actual == null || actual.size() != expected.size()) {
                throw new IllegalArgumentException("Group result size mismatch");
            }
            Map<String, SearchPlanV2.CriterionGroup> expectedById = new HashMap<>();
            for (SearchPlanV2.CriterionGroup g : expected) {
                expectedById.put(g.id(), g);
            }
            Set<String> seen = new HashSet<>();
            for (GroupResult gr : actual) {
                if (gr == null || !expectedById.containsKey(gr.groupId())
                        || !seen.add(gr.groupId())
                        || gr.preference() != preference) {
                    throw new IllegalArgumentException("Invalid group result entry");
                }
                if (gr.verdict() != null && !VALID_VERDICTS.contains(gr.verdict())) {
                    throw new IllegalArgumentException("Invalid group verdict: " + gr.verdict());
                }
            }
        }

        private static String deriveExpectedStatus(List<GroupResult> reqGroups) {
            boolean allComplete = reqGroups.stream().allMatch(g -> g.complete() && g.verdict() != null);
            boolean anySat = reqGroups.stream().anyMatch(g -> "satisfied".equals(g.verdict()));
            boolean anyFail = reqGroups.stream().anyMatch(g -> "not_established".equals(g.verdict()));
            if (allComplete) {
                if (reqGroups.stream().allMatch(g -> "satisfied".equals(g.verdict()))) {
                    return "matched";
                }
                if (!anyFail) {
                    return "needs_review";
                }
                return anySat ? "partial_match" : "not_matched";
            }
            if (anySat && anyFail) {
                return "partial_match";
            }
            return "incomplete";
        }
    }
}
