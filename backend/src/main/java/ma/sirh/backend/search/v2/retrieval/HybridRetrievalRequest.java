package ma.sirh.backend.search.v2.retrieval;

import java.time.LocalDate;
import java.util.Set;

/**
 * Validated request options for STEP 07 hybrid retrieval (SQL + semantic pgvector + RRF).
 */
public record HybridRetrievalRequest(
        LocalDate asOf,
        int rrfK,
        int sqlWindow,
        int semanticWindow,
        int page,
        int size,
        int unresolvedPage,
        int unresolvedSize,
        Set<Long> visibleCandidateIds) {

    public static final int DEFAULT_RRF_K = 60;
    public static final int MAX_RRF_K = 10_000;
    public static final int DEFAULT_SOURCE_WINDOW = 100;
    public static final int MAX_SOURCE_WINDOW = 1_000;
    public static final int DEFAULT_PAGE_SIZE = 20;
    public static final int MAX_PAGE_SIZE = 100;

    public HybridRetrievalRequest {
        if (asOf == null) {
            throw new IllegalArgumentException("Explicit asOf reference date is required");
        }
        if (rrfK < 1 || rrfK > MAX_RRF_K) {
            throw new IllegalArgumentException("rrfK must be between 1 and " + MAX_RRF_K);
        }
        if (sqlWindow < 1 || sqlWindow > MAX_SOURCE_WINDOW) {
            throw new IllegalArgumentException("sqlWindow must be between 1 and " + MAX_SOURCE_WINDOW);
        }
        if (semanticWindow < 1 || semanticWindow > MAX_SOURCE_WINDOW) {
            throw new IllegalArgumentException("semanticWindow must be between 1 and " + MAX_SOURCE_WINDOW);
        }
        if (page < 0 || unresolvedPage < 0) {
            throw new IllegalArgumentException("Page indices must be >= 0");
        }
        if (size < 1 || size > MAX_PAGE_SIZE || unresolvedSize < 1 || unresolvedSize > MAX_PAGE_SIZE) {
            throw new IllegalArgumentException("Page sizes must be between 1 and " + MAX_PAGE_SIZE);
        }
        visibleCandidateIds = visibleCandidateIds == null ? null : Set.copyOf(visibleCandidateIds);
    }

    public static HybridRetrievalRequest defaults(LocalDate asOf) {
        return new HybridRetrievalRequest(
                asOf,
                DEFAULT_RRF_K,
                DEFAULT_SOURCE_WINDOW,
                DEFAULT_SOURCE_WINDOW,
                0,
                DEFAULT_PAGE_SIZE,
                0,
                DEFAULT_PAGE_SIZE,
                null);
    }

    public HybridRetrievalRequest withWindows(int newSqlWindow, int newSemanticWindow) {
        return new HybridRetrievalRequest(
                asOf, rrfK, newSqlWindow, newSemanticWindow,
                page, size, unresolvedPage, unresolvedSize, visibleCandidateIds);
    }

    public HybridRetrievalRequest withRrfK(int newK) {
        return new HybridRetrievalRequest(
                asOf, newK, sqlWindow, semanticWindow,
                page, size, unresolvedPage, unresolvedSize, visibleCandidateIds);
    }

    public HybridRetrievalRequest withVisibleCandidateIds(Set<Long> visibleIds) {
        return new HybridRetrievalRequest(
                asOf, rrfK, sqlWindow, semanticWindow,
                page, size, unresolvedPage, unresolvedSize, visibleIds);
    }
}
