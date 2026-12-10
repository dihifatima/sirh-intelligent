package ma.sirh.backend.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.time.LocalDate;
import ma.sirh.backend.dto.VerifiedSearchRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

/** Cosine retrieval in PostgreSQL, followed by evidence verification in Python. */
@Service
public class VerifiedSearchService {
    private static final Logger log = LoggerFactory.getLogger(VerifiedSearchService.class);

    private final JdbcTemplate jdbc;
    private final RestClient ai;
    private final ObjectMapper mapper;

    @Value("${ai.search.max-candidates:40}")
    private int maxCandidates = 40;

    public VerifiedSearchService(JdbcTemplate jdbc, @Qualifier("searchRestClient") RestClient ai, ObjectMapper mapper) {
        this.jdbc = jdbc;
        this.ai = ai;
        this.mapper = mapper;
    }

    public ObjectNode search(VerifiedSearchRequest request) {
        if (request == null || request.query() == null || request.query().isBlank()
                || request.query().length() > 1500)
            throw new IllegalArgumentException("Question requise (1 à 1500 caractères)");
        int page = request.page() == null ? 0 : request.page();
        int size = request.size() == null ? 20 : request.size();
        if (page < 0 || size < 1 || size > 100)
            throw new IllegalArgumentException("Pagination invalide");
        String query = request.query().strip();
        JsonNode prepared = post("/prepare-search", Map.of("query", query));
        JsonNode requirements = prepared.path("requirements");
        if (!requirements.isArray()) throw new SemanticSearchException(502, "Exigences IA invalides");
        if (requirements.size() > 50) throw new SemanticSearchException(400, "Trop d'exigences dans la recherche");
        ObjectNode response = mapper.createObjectNode();
        response.put("query", query);
        response.set("requirements", requirements);
        response.put("page", page);
        response.put("size", size);
        if (prepared.path("needs_clarification").asBoolean(false)) {
            response.put("searchStatus", "needs_clarification");
            response.put("clarification", prepared.path("clarification").asText());
            response.putNull("noMatch");
            response.put("totalElements", 0);
            response.put("totalPages", 0);
            response.set("content", mapper.createArrayNode());
            response.set("excludedCandidates", mapper.createArrayNode());
            return response;
        }
        if (!CandidateImportService.EMBEDDING_MODEL.equals(prepared.path("embedding_model").asText())
                || prepared.path("embedding_dimensions").asInt(-1) != CandidateImportService.DIMENSIONS)
            throw new SemanticSearchException(502, "Modèle d'embedding IA incompatible");
        String vector = vector(prepared.path("query_embedding"));
        Set<String> mandatory = new HashSet<>();
        Set<String> preferences = new HashSet<>();
        Set<String> seen = new HashSet<>();
        for (JsonNode requirement : requirements) {
            String id = requirement.path("id").asText();
            if (id.isBlank() || !seen.add(id))
                throw new SemanticSearchException(502, "Identifiants d'exigences IA invalides");
            if ("preference".equals(requirement.path("importance").asText())) {
                preferences.add(id);
            } else if ("mandatory".equals(requirement.path("importance").asText())) mandatory.add(id);
            else throw new SemanticSearchException(502, "Importance d'exigence IA invalide");
        }
        if (mandatory.isEmpty()) throw new SemanticSearchException(502, "Aucune exigence obligatoire");

        // Exact scan is intentional: all ready CVs are verified before pagination.
        List<CandidateRow> rows = jdbc.query("""
                SELECT c.id, c.full_name, c.city, a.profile::text AS profile,
                       a.blocks::text AS blocks, ranked.similarity
                FROM (SELECT candidate_id,
                             MAX(1 - (embedding <=> CAST(? AS vector))) AS similarity
                      FROM cv_passages GROUP BY candidate_id) ranked
                JOIN cv_analyses a ON a.candidate_id = ranked.candidate_id
                JOIN candidates c ON c.id = ranked.candidate_id
                WHERE a.embedding_model = ? AND a.embedding_dimensions = 4096
                ORDER BY ranked.similarity DESC, c.id
                """, (rs, number) -> new CandidateRow(rs.getLong("id"), rs.getString("full_name"),
                rs.getString("city"), rs.getString("profile"), rs.getString("blocks"),
                rs.getDouble("similarity")), vector, CandidateImportService.EMBEDDING_MODEL);

        List<CandidateRow> verificationRows = rows;
        int cap = Math.max(1, maxCandidates);
        if (rows.size() > cap) {
            log.warn("Verified search capped at {} of {} candidates", cap, rows.size());
            verificationRows = rows.subList(0, cap);
        }

        List<RankedResult> matched = new ArrayList<>();
        ArrayNode excluded = mapper.createArrayNode();
        String asOf = LocalDate.now().toString();
        int unverified = 0;
        for (CandidateRow row : verificationRows) {
            JsonNode profile = parse(row.profile());
            JsonNode blocks = parse(row.blocks());
            ArrayNode identityBlocks = mapper.createArrayNode();
            Set<Integer> identityIds = new HashSet<>();
            for (JsonNode id : profile.path("identity_block_ids")) if (id.isInt()) identityIds.add(id.asInt());
            for (JsonNode block : blocks) if (identityIds.contains(block.path("id").asInt(-1))) identityBlocks.add(block);
            JsonNode verdict;
            try {
                verdict = post("/verify-candidate", Map.of(
                        "requirements", requirements, "profile", profile,
                        "identity_blocks", identityBlocks, "as_of", asOf));
            } catch (SemanticSearchException failure) {
                // A single unverifiable profile must not fail every other result.
                if (failure.status() != 502) throw failure;
                unverified++;
                ObjectNode failed = mapper.createObjectNode();
                failed.put("id", row.id());
                failed.put("name", row.name());
                failed.put("city", row.city());
                failed.put("semanticSimilarity", row.similarity());
                failed.set("requirements", mapper.createArrayNode());
                failed.put("finalStatus", "verification_failed");
                failed.put("error", "Vérification impossible pour ce profil");
                excluded.add(failed);
                continue;
            }
            JsonNode assessments = verdict.path("assessments");
            if (!assessments.isArray() || assessments.size() != requirements.size())
                throw new SemanticSearchException(502, "Vérification IA incomplète");
            Map<String, String> statuses = new HashMap<>();
            for (JsonNode assessment : assessments) {
                String id = assessment.path("requirement_id").asText();
                String status = assessment.path("status").asText();
                if ((!mandatory.contains(id) && !preferences.contains(id))
                        || statuses.putIfAbsent(id, status) != null
                        || !Set.of("satisfied", "not_established", "uncertain").contains(status))
                    throw new SemanticSearchException(502, "Verdict IA invalide");
            }
            if (statuses.size() != requirements.size())
                throw new SemanticSearchException(502, "Verdict IA incomplet");
            boolean accepted = mandatory.stream().allMatch(id -> "satisfied".equals(statuses.get(id)));
            ObjectNode item = mapper.createObjectNode();
            item.put("id", row.id());
            item.put("name", row.name());
            item.put("city", row.city());
            item.put("semanticSimilarity", row.similarity());
            item.set("requirements", assessments);
            String finalStatus = accepted ? "matched"
                    : mandatory.stream().noneMatch(id -> "not_established".equals(statuses.get(id))) ? "needs_review"
                    : mandatory.stream().anyMatch(id -> "satisfied".equals(statuses.get(id))) ? "partial_match"
                    : "not_matched";
            item.put("finalStatus", finalStatus);
            if (accepted) {
                int preferenceCount = (int) preferences.stream().filter(id -> "satisfied".equals(statuses.get(id))).count();
                matched.add(new RankedResult(item, row.similarity(), preferenceCount, row.id()));
            } else excluded.add(item);
        }
        matched.sort(Comparator.comparingInt(RankedResult::preferences).reversed()
                .thenComparing(Comparator.comparingDouble(RankedResult::similarity).reversed())
                .thenComparingLong(RankedResult::id));
        ArrayNode content = mapper.createArrayNode();
        long start = (long) page * size;
        for (long i = start; i < Math.min(start + size, matched.size()); i++)
            content.add(matched.get((int) i).item());
        response.put("searchStatus", matched.isEmpty() ? "no_verified_match" : "matches_found");
        response.putNull("clarification");
        response.put("noMatch", matched.isEmpty());
        response.put("analysisTruncated", verificationRows.size() < rows.size());
        response.put("candidatesAnalyzed", verificationRows.size());
        response.put("candidatesFound", rows.size());
        response.put("candidatesUnverified", unverified);
        response.put("asOf", asOf);
        response.put("totalElements", matched.size());
        response.put("totalPages", (matched.size() + size - 1) / size);
        response.set("content", content);
        response.set("excludedCandidates", excluded);
        return response;
    }

