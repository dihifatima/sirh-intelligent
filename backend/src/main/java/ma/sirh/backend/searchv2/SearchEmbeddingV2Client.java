package ma.sirh.backend.searchv2;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import ma.sirh.backend.service.CandidateImportService;
import ma.sirh.backend.service.SemanticSearchException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

/**
 * Isolated internal Spring Boot client for FastAPI {@code POST /embed-search-v2}.
 *
 * <p>Validates model, dimension (4096), exact hint ID coverage, finite entries,
 * positive norm, and L2 normalization before any pgvector query runs. Never logs
 * hint text, vectors, or provider response bodies.</p>
 */
@Service
public class SearchEmbeddingV2Client implements QueryEmbeddingProvider {
    private static final Logger log = LoggerFactory.getLogger(SearchEmbeddingV2Client.class);
    public static final int MAX_HINTS = 32;

    private final RestClient ai;
    private final ObjectMapper mapper;

    public SearchEmbeddingV2Client(@Qualifier("searchRestClient") RestClient ai, ObjectMapper mapper) {
        this.ai = ai;
        this.mapper = mapper;
    }

    @Override
    public BatchResult embedHints(List<HintInput> hints) {
        if (hints == null || hints.isEmpty() || hints.size() > MAX_HINTS) {
            throw new IllegalArgumentException("Expected 1 to " + MAX_HINTS + " semantic hints");
        }
        Set<String> expectedIds = new HashSet<>();
        List<Map<String, String>> wireHints = hints.stream().map(h -> {
            if (h == null || h.id() == null || h.id().isBlank() || h.text() == null || h.text().isBlank()) {
                throw new IllegalArgumentException("Semantic hint id and text must be non-blank");
            }
            if (!expectedIds.add(h.id())) {
                throw new IllegalArgumentException("Duplicate semantic hint id");
            }
            return Map.of("id", h.id(), "text", h.text());
        }).toList();

        JsonNode body;
        try {
            body = ai.post()
                    .uri("/embed-search-v2")
                    .body(Map.of("hints", wireHints))
                    .retrieve()
                    .body(JsonNode.class);
        } catch (RestClientResponseException error) {
            int code = error.getStatusCode().value();
            log.warn("STEP 07 /embed-search-v2 HTTP failure status={}", code);
            if (code == 502) {
                throw new SemanticSearchException(502, "La génération d'embeddings IA V2 a échoué");
            }
            throw new SemanticSearchException(503, "Service d'embeddings IA indisponible");
        } catch (RestClientException error) {
            log.warn("STEP 07 /embed-search-v2 transport failure: {}", error.getClass().getSimpleName());
            throw new SemanticSearchException(503, "Service d'embeddings IA indisponible");
        }

        return decodeAndValidate(body, expectedIds);
    }

    public BatchResult decodeAndValidate(JsonNode body, Set<String> expectedIds) {
        if (body == null || !body.isObject()) {
            throw new SemanticSearchException(502, "Réponse d'embeddings IA invalide");
        }
        String model = body.path("embedding_model").asText("");
        int dims = body.path("embedding_dimensions").asInt(-1);
        if (!CandidateImportService.EMBEDDING_MODEL.equalsIgnoreCase(model)
                || dims != CandidateImportService.DIMENSIONS) {
            throw new SemanticSearchException(502, "Modèle d'embedding IA incompatible");
        }
        JsonNode embeddingsNode = body.path("embeddings");
        if (!embeddingsNode.isArray() || embeddingsNode.size() != expectedIds.size()) {
            throw new SemanticSearchException(502, "Lot d'embeddings IA incomplet");
        }

        Map<String, double[]> vectors = new LinkedHashMap<>();
        for (JsonNode item : embeddingsNode) {
            if (!item.isObject()) {
                throw new SemanticSearchException(502, "Élément d'embedding IA invalide");
            }
            String id = item.path("id").asText("");
            if (!expectedIds.contains(id) || vectors.containsKey(id)) {
                throw new SemanticSearchException(502, "Identifiant d'embedding IA invalide ou dupliqué");
            }
            JsonNode arr = item.path("embedding");
            if (!arr.isArray() || arr.size() != CandidateImportService.DIMENSIONS) {
                throw new SemanticSearchException(502, "Dimension d'embedding IA invalide");
            }
            double[] raw = new double[CandidateImportService.DIMENSIONS];
            for (int i = 0; i < CandidateImportService.DIMENSIONS; i++) {
                JsonNode val = arr.get(i);
                if (val == null || !val.isNumber()) {
                    throw new SemanticSearchException(502, "Coordonnée d'embedding non numérique");
                }
                raw[i] = val.doubleValue();
            }
            try {
                vectors.put(id, SemanticRetrievalRepository.validateAndNormalize(raw));
            } catch (IllegalArgumentException error) {
                throw new SemanticSearchException(502, "Norme ou valeur d'embedding IA invalide");
            }
        }
        if (vectors.size() != expectedIds.size()) {
            throw new SemanticSearchException(502, "Lot d'embeddings IA incomplet");
        }
        int batches = Math.max(1, body.path("provider_batch_count").asInt(1));
        return new BatchResult(Map.copyOf(vectors), batches);
    }
}
