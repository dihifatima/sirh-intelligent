package ma.sirh.backend.service;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.Map;
import java.util.Set;
import java.util.function.LongConsumer;
import ma.sirh.backend.config.EnrichmentException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

/**
 * Calls FastAPI {@code POST /ingest-linkedin-v2} to deterministically normalize
 * an Apify LinkedIn JSON profile into the V2 schema and compute its Qwen passage embeddings.
 */
@Component
public class AiLinkedInIngestClient {
    private static final int DEFAULT_MAX_ATTEMPTS = 4;
    private static final long DEFAULT_INITIAL_BACKOFF_MS = 1_000L;
    private static final long MAX_BACKOFF_MS = 30_000L;
    private static final Set<Integer> RETRYABLE_STATUSES = Set.of(429, 502, 503, 504);

    private final RestClient http;
    private final int maxAttempts;
    private final long initialBackoffMs;
    private final LongConsumer sleeper;

    @Autowired
    public AiLinkedInIngestClient(@Qualifier("enrichmentRestClient") RestClient http) {
        this(http, DEFAULT_MAX_ATTEMPTS, DEFAULT_INITIAL_BACKOFF_MS, AiLinkedInIngestClient::sleepUnchecked);
    }

    AiLinkedInIngestClient(RestClient http, int maxAttempts, long initialBackoffMs, LongConsumer sleeper) {
        this.http = http;
        this.maxAttempts = Math.max(1, maxAttempts);
        this.initialBackoffMs = Math.max(0L, initialBackoffMs);
        this.sleeper = sleeper;
    }

    /**
     * Converts one Apify profile into the V2 analysis + embedded passages document.
     *
     * @throws IllegalArgumentException when the profile lacks exploitable structure (HTTP 422)
     * @throws EnrichmentException when the AI service or OpenRouter embeddings fail
     */
    public JsonNode ingest(JsonNode rawApifyProfile) {
        for (int attempt = 0; attempt < maxAttempts; attempt++) {
            try {
                JsonNode response = http.post()
                        .uri("/ingest-linkedin-v2")
                        .body(Map.of("profile", rawApifyProfile))
                        .retrieve()
                        .body(JsonNode.class);
                if (response == null || !response.isObject() || !response.path("profile").isObject()) {
                    throw new EnrichmentException("Réponse V2 d'indexation LinkedIn invalide");
                }
                return response;
            } catch (RestClientResponseException error) {
                int status = error.getStatusCode().value();
                if (status == 422) {
                    throw new IllegalArgumentException("Profil LinkedIn sans expérience ni compétence exploitable");
                }
                if (RETRYABLE_STATUSES.contains(status) && attempt + 1 < maxAttempts) {
                    sleeper.accept(retryDelayMs(error, attempt));
                    continue;
                }
                if (status == 429) {
                    throw new EnrichmentException("Quota OpenRouter atteint (429) — réessayez plus tard");
                }
                throw new EnrichmentException("Service d'indexation V2 indisponible (" + status + ")");
            } catch (RestClientException error) {
                if (attempt + 1 < maxAttempts) {
                    sleeper.accept(retryDelayMs(null, attempt));
                    continue;
                }
                throw new EnrichmentException("Service d'indexation V2 injoignable");
            }
        }
        throw new EnrichmentException("Service d'indexation V2 indisponible");
    }

    private long retryDelayMs(RestClientResponseException error, int attempt) {
        HttpHeaders headers = error == null ? null : error.getResponseHeaders();
        String retryAfter = headers == null ? null : headers.getFirst(HttpHeaders.RETRY_AFTER);
        if (retryAfter != null && !retryAfter.isBlank()) {
            try {
                long seconds = Long.parseLong(retryAfter.strip());
                if (seconds > 0) return Math.min(seconds * 1_000L, MAX_BACKOFF_MS);
            } catch (NumberFormatException ignored) {
                // Fall back to exponential backoff.
            }
        }
        long exponential = initialBackoffMs << Math.min(attempt, 10);
        return Math.min(exponential, MAX_BACKOFF_MS);
    }

    private static void sleepUnchecked(long delayMs) {
        if (delayMs <= 0) return;
        try {
            Thread.sleep(delayMs);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new EnrichmentException("Indexation interrompue");
        }
    }
}
