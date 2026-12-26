package ma.sirh.backend.search.v2.verification;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectReader;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.net.SocketTimeoutException;
import java.util.List;
import java.util.Map;
import ma.sirh.backend.search.v2.planning.SearchPlanV2;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

/**
 * Private internal Spring Boot client for FastAPI {@code POST /verify-candidate-v2}.
 *
 * <p>Strips raw contact fields (email/phone) from profile JSON before transmission as
 * defense-in-depth, validates the strict response schema and correlation invariants,
 * and converts per-candidate transport/timeout/validation failures into structured
 * {@code technical_error} results without ever aborting sibling candidates or inventing
 * negative candidate verdicts.</p>
 */
@Service
public class CandidateVerifierV2Client implements CandidateVerifierV2Provider {
    private static final Logger log = LoggerFactory.getLogger(CandidateVerifierV2Client.class);

    private final RestClient ai;
    private final ObjectMapper mapper;
    private final ObjectReader strictReader;

    public CandidateVerifierV2Client(@Qualifier("searchRestClient") RestClient ai, ObjectMapper mapper) {
        this.ai = ai;
        this.mapper = mapper;
        this.strictReader = mapper
                .readerFor(VerificationV2WireModels.VerifyResponse.class)
                .with(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);
    }

    @Override
    public VerificationV2WireModels.VerifyResponse verifyCandidate(VerificationV2WireModels.VerifyRequest request) {
        if (request == null || request.plan() == null) {
            throw new IllegalArgumentException("VerifyRequest and plan are required");
        }
        VerificationV2WireModels.VerifyRequest sanitized = sanitizeRequest(request);
        long t0 = System.nanoTime();
        String payloadJson;
        try {
            payloadJson = mapper.writeValueAsString(sanitized);
        } catch (JsonProcessingException error) {
            return syntheticTechnicalError(
                    request, "invalid_candidate_data", "Failed to serialize verification request", 0, elapsedMs(t0));
        }
        String rawBody;
        try {
            rawBody = ai.post()
                    .uri("/verify-candidate-v2")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(payloadJson)
                    .retrieve()
                    .body(String.class);
        } catch (RestClientResponseException error) {
            int code = error.getStatusCode().value();
            log.warn("STEP 08 /verify-candidate-v2 HTTP failure candidateId={} status={}",
                    request.candidateId(), code);
            String category = code == 429 ? "provider_rate_limit"
                    : code == 504 ? "provider_timeout" : "provider_http_error";
            return syntheticTechnicalError(
                    request, category, "Verification service HTTP error (" + code + ")",
                    request.allowAi() && request.maxPaidAttempts() > 0 ? 1 : 0, elapsedMs(t0));
        } catch (ResourceAccessException error) {
            boolean timeout = isTimeout(error);
            log.warn("STEP 08 /verify-candidate-v2 transport failure candidateId={} timeout={}",
                    request.candidateId(), timeout);
            return syntheticTechnicalError(
                    request,
                    timeout ? "provider_timeout" : "provider_transport_error",
                    timeout ? "Verification service timed out" : "Verification service unreachable",
                    request.allowAi() && request.maxPaidAttempts() > 0 ? 1 : 0,
                    elapsedMs(t0));
        } catch (RestClientException error) {
            log.warn("STEP 08 /verify-candidate-v2 client failure candidateId={}", request.candidateId());
            return syntheticTechnicalError(
                    request, "provider_transport_error", "Verification service call failed",
                    request.allowAi() && request.maxPaidAttempts() > 0 ? 1 : 0, elapsedMs(t0));
        }

        try {
            return decodeAndValidate(rawBody, request.candidateId(), request.asOf(), request.plan());
        } catch (IllegalArgumentException error) {
            log.warn("STEP 08 /verify-candidate-v2 response validation failed candidateId={}", request.candidateId());
            return syntheticTechnicalError(
                    request,
                    "invalid_model_output",
                    "Verification response failed strict Spring validation",
                    request.allowAi() && request.maxPaidAttempts() > 0 ? 1 : 0,
                    elapsedMs(t0));
        }
    }

    public VerificationV2WireModels.VerifyResponse decodeAndValidate(
            String rawJson,
            long expectedCandidateId,
            java.time.LocalDate expectedAsOf,
            SearchPlanV2 plan) {
        if (rawJson == null || rawJson.isBlank()) {
            throw new IllegalArgumentException("Empty verification response body");
        }
        try {
            VerificationV2WireModels.VerifyResponse response = strictReader.readValue(rawJson);
            if (response == null) {
                throw new IllegalArgumentException("Null verification response");
            }
            response.validateAgainstRequest(expectedCandidateId, expectedAsOf, plan);
            return response;
        } catch (JsonProcessingException error) {
            throw new IllegalArgumentException("Malformed verification JSON", error);
        }
    }

