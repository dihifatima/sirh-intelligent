package ma.sirh.backend.search.v2.planning;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectReader;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import ma.sirh.backend.search.SearchV2Request;
import ma.sirh.backend.search.SemanticSearchException;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

/**
 * Internal Spring Boot client for FastAPI POST /prepare-search-v2.
 */
@Service
public class SearchPlanV2Client {
    private static final int MAX_CLARIFICATIONS = 5;

    private final RestClient ai;
    private final ObjectReader strictReader;

    public SearchPlanV2Client(@Qualifier("searchRestClient") RestClient ai, ObjectMapper mapper) {
        this.ai = ai;
        this.strictReader = mapper
                .readerFor(SearchPlanV2.class)
                .with(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);
    }

    public SearchPlanV2 prepareSearchV2(String query) {
        return prepareSearchV2(query, List.of(), false);
    }

    public SearchPlanV2 prepareSearchV2(
            String query,
            List<SearchV2Request.ClarificationAnswer> clarifications,
            boolean forceReady) {
        if (query == null || query.isBlank() || query.length() > 1500) {
            throw new IllegalArgumentException("Question requise (1 à 1500 caractères)");
        }
        List<SearchV2Request.ClarificationAnswer> safeClarifications =
                clarifications == null ? List.of() : clarifications;
        if (safeClarifications.size() > MAX_CLARIFICATIONS) {
            throw new IllegalArgumentException("Trop de précisions fournies (maximum " + MAX_CLARIFICATIONS + ")");
        }

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("query", query);
        if (!safeClarifications.isEmpty()) {
            List<Map<String, Object>> wireClarifications = new ArrayList<>(safeClarifications.size());
            for (SearchV2Request.ClarificationAnswer answer : safeClarifications) {
                if (answer == null
                        || answer.reasonCode() == null || answer.reasonCode().isBlank()
                        || answer.question() == null || answer.question().isBlank()
                        || answer.selectedOption() == null || answer.selectedOption().isBlank()) {
                    throw new IllegalArgumentException("Réponse de clarification invalide");
                }
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("reason_code", answer.reasonCode().strip());
                item.put("question", answer.question().strip());
                item.put("selected_option", answer.selectedOption().strip());
                if (answer.optionValue() != null && !answer.optionValue().isBlank()) {
                    item.put("option_value", answer.optionValue().strip());
                }
                wireClarifications.add(item);
            }
            payload.put("clarifications", wireClarifications);
        }
        if (forceReady) {
            payload.put("force_ready", true);
        }

        String rawBody;
        try {
            rawBody = ai.post()
                    .uri("/prepare-search-v2")
                    .body(payload)
                    .retrieve()
                    .body(String.class);
        } catch (RestClientResponseException error) {
            if (error.getStatusCode().value() == 502) {
                throw new SemanticSearchException(502, "La préparation IA V2 de la recherche a échoué");
            }
            throw new SemanticSearchException(503, "Service d'analyse CV indisponible");
        } catch (RestClientException error) {
            throw new SemanticSearchException(503, "Service d'analyse CV indisponible");
        }
        // When clarifications are supplied, Python composes a deterministic effective query so
        // source_spans remain strictly grounded inside plan.originalQuery().
        String expectedQuery = safeClarifications.isEmpty() ? query : null;
        return decodeAndValidate(rawBody, expectedQuery);
    }

    public SearchPlanV2 decodeAndValidate(String rawJson, String expectedQuery) {
        if (rawJson == null || rawJson.isBlank()) {
            throw new SemanticSearchException(502, "Plan de recherche V2 vide");
        }
        try {
            SearchPlanV2 plan = strictReader.readValue(rawJson);
            if (plan == null) {
                throw new SemanticSearchException(502, "Plan de recherche V2 invalide");
            }
            plan.validate(expectedQuery);
            return plan;
        } catch (JsonProcessingException | IllegalArgumentException error) {
            throw new SemanticSearchException(502, "Plan de recherche V2 invalide");
        }
    }
}
