package ma.sirh.backend.service;

import com.fasterxml.jackson.databind.JsonNode;
import java.net.URI;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import ma.sirh.backend.dto.CandidateSearchRequest;
import ma.sirh.backend.dto.CandidateSemanticSearchPage;
import ma.sirh.backend.dto.CandidateSemanticSearchResult;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.client.RestClient;

@Service
public class CandidateSemanticSearchService {
    private static final int DIMENSIONS = 768;
    private final NamedParameterJdbcTemplate jdbc;
    private final RestClient ollama;
    private final String model;

    public CandidateSemanticSearchService(NamedParameterJdbcTemplate jdbc,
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

    @Transactional(readOnly = true)
    public CandidateSemanticSearchPage search(CandidateSearchRequest request) {
        if (request == null) throw new IllegalArgumentException("Requête requise");
        String query = request.query() == null ? "" : request.query().strip();
        if (query.isBlank() || query.length() > 200) throw new IllegalArgumentException("Question vide ou trop longue");
        String city = request.city() == null ? "" : request.city().strip();
        if (city.length() > 100) throw new IllegalArgumentException("Ville trop longue");
        int page = request.page() == null ? 0 : request.page();
        int size = request.size() == null ? 20 : request.size();
        if (page < 0 || size < 1 || size > 100) throw new IllegalArgumentException("Pagination invalide");
        var required = new LinkedHashSet<String>();
        if (request.requiredSkills() != null) for (String skill : request.requiredSkills()) {
            if (skill == null || skill.isBlank() || skill.length() > 100)
                throw new IllegalArgumentException("Compétence obligatoire invalide");
            required.add(normalize(skill));
        }
        if (required.size() > 30) throw new IllegalArgumentException("Trop de compétences obligatoires");
        var params = new MapSqlParameterSource("model", model);
        var eligible = new StringBuilder(" FROM candidates c JOIN candidate_embeddings e ON e.candidate_id = c.id "
                + "WHERE e.model_name = :model AND vector_dims(e.embedding) = 768");
        if (!city.isEmpty()) {
            eligible.append(" AND lower(btrim(c.city)) = :city");
            params.addValue("city", city.toLowerCase(Locale.ROOT));
        }
        int index = 0;
        for (String skill : required) {
            String parameter = "skill" + index++;
            eligible.append(" AND EXISTS (SELECT 1 FROM candidate_skills s WHERE s.candidate_id = c.id "
                    + "AND regexp_replace(lower(btrim(s.name)), '[[:space:]]+', ' ', 'g') = :")
                    .append(parameter).append(")");
            params.addValue(parameter, skill);
        }
        long total = jdbc.queryForObject("SELECT count(*)" + eligible, params, Long.class);
        if (total == 0) return new CandidateSemanticSearchPage(List.of(), page, size, 0, 0);
        String vector = embed(query);
        params.addValue("vector", vector).addValue("limit", size).addValue("offset", (long) page * size);
        String sql = "SELECT c.id, c.full_name, c.city, "
                + "(1 - (e.embedding <=> CAST(:vector AS vector))) AS score" + eligible
                + " ORDER BY score DESC NULLS LAST, c.id ASC LIMIT :limit OFFSET :offset";
        var rows = jdbc.query(sql, params, (row, number) -> new CandidateRow(row.getLong("id"),
                row.getString("full_name"), row.getString("city"), row.getDouble("score")));
        var results = new ArrayList<CandidateSemanticSearchResult>();
        for (CandidateRow row : rows) {
            var skills = jdbc.queryForList("SELECT name FROM candidate_skills WHERE candidate_id = :id ORDER BY id",
                    Map.of("id", row.id()), String.class);
            var matching = skills.stream().filter(skill -> required.contains(normalize(skill))
                    || queryTerms(query).stream().anyMatch(term -> normalize(skill).contains(term))).distinct().toList();
            var reasons = new ArrayList<String>();
            if (!required.isEmpty()) reasons.add("Compétences obligatoires présentes : " + String.join(", ",
                    matching.stream().filter(skill -> required.contains(normalize(skill))).toList()));
            if (!city.isEmpty()) reasons.add("Ville correspondante : " + row.city());
            reasons.add("Score : similarité cosinus entre la question et le parcours indexé ; ce n'est ni une probabilité ni un niveau de compétence.");
            results.add(new CandidateSemanticSearchResult(row.id(), row.name(), row.city(), row.score(), matching, reasons));
        }
        return new CandidateSemanticSearchPage(results, page, size, total, (int) ((total + size - 1) / size));
    }

    private String embed(String query) {
        JsonNode response;
        try {
            response = ollama.post().uri("/api/embed").body(Map.of("model", model, "input", query))
                    .retrieve().body(JsonNode.class);
        } catch (Exception error) {
            throw new SemanticSearchException(503, "Service d'embeddings Ollama indisponible");
        }
        JsonNode embeddings = response == null ? null : response.path("embeddings");
        if (embeddings == null || !embeddings.isArray() || embeddings.size() != 1
                || !embeddings.get(0).isArray() || embeddings.get(0).size() != DIMENSIONS)
            throw new SemanticSearchException(502, "Vecteur Ollama invalide : 768 dimensions attendues");
        StringBuilder vector = new StringBuilder("[");
        for (int i = 0; i < DIMENSIONS; i++) {
            JsonNode value = embeddings.get(0).get(i);
            if (!value.isNumber() || !Double.isFinite(value.doubleValue()))
                throw new SemanticSearchException(502, "Vecteur Ollama invalide");
            if (i > 0) vector.append(',');
            vector.append(value.doubleValue());
        }
        return vector.append(']').toString();
    }
    private static String normalize(String value) {
        return value.strip().replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
    }
    private static List<String> queryTerms(String query) {
        return List.of(normalize(query).split(" "));
    }
    private record CandidateRow(Long id, String name, String city, double score) {}
}
