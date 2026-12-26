package ma.sirh.backend.search.v2.retrieval;

import java.time.LocalDate;
import java.util.List;
import ma.sirh.backend.search.v2.planning.SearchPlanV2;

/**
 * Internal typed output of STEP 06 structured SQL retrieval.
 *
 * <p>Returns compact candidate IDs, deterministic ordering metadata, evidence states,
 * reason codes, and compact ID references only — never raw CV prose, block text,
 * contact details, or final recruitment verdicts.</p>
 */
public record SqlRetrievalResult(
        String schemaVersion,
        LocalDate referenceDate,
        Status status,
        SearchPlanV2 plan,
        SearchPlanV2.Clarification clarification,
        BucketPage sqlHits,
        BucketPage unresolvedOnly,
        List<SearchPlanV2.SemanticHint> deferredSemanticHints,
        int executedStatementCount) {

    public enum Status {
        EXECUTED,
        CLARIFICATION_REQUIRED,
        DEFERRED_TO_SEMANTIC
    }

    public record DurationMetrics(
            int guaranteedMonths,
            int knownPossibleMonths,
            Integer possibleMonths,
            boolean complete,
            List<String> qualifyingActivityIds,
            List<String> unresolvedActivityIds) {}

    public record AtomEvaluation(
            String atomId,
            String kind,
            EvidenceState state,
            boolean positiveSignal,
            SqlReasonCode reasonCode,
            List<String> evidenceRefs,
            DurationMetrics durationMetrics) {}

    public record SharedActivityEvaluation(
            String constraintId,
            EvidenceState state,
            boolean positiveSignal,
            SqlReasonCode reasonCode,
            List<String> witnessActivityIds) {}

    public record GroupEvaluation(
            String groupId,
            boolean preference,
            EvidenceState state,
            boolean positiveSignal,
            Integer bestBranchIndex,
            List<EvidenceState> branchStates) {}

    public record CandidateRetrievalEntry(
            long candidateId,
            int sqlRank,
            int supportedMandatoryGroups,
            int signaledViableMandatoryGroups,
            int supportedPreferenceGroups,
            EvidenceState overallRequiredState,
            List<AtomEvaluation> atomEvaluations,
            List<SharedActivityEvaluation> sharedActivityEvaluations,
            List<GroupEvaluation> groupEvaluations,
            List<String> unresolvedAtomIds,
            List<SqlReasonCode> reasonCodes) {}

    public record BucketPage(
            List<CandidateRetrievalEntry> items,
            int page,
            int size,
            long totalElements,
            int totalPages,
            boolean hasNext,
            Integer nextPage) {

        public static BucketPage empty(int page, int size) {
            return new BucketPage(List.of(), page, size, 0L, 0, false, null);
        }
    }
}