    private JsonNode post(String path, Object body) {
        try {
            JsonNode response = ai.post().uri(path).body(body).retrieve().body(JsonNode.class);
            if (response == null || !response.isObject())
                throw new SemanticSearchException(502, "Réponse IA invalide");
            return response;
        } catch (RestClientResponseException error) {
            log.warn("AI call {} failed with status {}", path, error.getStatusCode().value());
            if (error.getStatusCode().value() == 502)
                throw new SemanticSearchException(502, "/prepare-search".equals(path)
                        ? "La préparation IA de la recherche a échoué"
                        : "La vérification IA du candidat a échoué");
            if (error.getStatusCode().value() == 422 || error.getStatusCode().value() == 413)
                throw new SemanticSearchException(400, "Requête refusée par le filtre de sécurité de l'analyse IA");
            if (error.getStatusCode().value() == 401 || error.getStatusCode().value() == 403)
                throw new SemanticSearchException(503, "Service d'analyse CV non authentifié");
            throw new SemanticSearchException(503, "Service d'analyse CV indisponible");
        } catch (RestClientException error) {
            log.warn("AI call {} failed: {}", path, error.getClass().getSimpleName());
            throw new SemanticSearchException(503, "Service d'analyse CV indisponible");
        }
    }

    private JsonNode parse(String json) {
        try { return mapper.readTree(json); }
        catch (JsonProcessingException error) {
            throw new SemanticSearchException(502, "Profil CV enregistré invalide");
        }
    }

    private static String vector(JsonNode values) {
        if (!values.isArray() || values.size() != CandidateImportService.DIMENSIONS)
            throw new SemanticSearchException(502, "Vecteur de recherche invalide");
        StringBuilder result = new StringBuilder("[");
        for (int i = 0; i < values.size(); i++) {
            JsonNode value = values.get(i);
            if (!value.isNumber() || !Double.isFinite(value.doubleValue()))
                throw new SemanticSearchException(502, "Vecteur de recherche invalide");
            if (i > 0) result.append(',');
            result.append(value.doubleValue());
        }
        return result.append(']').toString();
    }

    private record CandidateRow(long id, String name, String city, String profile, String blocks, double similarity) {}
    private record RankedResult(ObjectNode item, double similarity, int preferences, long id) {}
}
