package ma.sirh.backend.search;

import com.fasterxml.jackson.annotation.JsonAlias;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import ma.sirh.backend.search.v2.retrieval.HybridRetrievalRequest;
import ma.sirh.backend.search.v2.verification.VerificationV2Request;

/**
 * Request payload for {@code POST /api/candidates/search/v2}.
 *
 * <p>Only {@code query} is required; all clarification answers, date, retrieval window,
 * verification budget, and pagination fields fall back to safe server-side defaults when omitted.</p>
 */
public record SearchV2Request(
        String query,
        LocalDate asOf,
        Integer page,
        Integer size,
        Integer sqlWindow,
        Integer semanticWindow,
        Integer rrfK,
        Integer maxCandidatesToVerify,
        Integer maxPaidModelCalls,
        Integer maxConcurrency,
        Boolean allowCorrectionRetry,
        Integer maxEvidenceChars,
        List<ClarificationAnswer> clarifications,
        @JsonAlias("force_ready") Boolean forceReady) {

    public SearchV2Request(
            String query,
            LocalDate asOf,
            Integer page,
            Integer size,
            Integer sqlWindow,
            Integer semanticWindow,
            Integer rrfK,
            Integer maxCandidatesToVerify,
            Integer maxPaidModelCalls,
            Integer maxConcurrency,
            Boolean allowCorrectionRetry,
            Integer maxEvidenceChars) {
        this(
                query,
                asOf,
                page,
                size,
                sqlWindow,
                semanticWindow,
                rrfK,
                maxCandidatesToVerify,
                maxPaidModelCalls,
                maxConcurrency,
                allowCorrectionRetry,
                maxEvidenceChars,
                null,
                null);
    }

    HybridRetrievalRequest retrievalRequest() {
        return new HybridRetrievalRequest(
                asOf == null ? LocalDate.now() : asOf,
                withDefault(rrfK, HybridRetrievalRequest.DEFAULT_RRF_K),
                withDefault(sqlWindow, HybridRetrievalRequest.DEFAULT_SOURCE_WINDOW),
                withDefault(semanticWindow, HybridRetrievalRequest.DEFAULT_SOURCE_WINDOW),
                0, HybridRetrievalRequest.DEFAULT_PAGE_SIZE,
                0, HybridRetrievalRequest.DEFAULT_PAGE_SIZE,
                null);
    }

    VerificationV2Request verificationRequest() {
        return new VerificationV2Request(
                withDefault(maxCandidatesToVerify, VerificationV2Request.DEFAULT_MAX_CANDIDATES),
                withDefault(maxPaidModelCalls, VerificationV2Request.DEFAULT_MAX_PAID_CALLS),
                withDefault(maxConcurrency, VerificationV2Request.DEFAULT_MAX_CONCURRENCY),
                allowCorrectionRetry == null || allowCorrectionRetry,
                withDefault(maxEvidenceChars, VerificationV2Request.DEFAULT_MAX_EVIDENCE_CHARS),
                VerificationV2Request.DEFAULT_DEADLINE_MS,
                withDefault(page, 0),
                withDefault(size, VerificationV2Request.DEFAULT_PAGE_SIZE),
                null, Map.of());
    }

    List<ClarificationAnswer> clarificationAnswers() {
        return clarifications == null ? List.of() : clarifications;
    }

    private static int withDefault(Integer value, int defaultValue) {
        return value == null ? defaultValue : value;
    }

    public record ClarificationAnswer(
            @JsonAlias("reason_code") String reasonCode,
            String question,
            @JsonAlias("selected_option") String selectedOption,
            @JsonAlias("option_value") String optionValue) {}
}
