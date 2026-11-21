package ma.sirh.backend.service;

import com.fasterxml.jackson.databind.JsonNode;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;

@Service
@ConditionalOnProperty(name = "embedding.backfill.run", havingValue = "true")
public class CandidateEmbeddingBackfill {
    private static final int DIMENSIONS = 768;
    private final JdbcTemplate jdbc;
    private final RestClient ollama;
    private final String model;

    public CandidateEmbeddingBackfill(JdbcTemplate jdbc,
            @Value("${embedding.ollama.url:http://127.0.0.1:11434}") String url,
            @Value("${embedding.model:embeddinggemma:300m-qat-q4_0}") String model,
            @Value("${embedding.timeout-seconds:60}") int timeoutSeconds) {
        if (model.isBlank() || timeoutSeconds < 1) throw new IllegalArgumentException("Configuration embeddings invalide");
        this.jdbc = jdbc;
        this.model = model;
        var factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(3));
        factory.setReadTimeout(Duration.ofSeconds(timeoutSeconds));
        this.ollama = RestClient.builder().baseUrl(URI.create(url).toString()).requestFactory(factory).build();
    }

    public BackfillReport run() {
        List<Long> ids = jdbc.queryForList("SELECT id FROM candidates ORDER BY id", Long.class);
        int generated = 0, unchanged = 0;
        for (Long id : ids) {
            if (index(id)) generated++; else unchanged++;
        }
        return new BackfillReport(generated, unchanged);
    }

    public synchronized boolean index(long id) {
        String content = semanticText(id);
        if (content.isBlank()) return false;
        String hash = hash(content);
        var previous = jdbc.query("SELECT model_name, content_hash FROM candidate_embeddings WHERE candidate_id = ?",
                (row, number) -> new Stored(row.getString(1), row.getString(2).trim()), id);
        if (!previous.isEmpty() && previous.getFirst().model().equals(model) && previous.getFirst().hash().equals(hash))
            return false;
        String vector = embed(content);
        jdbc.update("""
            INSERT INTO candidate_embeddings(candidate_id, embedding, model_name, content_hash)
            VALUES (?, CAST(? AS vector), ?, ?)
            ON CONFLICT (candidate_id) DO UPDATE SET embedding = EXCLUDED.embedding,
            model_name = EXCLUDED.model_name, content_hash = EXCLUDED.content_hash,
            updated_at = CURRENT_TIMESTAMP
            """, id, vector, model, hash);
        return true;
    }

    public String semanticText(long id) {
        var lines = new ArrayList<String>();
        jdbc.query("SELECT name FROM candidate_skills WHERE candidate_id = ? ORDER BY id", row -> {
            add(lines, "Compétence", row.getString(1));
        }, id);
        jdbc.query("SELECT title, organization, description FROM candidate_events WHERE candidate_id = ? ORDER BY id", row -> {
            add(lines, "Titre", row.getString(1));
            add(lines, "Organisme", row.getString(2));
            add(lines, "Description", row.getString(3));
        }, id);
        return String.join("\n", lines);
    }

    private static void add(List<String> lines, String label, String value) {
        if (value != null && !value.isBlank()) lines.add(label + " : " + value.strip().replaceAll("\\s+", " "));
    }

    private String embed(String content) {
        JsonNode response;
        try {
            response = ollama.post().uri("/api/embed").body(Map.of("model", model, "input", content))
                    .retrieve().body(JsonNode.class);
        } catch (Exception error) {
            throw new IllegalStateException("Ollama embeddings indisponible : " + error.getClass().getSimpleName(), error);
        }
        JsonNode embeddings = response == null ? null : response.path("embeddings");
        if (embeddings == null || !embeddings.isArray() || embeddings.size() != 1
                || !embeddings.get(0).isArray() || embeddings.get(0).size() != DIMENSIONS)
            throw new IllegalStateException("Dimension Ollama invalide : 768 attendue");
        StringBuilder vector = new StringBuilder("[");
        for (int i = 0; i < DIMENSIONS; i++) {
            JsonNode value = embeddings.get(0).get(i);
            if (!value.isNumber() || !Double.isFinite(value.doubleValue()))
                throw new IllegalStateException("Vecteur Ollama invalide");
            if (i > 0) vector.append(',');
            vector.append(value.doubleValue());
        }
        return vector.append(']').toString();
    }

    private static String hash(String content) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception error) {
            throw new IllegalStateException("SHA-256 indisponible", error);
        }
    }
    private record Stored(String model, String hash) {}
    public record BackfillReport(int generated, int unchanged) {}
}
