package ma.sirh.backend.dto;

import com.fasterxml.jackson.annotation.JsonAlias;
import java.time.LocalDate;
import java.util.List;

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

    public record ClarificationAnswer(
            @JsonAlias("reason_code") String reasonCode,
            String question,
            @JsonAlias("selected_option") String selectedOption,
            @JsonAlias("option_value") String optionValue) {}
}
