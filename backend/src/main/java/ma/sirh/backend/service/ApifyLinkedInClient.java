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

    static final String DEFAULT_MODE = "Full + email search";
    private static final int PAGE_SIZE = 25;
    private static final double PAGE_PRICE_USD = 0.10;
    private static final double PROFILE_PRICE_USD = 0.01;

    private final RestClient http;
    private final String actor;
    private final String mode;
    private final long timeoutMs;

    @org.springframework.beans.factory.annotation.Autowired
    public ApifyLinkedInClient(@Value("${apify.token:}") String token,
                               @Value("${apify.actor:harvestapi~linkedin-profile-search}") String actor,
                               @Value("${apify.mode:" + DEFAULT_MODE + "}") String mode,
                               @Value("${apify.timeout-ms:240000}") long timeoutMs) {
        this(builder(token), actor, mode, timeoutMs);
    }

    /** Test seam: allows a mock server bound to the given builder. */
    ApifyLinkedInClient(RestClient http, String actor, long timeoutMs) {
        this(http, actor, DEFAULT_MODE, timeoutMs);
    }

    ApifyLinkedInClient(RestClient http, String actor, String mode, long timeoutMs) {
        this.http = http;
        this.actor = actor;
        this.mode = mode == null || mode.isBlank() ? DEFAULT_MODE : mode.strip();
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
        input.put("profileScraperMode", mode);
        input.put("searchQuery", query);
        input.put("maxItems", maxProfiles);
        input.put("takePages", pagesFor(maxProfiles));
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

    /** Fetches the dataset of an already-started Apify run without triggering a new paid scrape. */
    public Result fetchRunDataset(String apifyRunId) {
        String cleanId = apifyRunId == null ? "" : apifyRunId.strip();
        if (!cleanId.matches("[A-Za-z0-9_-]{4,64}"))
            throw new IllegalArgumentException("Identifiant de run Apify invalide");
        JsonNode data = get("/v2/actor-runs/{id}", cleanId);
        String datasetId = data.path("defaultDatasetId").asText("");
        if (datasetId.isBlank())
            throw new EnrichmentException("Jeu de données Apify introuvable pour ce run");
        return waitForDataset(cleanId, datasetId);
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

    /** Number of 25-profile search pages required for the requested volume (max 100). */
    static int pagesFor(int profiles) {
        return Math.min(100, Math.max(1, (int) Math.ceil(profiles / (double) PAGE_SIZE)));
    }

    /** Worst-case price of one extraction: search pages plus email search per profile. */
    static double estimatedCostUsd(int profiles) {
        return pagesFor(profiles) * PAGE_PRICE_USD + profiles * PROFILE_PRICE_USD;
    }

    /**
     * Fails before starting a run the account cannot pay for, so the operator is
     * told to switch {@code APIFY_TOKEN} instead of discovering a paused run.
     */
    public void ensureCredit(int profiles) {
        double remaining;
        try {
            remaining = remainingCreditUsd();
        } catch (EnrichmentException unavailable) {
            return; // Monitoring is best-effort: the run itself reports a real refusal.
        }
        double estimate = estimatedCostUsd(profiles);
        if (remaining + 0.0001 < estimate)
            throw new EnrichmentException(String.format(
                    "Crédit insuffisant sur ce compte (≈ %.2f $ restants, %.2f $ requis). "
                            + "Changez APIFY_TOKEN puis relancez.", remaining, estimate));
    }

    /** Credit left on the current billing cycle for the token's account. */
    public double remainingCreditUsd() {
        JsonNode account = getData("/v2/users/me");
        double credits = account.path("plan").path("monthlyUsageCreditsUsd").asDouble(5);
        JsonNode usage = getData("/v2/users/me/usage/monthly");
        double used = usage.path("totalUsageCreditsUsdAfterVolumeDiscount").asDouble(0);
        return Math.max(0, credits - used);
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

    private JsonNode getData(String uri) {
        try {
            JsonNode response = http.get().uri(uri).retrieve().body(JsonNode.class);
            JsonNode data = response == null ? null : response.path("data");
            return data == null ? com.fasterxml.jackson.databind.node.NullNode.getInstance() : data;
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
