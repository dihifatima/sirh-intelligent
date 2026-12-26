package ma.sirh.backend.search.v2.retrieval;

import java.time.LocalDate;
import java.util.List;
import ma.sirh.backend.search.v2.planning.SearchPlanV2;

/**
 * Compact semantic passage hit and hybrid RRF retrieval result DTOs for STEP 07.
 *
 * <p>Never exposes raw CV bodies, contact information, embedding vectors, or final
 * candidate acceptance verdicts (deferred to STEP 08).</p>
 */
public record HybridRetrievalResult(
        String schemaVersion,
        LocalDate referenceDate,
        Status status,
        SourceMode sourceMode,
        SearchPlanV2 plan,
        SearchPlanV2.Clarification clarification,
        String diagnosticMessage,
        FusedPage page,
        List<HybridCandidateEntry> allFusedItems,
        SqlRetrievalResult.BucketPage unresolvedOnly,
        CoverageInfo coverage,
        Telemetry telemetry) {

    public enum Status {
        EXECUTED,
        CLARIFICATION_REQUIRED,
        INCOMPLETE_UNAVAILABLE
    }

    public enum SourceMode {
        HYBRID,
        SQL_ONLY,
        SEMANTIC_ONLY,
        NONE
    }

    public record SemanticPassageHit(
            long candidateId,
            int semanticRank,
            double similarity,
            String winningHintId,
            String winningGroupId,
            int winningBranchIndex,
            List<String> winningAtomIds,
            long passageId,
            int passageOrdinal,
            String section,
            String pageRefsJson) {}

    public record HybridCandidateEntry(
            long candidateId,
            int position,
            double rrfScore,
            double sqlContribution,
            double semanticContribution,
            Integer sqlRank,
            Integer semanticRank,
            boolean retrievedBySql,
            boolean retrievedBySemantic,
            SqlRetrievalResult.CandidateRetrievalEntry sqlEvidence,
            SemanticPassageHit semanticEvidence,
            List<String> unresolvedAtomIds,
            List<SqlReasonCode> reasonCodes) {}

    public record FusedPage(
            List<HybridCandidateEntry> items,
            int page,
            int size,
            int totalElements,
            int totalPages,
            boolean hasNext,
            Integer nextPage) {

        public static FusedPage fromAll(List<HybridCandidateEntry> all, int page, int size) {
            List<HybridCandidateEntry> sliced = ReciprocalRankFusion.slicePage(all, page, size);
            int total = all.size();
            int totalPages = total == 0 ? 0 : (total + size - 1) / size;
            boolean hasNext = (page + 1) < totalPages;
            return new FusedPage(sliced, page, size, total, totalPages, hasNext, hasNext ? page + 1 : null);
        }

        public static FusedPage empty(int page, int size) {
            return new FusedPage(List.of(), page, size, 0, 0, false, null);
        }
    }

    public record CoverageInfo(
            long sqlSourceTotal,
            int sqlWindowSize,
            int sqlWindowReturned,
            boolean sqlTruncated,
            long semanticSourceTotal,
            int semanticWindowSize,
            int semanticWindowReturned,
            boolean semanticTruncated,
            long candidatesWithoutCompatiblePassages,
            int unionSize,
            int rrfK) {

        public static CoverageInfo empty(int sqlWindow, int semanticWindow, int rrfK) {
            return new CoverageInfo(0L, sqlWindow, 0, false, 0L, semanticWindow, 0, false, 0L, 0, rrfK);
        }
    }

    public record Telemetry(
            int plannerCallCount,
            int embeddingBatchCallCount,
            int executedSqlStatements,
            long sqlElapsedMs,
            long semanticElapsedMs,
            long fusionElapsedMs) {}

    /**
     * Pure in-memory pagination over the already computed fused union — performs zero
     * planner, embedding, or database calls and preserves exact ranks across pages.
     */
    public HybridRetrievalResult withPage(int newPage, int newSize) {
        if (newPage < 0 || newSize < 1 || newSize > HybridRetrievalRequest.MAX_PAGE_SIZE) {
            throw new IllegalArgumentException("Invalid pagination bounds");
        }
        return new HybridRetrievalResult(
                schemaVersion,
                referenceDate,
                status,
                sourceMode,
                plan,
                clarification,
                diagnosticMessage,
                FusedPage.fromAll(allFusedItems, newPage, newSize),
                allFusedItems,
                unresolvedOnly,
                coverage,
                telemetry);
    }
}
