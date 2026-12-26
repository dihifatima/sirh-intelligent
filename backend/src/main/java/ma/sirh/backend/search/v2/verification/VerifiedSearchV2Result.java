package ma.sirh.backend.search.v2.verification;

import java.time.LocalDate;
import java.util.List;
import ma.sirh.backend.search.v2.planning.SearchPlanV2;
import ma.sirh.backend.search.v2.retrieval.HybridRetrievalResult;

/**
 * Complete, explainable, materialized result of STEP 08 evidence-grounded V2 verification.
 *
 * <p>Keeps verified matches, needs_review, partial_match, not_matched, incomplete,
 * operational issues (deferred_budget, technical_error, stale_revision, not_found,
 * unauthorized), and unprocessed shortlist IDs cleanly separated. Re-slicing matched
 * pages via {@link #withPage(int, int)} performs zero database, Python, or AI calls.</p>
 */
public record VerifiedSearchV2Result(
        String schemaVersion,
        LocalDate referenceDate,
        OverallStatus overallStatus,
        SearchPlanV2 plan,
        SearchPlanV2.Clarification clarification,
        String diagnosticMessage,
        HybridRetrievalResult.CoverageInfo retrievalCoverage,
        VerificationCoverage verificationCoverage,
        Telemetry telemetry,
        MatchedPage matchedPage,
        List<VerifiedCandidateEntry> allMatched,
        List<VerifiedCandidateEntry> needsReview,
        List<VerifiedCandidateEntry> partialMatches,
        List<VerifiedCandidateEntry> notMatched,
        List<VerifiedCandidateEntry> incomplete,
        List<VerifiedCandidateEntry> operationalIssues,
        List<Long> unprocessedCandidateIds) {

    public enum OverallStatus {
        MATCHES_FOUND,
        NO_VERIFIED_MATCH_IN_WINDOW,
        CLARIFICATION_REQUIRED,
        RETRIEVAL_UNAVAILABLE,
        EMPTY_SHORTLIST
    }

    public record VerifiedCandidateEntry(
            long candidateId,
            String candidateName,
            String candidateCity,
            int fusedPosition,
            double rrfScore,
            Integer sqlRank,
            Integer semanticRank,
            boolean retrievedBySql,
            boolean retrievedBySemantic,
            String operationalStatus,
            String finalStatus,
            boolean assessmentComplete,
            int satisfiedRequiredGroups,
            int totalRequiredGroups,
            int satisfiedPreferenceGroups,
            int assessedPreferenceGroups,
            int totalPreferenceGroups,
            boolean evidenceTruncated,
            List<String> omittedEvidenceIds,
            int paidModelAttempts,
            int correctionAttempts,
            String errorCategory,
            String errorMessage,
            List<VerificationV2WireModels.AtomResult> atomResults,
            List<VerificationV2WireModels.SharedActivityResult> sharedActivityResults,
            List<VerificationV2WireModels.GroupResult> requiredGroupResults,
            List<VerificationV2WireModels.GroupResult> preferenceGroupResults) {}

    public record MatchedPage(
            List<VerifiedCandidateEntry> items,
            int page,
            int size,
            int totalElements,
            int totalPages,
            boolean hasNext,
            Integer nextPage) {

        public static MatchedPage fromAll(List<VerifiedCandidateEntry> all, int page, int size) {
            int total = all.size();
            int totalPages = total == 0 ? 0 : (total + size - 1) / size;
            int fromIdx = Math.min(page * size, total);
            int toIdx = Math.min(fromIdx + size, total);
            List<VerifiedCandidateEntry> slice = fromIdx >= toIdx ? List.of() : List.copyOf(all.subList(fromIdx, toIdx));
            boolean hasNext = (page + 1) < totalPages;
            return new MatchedPage(slice, page, size, total, totalPages, hasNext, hasNext ? page + 1 : null);
        }

        public static MatchedPage empty(int page, int size) {
            return new MatchedPage(List.of(), page, size, 0, 0, false, null);
        }
    }

    public record VerificationCoverage(
            int shortlistSize,
            int selectedForVerification,
            int inspectedCount,
            int fullyEvaluatedCount,
            int deterministicOnlyCount,
            int modelAssistedCount,
            int matchedCount,
            int needsReviewCount,
            int partialMatchCount,
            int notMatchedCount,
            int incompleteCount,
            int failedCount,
            int deferredBudgetCount,
            int staleOrMissingCount,
            int unauthorizedCount,
            int unprocessedCount,
            boolean verificationComplete,
            boolean preferenceCoverageUniform) {

        public static VerificationCoverage empty() {
            return new VerificationCoverage(
                    0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, true, true);
        }
    }

    public record Telemetry(
            int plannerCalls,
            int embeddingBatchCalls,
            int dbEvidenceBatchQueries,
            int pythonVerificationRequests,
            int paidVerificationAttempts,
            int correctionAttempts,
            int timeouts,
            int promptTokens,
            int completionTokens,
            int totalTokens,
            long elapsedMs) {

        public static Telemetry zero(int plannerCalls, int embeddingBatchCalls) {
            return new Telemetry(plannerCalls, embeddingBatchCalls, 0, 0, 0, 0, 0, 0, 0, 0, 0L);
        }
    }

    /**
     * Pure in-memory pagination over the already verified matches — makes zero DB,
     * Python, planner, embedding, or OpenRouter calls.
     */
    public VerifiedSearchV2Result withPage(int newPage, int newSize) {
        if (newPage < 0 || newSize < 1 || newSize > VerificationV2Request.MAX_PAGE_SIZE) {
            throw new IllegalArgumentException("Invalid pagination bounds");
        }
        return new VerifiedSearchV2Result(
                schemaVersion,
                referenceDate,
                overallStatus,
                plan,
                clarification,
                diagnosticMessage,
                retrievalCoverage,
                verificationCoverage,
                telemetry,
                MatchedPage.fromAll(allMatched, newPage, newSize),
                allMatched,
                needsReview,
                partialMatches,
                notMatched,
                incomplete,
                operationalIssues,
                unprocessedCandidateIds);
    }
}
