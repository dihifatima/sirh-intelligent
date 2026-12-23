package ma.sirh.backend.service;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;
import java.util.List;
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

/** Requests passage vectors from the AI service without invoking the model. */
@Component
public class AiEmbeddingClient {
    static final int MAX_BATCH_SIZE = 100;
    private static final int DEFAULT_MAX_ATTEMPTS = 4;
    private static final long DEFAULT_INITIAL_BACKOFF_MS = 1_000L;
    private static final long MAX_BACKOFF_MS = 30_000L;
    private static final Set<Integer> RETRYABLE_STATUSES = Set.of(429, 502, 503, 504);

    private final RestClient http;
    private final int maxAttempts;
    private final long initialBackoffMs;
    private final LongConsumer sleeper;

    @Autowired
    public AiEmbeddingClient(@Qualifier("embedRestClient") RestClient http) {
        this(http, DEFAULT_MAX_ATTEMPTS, DEFAULT_INITIAL_BACKOFF_MS, AiEmbeddingClient::sleepUnchecked);
    }

    AiEmbeddingClient(RestClient http, int maxAttempts, long initialBackoffMs, LongConsumer sleeper) {
        this.http = http;
        this.maxAttempts = Math.max(1, maxAttempts);
        this.initialBackoffMs = Math.max(0L, initialBackoffMs);
        this.sleeper = sleeper;
    }

    public List<List<Double>> embed(List<String> texts) {
        if (texts == null || texts.isEmpty()) return List.of();
        List<List<Double>> vectors = new ArrayList<>(texts.size());
        for (int offset = 0; offset < texts.size(); offset += MAX_BATCH_SIZE) {
            List<String> batch = texts.subList(offset, Math.min(offset + MAX_BATCH_SIZE, texts.size()));
            vectors.addAll(embedBatch(batch));
        }
        return vectors;
    }

    private List<List<Double>> embedBatch(List<String> batch) {
        JsonNode response = postWithRetry(batch);
        JsonNode embeddings = response == null ? null : response.path("embeddings");
        if (embeddings == null || !embeddings.isArray() || embeddings.size() != batch.size())
            throw new EnrichmentException("Vecteurs d'indexation invalides");
        List<List<Double>> vectors = new ArrayList<>(batch.size());
        for (JsonNode vector : embeddings) {
            if (!vector.isArray()) throw new EnrichmentException("Vecteur d'indexation invalide");
            List<Double> values = new ArrayList<>();
            for (JsonNode value : vector) values.add(value.asDouble());
            vectors.add(values);
        }
        return vectors;
    }

    private JsonNode postWithRetry(List<String> batch) {
        for (int attempt = 0; attempt < maxAttempts; attempt++) {
            try {
                return http.post().uri("/embed-passages").body(Map.of("texts", batch))
                        .retrieve().body(JsonNode.class);
            } catch (RestClientResponseException error) {
                int status = error.getStatusCode().value();
                if (RETRYABLE_STATUSES.contains(status) && attempt + 1 < maxAttempts) {
                    sleeper.accept(retryDelayMs(error, attempt));
                    continue;
                }
                if (status == 429) {
                    throw new EnrichmentException("Quota OpenRouter atteint (429) — réessayez plus tard");
                }
                throw new EnrichmentException("Service d'indexation indisponible");
            } catch (RestClientException error) {
                throw new EnrichmentException("Service d'indexation indisponible");
            }
        }
        throw new EnrichmentException("Service d'indexation indisponible");
    }

    private long retryDelayMs(RestClientResponseException error, int attempt) {
        HttpHeaders headers = error.getResponseHeaders();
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