    private VerificationV2WireModels.VerifyRequest sanitizeRequest(VerificationV2WireModels.VerifyRequest req) {
        JsonNode safeProfile = stripDirectContactFields(req.profile());
        return new VerificationV2WireModels.VerifyRequest(
                req.candidateId(),
                req.plan(),
                req.asOf(),
                safeProfile,
                req.blocks(),
                req.factsReliable(),
                req.factsMissing(),
                req.sqlAtomHints(),
                req.semanticHint(),
                req.allowAi(),
                req.maxPaidAttempts(),
                req.maxEvidenceChars(),
                req.correctionFeedback());
    }

    /** Strip direct scalar email/phone fields before sending profile over internal HTTP. */
    private JsonNode stripDirectContactFields(JsonNode profile) {
        if (profile == null || !profile.isObject()) {
            return mapper.createObjectNode();
        }
        ObjectNode copy = profile.deepCopy();
        copy.putNull("email");
        copy.putNull("phone");
        JsonNode ext = copy.get("extraction_v2");
        if (ext != null && ext.isObject()) {
            JsonNode draft = ext.get("draft");
            if (draft != null && draft.isObject()) {
                ObjectNode draftObj = (ObjectNode) draft;
                draftObj.putNull("email");
                draftObj.putNull("phone");
            }
        }
        return copy;
    }

    private static boolean isTimeout(Throwable t) {
        Throwable cur = t;
        while (cur != null) {
            if (cur instanceof SocketTimeoutException) {
                return true;
            }
            cur = cur.getCause();
        }
        return false;
    }

    private static int elapsedMs(long startNanos) {
        return (int) Math.max(0L, (System.nanoTime() - startNanos) / 1_000_000L);
    }

    static VerificationV2WireModels.VerifyResponse syntheticTechnicalError(
            VerificationV2WireModels.VerifyRequest req,
            String errorCategory,
            String errorMessage,
            int paidAttempts,
            int elapsedMs) {
        SearchPlanV2 plan = req.plan();
        List<VerificationV2WireModels.AtomResult> atoms = plan.atoms().stream()
                .map(a -> new VerificationV2WireModels.AtomResult(
                        a.id(), a.kind(), null, "technical_error",
                        "technical_verification_failure",
                        "fr".equals(plan.queryLanguage())
                                ? "Erreur technique lors de la vérification ; aucun verdict négatif généré."
                                : "Technical verification error; no negative evidence verdict generated.",
                        List.of(), null, List.of()))
                .toList();
        List<VerificationV2WireModels.SharedActivityResult> sas = plan.sharedActivityConstraints().stream()
                .map(sa -> new VerificationV2WireModels.SharedActivityResult(
                        sa.id(), sa.atomIds(), null, "technical_verification_failure", List.of(),
                        "Technical verification error"))
                .toList();
        List<VerificationV2WireModels.GroupResult> reqGroups = plan.requiredGroups().stream()
                .map(g -> new VerificationV2WireModels.GroupResult(
                        g.id(), false, null, false, false,
                        java.util.stream.IntStream.range(0, g.anyOf().size())
                                .mapToObj(i -> new VerificationV2WireModels.BranchResult(
                                        i, g.anyOf().get(i).allOf(), null, false, false))
                                .toList()))
                .toList();
        List<VerificationV2WireModels.GroupResult> prefGroups = plan.preferenceGroups().stream()
                .map(g -> new VerificationV2WireModels.GroupResult(
                        g.id(), true, null, false, false,
                        java.util.stream.IntStream.range(0, g.anyOf().size())
                                .mapToObj(i -> new VerificationV2WireModels.BranchResult(
                                        i, g.anyOf().get(i).allOf(), null, false, false))
                                .toList()))
                .toList();
        return new VerificationV2WireModels.VerifyResponse(
                VerificationV2WireModels.EXPECTED_SCHEMA_VERSION,
                "2026-12-26.v1",
                null,
                req.candidateId(),
                req.asOf(),
                "technical_error",
                null,
                false,
                true,
                plan.atoms().stream().map(SearchPlanV2.Atom::id).toList(),
                0,
                plan.requiredGroups().size(),
                0,
                0,
                plan.preferenceGroups().size(),
                atoms,
                sas,
                reqGroups,
                prefGroups,
                false,
                List.of(),
                paidAttempts,
                0,
                false,
                null,
                errorCategory,
                errorMessage,
                Map.of(),
                elapsedMs);
    }
}
