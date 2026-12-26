package ma.sirh.backend.search.v2.verification;

import java.util.Map;
import java.util.Set;

/**
 * Validated, tunable request and cost-control parameters for STEP 08 selective verification.
 *
 * <p>Conservative defaults are aligned with {@code ai.service.search-timeout-ms} (180s)
 * and protect against unbounded LLM spend, concurrency spikes, or payload bloat.</p>
 */
public record VerificationV2Request(
        int maxCandidatesToVerify,
        int maxPaidModelCalls,
        int maxConcurrency,
        boolean allowCorrectionRetry,
        int maxEvidenceChars,
        long deadlineMs,
        int page,
        int size,
        Set<Long> authorizedCandidateIds,
        Map<Long, String> expectedFingerprints) {

    public static final int DEFAULT_MAX_CANDIDATES = 20;
    public static final int MAX_CANDIDATES_LIMIT = 100;
    public static final int DEFAULT_MAX_PAID_CALLS = 10;
    public static final int MAX_PAID_CALLS_LIMIT = 100;
    public static final int DEFAULT_MAX_CONCURRENCY = 2;
    public static final int MAX_CONCURRENCY_LIMIT = 8;
    public static final int DEFAULT_MAX_EVIDENCE_CHARS = 12_000;
    public static final int MIN_EVIDENCE_CHARS = 500;
    public static final int MAX_EVIDENCE_CHARS_LIMIT = 40_000;
    public static final long DEFAULT_DEADLINE_MS = 60_000L;
    public static final long MIN_DEADLINE_MS = 1_000L;
    public static final long MAX_DEADLINE_MS = 180_000L;
    public static final int DEFAULT_PAGE_SIZE = 20;
    public static final int MAX_PAGE_SIZE = 100;

    public VerificationV2Request {
        if (maxCandidatesToVerify < 1 || maxCandidatesToVerify > MAX_CANDIDATES_LIMIT) {
            throw new IllegalArgumentException(
                    "maxCandidatesToVerify must be between 1 and " + MAX_CANDIDATES_LIMIT);
        }
        if (maxPaidModelCalls < 0 || maxPaidModelCalls > MAX_PAID_CALLS_LIMIT) {
            throw new IllegalArgumentException(
                    "maxPaidModelCalls must be between 0 and " + MAX_PAID_CALLS_LIMIT);
        }
        if (maxConcurrency < 1 || maxConcurrency > MAX_CONCURRENCY_LIMIT) {
            throw new IllegalArgumentException(
                    "maxConcurrency must be between 1 and " + MAX_CONCURRENCY_LIMIT);
        }
        if (maxEvidenceChars < MIN_EVIDENCE_CHARS || maxEvidenceChars > MAX_EVIDENCE_CHARS_LIMIT) {
            throw new IllegalArgumentException(
                    "maxEvidenceChars must be between " + MIN_EVIDENCE_CHARS + " and " + MAX_EVIDENCE_CHARS_LIMIT);
        }
        if (deadlineMs < MIN_DEADLINE_MS || deadlineMs > MAX_DEADLINE_MS) {
            throw new IllegalArgumentException(
                    "deadlineMs must be between " + MIN_DEADLINE_MS + " and " + MAX_DEADLINE_MS);
        }
        if (page < 0) {
            throw new IllegalArgumentException("page must be >= 0");
        }
        if (size < 1 || size > MAX_PAGE_SIZE) {
            throw new IllegalArgumentException("size must be between 1 and " + MAX_PAGE_SIZE);
        }
        authorizedCandidateIds = authorizedCandidateIds == null ? null : Set.copyOf(authorizedCandidateIds);
        expectedFingerprints = expectedFingerprints == null ? Map.of() : Map.copyOf(expectedFingerprints);
    }

    public static VerificationV2Request defaults() {
        return new VerificationV2Request(
                DEFAULT_MAX_CANDIDATES,
                DEFAULT_MAX_PAID_CALLS,
                DEFAULT_MAX_CONCURRENCY,
                true,
                DEFAULT_MAX_EVIDENCE_CHARS,
                DEFAULT_DEADLINE_MS,
                0,
                DEFAULT_PAGE_SIZE,
                null,
                Map.of());
    }

    public VerificationV2Request withBudget(int maxCandidates, int maxPaidCalls, int concurrency, boolean allowRetry) {
        return new VerificationV2Request(
                maxCandidates,
                maxPaidCalls,
                concurrency,
                allowRetry,
                maxEvidenceChars,
                deadlineMs,
                page,
                size,
                authorizedCandidateIds,
                expectedFingerprints);
    }

    public VerificationV2Request withMaxEvidenceChars(int chars) {
        return new VerificationV2Request(
                maxCandidatesToVerify,
                maxPaidModelCalls,
                maxConcurrency,
                allowCorrectionRetry,
                chars,
                deadlineMs,
                page,
                size,
                authorizedCandidateIds,
                expectedFingerprints);
    }

    public VerificationV2Request withPage(int newPage, int newSize) {
        return new VerificationV2Request(
                maxCandidatesToVerify,
                maxPaidModelCalls,
                maxConcurrency,
                allowCorrectionRetry,
                maxEvidenceChars,
                deadlineMs,
                newPage,
                newSize,
                authorizedCandidateIds,
                expectedFingerprints);
    }

    public VerificationV2Request withAccessAndFreshness(
            Set<Long> authorizedIds,
            Map<Long, String> fingerprints) {
        return new VerificationV2Request(
                maxCandidatesToVerify,
                maxPaidModelCalls,
                maxConcurrency,
                allowCorrectionRetry,
                maxEvidenceChars,
                deadlineMs,
                page,
                size,
                authorizedIds,
                fingerprints);
    }
}
