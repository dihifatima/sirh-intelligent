package ma.sirh.backend.service;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Duration;
import java.util.Map;
import ma.sirh.backend.config.EnrichmentException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

/**
 * Minimal Apify client for the LinkedIn profile search actor.
 *
 * <p>Runs are started, polled and read server-side so the caller never holds a
 * provider token. The token is sent as a bearer header, never in a URL, so it
 * does not end up in proxy or access logs.</p>
 */
@Component
public class ApifyLinkedInClient {
    public record Start(String runId, String datasetId) {}
    public record Result(JsonNode items, double costUsd) {}

    private final RestClient http;
    private final String actor;
    private final long timeoutMs;

    @org.springframework.beans.factory.annotation.Autowired
    public ApifyLinkedInClient(@Value("${apify.token:}") String token,
                               @Value("${apify.actor:harvestapi~linkedin-profile-search}") String actor,
                               @Value("${apify.timeout-ms:240000}") long timeoutMs) {
        this(builder(token), actor, timeoutMs);
    }

    /** Test seam: allows a mock server bound to the given builder. */
    ApifyLinkedInClient(RestClient http, String actor, long timeoutMs) {
        this.http = http;
        this.actor = actor;
        this.timeoutMs = Math.max(30_000, timeoutMs);
    }

    private static RestClient builder(String token) {
        var factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(10));
        factory.setReadTimeout(Duration.ofSeconds(30));
        return RestClient.builder()
                .baseUrl("https://api.apify.com")
                .requestFactory(factory)
                .defaultHeader("Authorization", "Bearer " + (token == null ? "" : token.strip()))
                .build();
    }

    public Start start(String query, String location, String currentJobTitle, int maxProfiles) {
        Map<String, Object> input = new java.util.HashMap<>();
        input.put("profileScraperMode", "Full");
        input.put("searchQuery", query);
        input.put("maxItems", maxProfiles);
        input.put("takePages", 1);
        input.put("searchCoverage", "medium");
        if (location != null && !location.isBlank()) input.put("locations", java.util.List.of(location.strip()));
        if (currentJobTitle != null && !currentJobTitle.isBlank())
            input.put("currentJobTitles", java.util.List.of(currentJobTitle.strip()));
        try {
            JsonNode response = http.post()
                    .uri("/v2/acts/{actor}/runs", actor)
                    .body(input)
                    .retrieve()
                    .body(JsonNode.class);
            JsonNode data = response == null ? null : response.path("data");
            String runId = data == null ? "" : data.path("id").asText("");
            String datasetId = data == null ? "" : data.path("defaultDatasetId").asText("");
            if (runId.isBlank() || datasetId.isBlank())
                throw new EnrichmentException("Réponse Apify invalide");
            return new Start(runId, datasetId);
        } catch (RestClientResponseException error) {
            throw new EnrichmentException(statusMessage(error));
        } catch (RestClientException error) {
            throw new EnrichmentException("Fournisseur injoignable");
        }
    }

    /** Waits for the run to finish and returns the dataset items plus the billed cost. */
    public Result waitForDataset(String runId, String datasetId) {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            JsonNode data = get("/v2/actor-runs/{id}", runId);
            String status = data.path("status").asText("");
            if ("SUCCEEDED".equals(status)) {
                JsonNode items = getArray("/v2/datasets/{id}/items", datasetId);
                if (!items.isArray()) throw new EnrichmentException("Jeu de données Apify invalide");
                return new Result(items, data.path("usageTotalUsd").asDouble(0));
            }
            if (!"READY".equals(status) && !"RUNNING".equals(status))
                throw new EnrichmentException("Extraction Apify terminée en échec (" + status + ")");
            try {
                Thread.sleep(3000);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new EnrichmentException("Extraction interrompue");
            }
        }
        throw new EnrichmentException("Délai d'extraction Apify dépassé");
    }

    private JsonNode get(String uri, String id) {
        try {
            JsonNode response = http.get().uri(uri, id).retrieve().body(JsonNode.class);
            JsonNode data = response == null ? null : response.path("data");
            return data == null ? com.fasterxml.jackson.databind.node.NullNode.getInstance() : data;
        } catch (RestClientResponseException error) {
            throw new EnrichmentException(statusMessage(error));
        } catch (RestClientException error) {
            throw new EnrichmentException("Fournisseur injoignable");
        }
    }

    private JsonNode getArray(String uri, String id) {
        try {
            JsonNode response = http.get().uri(uri + "?format=json&clean=true", id)
                    .retrieve().body(JsonNode.class);
            return response == null ? com.fasterxml.jackson.databind.node.NullNode.getInstance() : response;
        } catch (RestClientResponseException error) {
            throw new EnrichmentException(statusMessage(error));
        } catch (RestClientException error) {
            throw new EnrichmentException("Fournisseur injoignable");
        }
    }

    private static String statusMessage(RestClientResponseException error) {
        int status = error.getStatusCode().value();
        if (status == 401 || status == 403) return "Jeton du fournisseur refusé";
        if (status == 402) return "Crédit du fournisseur épuisé";
        if (status == 429) return "Quota du fournisseur atteint, réessayez plus tard";
        return "Fournisseur en erreur (" + status + ")";
    }
}
