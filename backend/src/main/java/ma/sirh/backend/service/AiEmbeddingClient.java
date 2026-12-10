package ma.sirh.backend.service;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import ma.sirh.backend.config.EnrichmentException;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

/** Requests passage vectors from the AI service without invoking the model. */
@Component
public class AiEmbeddingClient {
    private final RestClient http;

    public AiEmbeddingClient(@Qualifier("embedRestClient") RestClient http) {
        this.http = http;
    }

    public List<List<Double>> embed(List<String> texts) {
        if (texts.isEmpty()) return List.of();
        JsonNode response;
        try {
            response = http.post().uri("/embed-passages").body(Map.of("texts", texts))
                    .retrieve().body(JsonNode.class);
        } catch (RestClientException error) {
            throw new EnrichmentException("Service d'indexation indisponible");
        }
        JsonNode embeddings = response == null ? null : response.path("embeddings");
        if (embeddings == null || !embeddings.isArray() || embeddings.size() != texts.size())
            throw new EnrichmentException("Vecteurs d'indexation invalides");
        List<List<Double>> vectors = new ArrayList<>();
        for (JsonNode vector : embeddings) {
            if (!vector.isArray()) throw new EnrichmentException("Vecteur d'indexation invalide");
            List<Double> values = new ArrayList<>();
            for (JsonNode value : vector) values.add(value.asDouble());
            vectors.add(values);
        }
        return vectors;
    }
}
