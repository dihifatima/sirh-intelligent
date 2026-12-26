package ma.sirh.backend.search.v2.retrieval;

import java.time.LocalDate;

/**
 * Bounded retrieval options for deterministic STEP 06 SQL retrieval.
 *
 * <p>Requires an explicit caller-supplied {@code asOf} reference date so ongoing
 * experience calculations are reproducible and never depend on wall-clock time.</p>
 */
public record SqlRetrievalRequest(
        LocalDate asOf,
        int hitPage,
        int hitSize,
        int unresolvedPage,
        int unresolvedSize) {

    public static final int DEFAULT_PAGE_SIZE = 20;
    public static final int MAX_PAGE_SIZE = 100;

    public SqlRetrievalRequest {
        if (asOf == null) {
            throw new IllegalArgumentException("Explicit asOf reference date is required");
        }
        if (hitPage < 0 || unresolvedPage < 0) {
            throw new IllegalArgumentException("Page indices must be >= 0");
        }
        if (hitSize < 1 || hitSize > MAX_PAGE_SIZE || unresolvedSize < 1 || unresolvedSize > MAX_PAGE_SIZE) {
            throw new IllegalArgumentException("Page sizes must be between 1 and " + MAX_PAGE_SIZE);
        }
    }

    public static SqlRetrievalRequest defaults(LocalDate asOf) {
        return new SqlRetrievalRequest(asOf, 0, DEFAULT_PAGE_SIZE, 0, DEFAULT_PAGE_SIZE);
    }

    public SqlRetrievalRequest nextHitPage() {
        return new SqlRetrievalRequest(asOf, hitPage + 1, hitSize, unresolvedPage, unresolvedSize);
    }

    public SqlRetrievalRequest nextUnresolvedPage() {
        return new SqlRetrievalRequest(asOf, hitPage, hitSize, unresolvedPage + 1, unresolvedSize);
    }
}
