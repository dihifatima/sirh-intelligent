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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import ma.sirh.backend.dto.VerifiedSearchRequest;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

@Service
@ConditionalOnProperty(name = "ai.v2.enabled", havingValue = "true")
class AiV2Search {
    private final JdbcTemplate jdbc;
    private final RestClient ai;
    private final ObjectMapper mapper;
    private final boolean includeUnknown;
    private final boolean hyde;
    private final int rrfK;
    private final int shortlistSize;

    AiV2Search(JdbcTemplate jdbc, ObjectMapper mapper, @Qualifier("searchRestClient") RestClient ai,
               @Value("${ai.v2.include-unverified:true}") boolean includeUnknown,
               @Value("${ai.v2.hyde-enabled:false}") boolean hyde,
               @Value("${ai.v2.rrf-k:60}") int rrfK,
               @Value("${ai.v2.shortlist-size:40}") int shortlistSize) {
        this.jdbc = jdbc;
        this.mapper = mapper;
        this.ai = ai;
        this.includeUnknown = includeUnknown;
        this.hyde = hyde;
        this.rrfK = Math.clamp(rrfK, 1, 1000);
        this.shortlistSize = Math.clamp(shortlistSize, 30, 50);
    }

    ObjectNode search(VerifiedSearchRequest request) {
        if (request == null || request.query() == null || request.query().isBlank() || request.query().length() > 12000)
            throw new IllegalArgumentException("Question requise (1 à 12 000 caractères)");
        int page = request.page() == null ? 0 : request.page();
        int size = request.size() == null ? 20 : request.size();
        if (page < 0 || size < 1 || size > 100) throw new IllegalArgumentException("Pagination invalide");
        String query = request.query().strip();
        JsonNode prepared = post("/v2/parse-search", Map.of("query", query), false);
        JsonNode requirements = prepared.path("requirements");
        if (!requirements.isArray() || requirements.size() > 100) throw invalid();
        ObjectNode response = mapper.createObjectNode();
        response.put("query", query).put("page", page).put("size", size);
        response.set("requirements", requirements);
        response.set("notices", prepared.path("notices"));
        response.set("clarification", prepared.path("clarification"));
        response.set("structuredQuery", prepared);
        response.put("legacyProfilesPending", jdbc.queryForObject("""
            SELECT count(*) FROM cv_analyses legacy WHERE NOT EXISTS (
                SELECT FROM ai_v2.profiles p WHERE p.candidate_id=legacy.candidate_id AND p.pipeline_version=?
            )
            """, Integer.class, AiV2Store.PIPELINE));
        ArrayNode diagnostics = response.putArray("filters");
        ArrayNode matched = mapper.createArrayNode();
        ArrayNode excluded = response.putArray("excludedCandidates");
        if (prepared.path("needs_clarification").asBoolean()) {
            return finish(response, matched, "NEEDS_CLARIFICATION", prepared);
        }

        List<Filtered> filtered = filter(requirements);
        diagnostics(requirements, filtered, diagnostics);
        List<Filtered> eligible = filtered.stream().filter(Filtered::eligible).toList();
        if (eligible.isEmpty()) {
            JsonNode strongest = null;
            for (JsonNode stat : diagnostics) {
                if (strongest == null || stat.path("eliminated").asInt() > strongest.path("eliminated").asInt())
                    strongest = stat;
            }
            if (strongest != null && strongest.path("eliminated").asInt() > 0) {
                response.put("explanation", "Exigence ayant écarté le plus de profils : " +
                        strongest.path("criterion").asText());
            } else {
                response.put("explanation", "Aucun profil indexé pour cette version de la recherche.");
            }
            return finish(response, matched, filtered.isEmpty() && response.path("legacyProfilesPending").asInt() > 0
                    ? "NEEDS_REVIEW" : "NO_SUITABLE_CANDIDATE", prepared);
        }

        JsonNode vectorResponse = post("/v2/vectors", Map.of(
                "query", query, "semantic_intent", prepared.path("semantic_intent").asText(),
                "hyde", hyde && query.length() < 800), false);
        JsonNode vectors = vectorResponse.path("vectors");
        if (!CandidateImportService.EMBEDDING_MODEL.equals(vectorResponse.path("embedding_model").asText())
                || !vectors.isArray() || vectors.isEmpty() || vectors.size() > 4) throw invalid();
        response.set("hydeCount", vectorResponse.path("hyde_count"));
        response.set("hydeDegraded", vectorResponse.path("hyde_degraded"));
        String ids = ids(eligible.stream().map(Filtered::id).toList());
        Map<Long, Double> similarity = new HashMap<>();
        Map<Long, Double> fused = new HashMap<>();
        List<Hit> keyword = jdbc.query("""
            SELECT candidate_id, ts_rank_cd(search_text, keywords) AS score
            FROM ai_v2.profiles CROSS JOIN websearch_to_tsquery('simple', ?) keywords
            WHERE candidate_id=ANY(?::bigint[]) AND search_text @@ keywords
            ORDER BY score DESC, candidate_id LIMIT ?
            """, (rs, idx) -> new Hit(rs.getLong(1), rs.getDouble(2)), query, ids, shortlistSize);
        fuse(fused, keyword);
        for (int i = 0; i < vectors.size(); i++) {
            String vector = CandidateImportService.vector(vectors.get(i));
            List<Hit> profile = jdbc.query("""
                SELECT candidate_id, 1-(profile_embedding <=> ?::vector) AS score FROM ai_v2.profiles
                WHERE candidate_id=ANY(?::bigint[]) ORDER BY score DESC,candidate_id LIMIT ?
                """, (rs, idx) -> new Hit(rs.getLong(1), rs.getDouble(2)), vector, ids, shortlistSize);
            List<Hit> experiences = jdbc.query("""
                SELECT candidate_id, MAX(1-(embedding <=> ?::vector)) AS score FROM ai_v2.experiences
                WHERE candidate_id=ANY(?::bigint[]) GROUP BY candidate_id
                ORDER BY score DESC,candidate_id LIMIT ?
                """, (rs, idx) -> new Hit(rs.getLong(1), rs.getDouble(2)), vector, ids, shortlistSize);
            fuse(fused, profile);
            fuse(fused, experiences);
            if (i == 0) {
                for (Hit item : profile) similarity.merge(item.id(), item.score(), Math::max);
                for (Hit item : experiences) similarity.merge(item.id(), item.score(), Math::max);
            }
        }
        List<Long> shortlist = fused.keySet().stream()
                .sorted(Comparator.<Long>comparingDouble(fused::get).reversed().thenComparingLong(Long::longValue))
                .limit(shortlistSize).toList();
        // Compute original-query similarity for all shortlisted candidates, including
        // those first surfaced by full text or HyDE.
        jdbc.query("""
            SELECT p.candidate_id, GREATEST(1-(p.profile_embedding <=> q.vector),
                (SELECT max(1-(e.embedding <=> q.vector)) FROM ai_v2.experiences e
                 WHERE e.candidate_id=p.candidate_id)) AS score
            FROM ai_v2.profiles p CROSS JOIN (SELECT ?::vector AS vector) q
            WHERE p.candidate_id=ANY(?::bigint[])
            """, rs -> { similarity.put(rs.getLong(1), rs.getDouble(2)); },
                CandidateImportService.vector(vectors.get(0)), ids(shortlist));
        Map<Long, JsonNode> flags = eligible.stream().collect(Collectors.toMap(Filtered::id, Filtered::flags));
        Map<Long, ObjectNode> cards = new LinkedHashMap<>();
        ArrayNode rerank = payload(shortlist, flags, similarity, fused, cards);
        JsonNode assessments = post("/v2/rerank", Map.of("requirements", requirements, "candidates", rerank), true);
        if (!assessments.isArray() || assessments.size() != cards.size()) throw invalid();
        List<ObjectNode> ordered = new ArrayList<>();
        Map<String, JsonNode> criteriaById = new HashMap<>();
        for (JsonNode requirement : requirements) criteriaById.put(requirement.path("id").asText(), requirement);
        for (JsonNode result : assessments) {
            ObjectNode card = cards.remove(result.path("id").asLong());
            if (card == null || !result.path("requirements").isArray() ||
                    result.path("requirements").size() != requirements.size()) throw invalid();
            card.setAll((ObjectNode) result);
            ArrayNode matching = card.putArray("matchingSkills");
            ArrayNode missing = card.putArray("missingSkills");
            ArrayNode unknown = card.putArray("unverifiedSkills");
            var foundIds = new HashSet<String>();
            boolean mandatoryMet = true;
            for (JsonNode assessment : result.path("requirements")) {
                JsonNode criterion = criteriaById.get(assessment.path("requirement_id").asText());
                if (criterion == null || !foundIds.add(criterion.path("id").asText())) throw invalid();
                if ("mandatory".equals(criterion.path("importance").asText()))
                    mandatoryMet &= "MET".equals(assessment.path("verdict").asText());
                if (!"skill".equals(criterion.path("kind").asText())) continue;
                ArrayNode target = switch (assessment.path("verdict").asText()) {
                    case "MET" -> matching;
                    case "MISSING" -> missing;
                    default -> unknown;
                };
                target.add(criterion.path("criterion").asText());
            }
            if ("matched".equals(card.path("finalStatus").asText()) && !mandatoryMet) throw invalid();
            ordered.add(card);
        }
        ordered.sort(Comparator.<ObjectNode>comparingDouble(node -> node.path("rerankingScore").asDouble()).reversed()
                .thenComparing(Comparator.<ObjectNode>comparingDouble(node -> node.path("hybridRetrievalScore").asDouble()).reversed())
                .thenComparingLong(node -> node.path("id").asLong()));
        boolean needsReview = false;
        for (ObjectNode item : ordered) {
            if ("matched".equals(item.path("finalStatus").asText())) {
                matched.add(item);
            } else {
                excluded.add(item);
                needsReview |= "needs_review".equals(item.path("finalStatus").asText());
            }
        }
        return finish(response, matched, !matched.isEmpty() ? "MATCH_FOUND" :
                needsReview ? "NEEDS_REVIEW" : "NO_SUITABLE_CANDIDATE", prepared);
    }

    private List<Filtered> filter(JsonNode requirements) {
        return jdbc.query("""
            SELECT p.candidate_id, COALESCE(f.flags,'{}'::jsonb)::text AS flags, COALESCE(f.eligible,true) AS eligible
            FROM ai_v2.profiles p LEFT JOIN LATERAL (
                SELECT jsonb_object_agg(value->>'id',s.verdict) AS flags,
                       bool_and(value->>'importance'<>'mandatory' OR s.verdict='MET'
                                OR (? AND s.verdict='UNVERIFIED')) AS eligible
                FROM jsonb_array_elements(?::jsonb), LATERAL (
                    SELECT ai_v2.filter_status(p,value) AS verdict
                ) s
                WHERE value->>'kind'<>'semantic'
            ) f ON true
            WHERE p.pipeline_version=? AND p.embedding_model=?
            """, (rs, idx) -> new Filtered(rs.getLong(1), json(rs.getString(2)), rs.getBoolean(3)),
                includeUnknown, requirements.toString(), AiV2Store.PIPELINE, CandidateImportService.EMBEDDING_MODEL);
    }

    private void diagnostics(JsonNode requirements, List<Filtered> filtered, ArrayNode output) {
        List<Filtered> remaining = new ArrayList<>(filtered);
        for (JsonNode requirement : requirements) {
            if (!"mandatory".equals(requirement.path("importance").asText()) ||
                    "semantic".equals(requirement.path("kind").asText())) continue;
            String id = requirement.path("id").asText();
            int before = remaining.size();
            long unknown = remaining.stream().filter(row -> "UNVERIFIED".equals(row.flags().path(id).asText())).count();
            remaining.removeIf(row -> {
                String state = row.flags().path(id).asText();
                return "MISSING".equals(state) || (!includeUnknown && "UNVERIFIED".equals(state));
            });
            output.addObject().put("id", id).put("criterion", requirement.path("criterion").asText())
                    .put("before", before).put("after", remaining.size())
                    .put("eliminated", before - remaining.size()).put("unknown", unknown);
        }
    }

    private ArrayNode payload(List<Long> shortlist, Map<Long, JsonNode> flags, Map<Long, Double> similarity,
                              Map<Long, Double> scores, Map<Long, ObjectNode> cards) {
        ArrayNode candidates = mapper.createArrayNode();
        jdbc.query("""
            SELECT p.candidate_id,coalesce(p.profile#>>'{identity,name,value}',c.full_name) AS full_name,
                   coalesce(p.profile#>>'{location,city,value}',c.city) AS city,p.profile::text,p.derived::text,p.blocks::text,
                   p.legacy_projection::text,COALESCE(l.entities,'[]'::jsonb)::text AS entities
            FROM ai_v2.profiles p JOIN candidates c ON c.id=p.candidate_id LEFT JOIN LATERAL (
                SELECT jsonb_agg(jsonb_build_object('kind',e.kind,'raw',link.raw_label,'provenance',link.provenance,
                    'keys',to_jsonb(ARRAY[e.canonical_key]) || COALESCE((
                        SELECT jsonb_agg(DISTINCT a.alias_key) FROM ai_v2.aliases a
                        WHERE a.entity_id=e.id AND NOT EXISTS (
                            SELECT FROM ai_v2.aliases collision JOIN ai_v2.entities other ON other.id=collision.entity_id
                            WHERE collision.alias_key=a.alias_key AND other.kind=e.kind AND other.id<>e.id
                        )), '[]'::jsonb))) AS entities
                FROM ai_v2.entity_links link JOIN ai_v2.entities e ON e.id=link.entity_id
                WHERE link.candidate_id=p.candidate_id
            ) l ON true WHERE p.candidate_id=ANY(?::bigint[])
            """, rs -> {
            long id = rs.getLong(1);
            JsonNode derived = json(rs.getString("derived"));
            JsonNode structured = json(rs.getString("profile"));
            ObjectNode candidate = candidates.addObject().put("id", id);
            candidate.set("profile", structured);
            candidate.set("derived", derived);
            candidate.set("blocks", json(rs.getString("blocks")));
            candidate.set("legacy", json(rs.getString("legacy_projection")));
            candidate.set("filters", flags.get(id));
            candidate.set("entities", json(rs.getString("entities")));
            ObjectNode card = mapper.createObjectNode().put("id", id).put("name", rs.getString("full_name"))
                    .put("city", rs.getString("city")).put("semanticSimilarity", similarity.getOrDefault(id, 0.0))
                    .put("hybridRetrievalScore", scores.get(id));
            card.set("currentTitle", derived.path("current_title"));
            card.set("professionalExperienceMonths", derived.path("professional_experience_months"));
            card.set("internshipExperienceMonths", derived.path("internship_experience_months"));
            card.set("apprenticeshipExperienceMonths", derived.path("apprenticeship_experience_months"));
            card.set("seniority", derived.path("seniority_by_years"));
            card.set("seniorityByTitle", derived.path("seniority_by_title"));
            card.set("languages", derived.path("normalized_languages"));
            cards.put(id, card);
        }, ids(shortlist));
        return candidates;
    }

    private ObjectNode finish(ObjectNode response, ArrayNode matched, String decision, JsonNode prepared) {
        response.put("decision", decision);
        response.put("searchStatus", switch (decision) {
            case "NEEDS_CLARIFICATION" -> "needs_clarification";
            case "MATCH_FOUND" -> "matches_found";
            default -> "no_verified_match";
        });
        if ("NEEDS_CLARIFICATION".equals(decision)) response.putNull("noMatch");
        else response.put("noMatch", matched.isEmpty());
        int size = response.path("size").asInt();
        long start = (long) response.path("page").asInt() * size;
        response.put("totalElements", matched.size()).put("totalPages", (matched.size() + size - 1) / size);
        ArrayNode content = response.putArray("content");
        for (long index = start; index < Math.min(start + size, matched.size()); index++)
            content.add(matched.get((int) index));
        UUID event = UUID.randomUUID();
        response.put("searchId", event.toString());
        ArrayNode statuses = mapper.createArrayNode();
        for (JsonNode item : matched) statuses.addObject().put("id", item.path("id").asLong()).put("status", "matched");
        for (JsonNode item : response.path("excludedCandidates")) {
            statuses.addObject().put("id", item.path("id").asLong()).put("status", item.path("finalStatus").asText());
        }
        ObjectNode metrics = mapper.createObjectNode().put("matched", matched.size()).put("evaluated", statuses.size());
        metrics.put("legacyPending", response.path("legacyProfilesPending").asInt());
        metrics.put("hydeCount", response.path("hydeCount").asInt());
        jdbc.update("""
            WITH event AS (
                INSERT INTO ai_v2.search_events(id,decision,metrics,prompt_version) VALUES (?,?,?::jsonb,?) RETURNING id
            )
            INSERT INTO ai_v2.search_candidates(search_id,candidate_id,status)
            SELECT event.id,(status->>'id')::bigint,status->>'status'
            FROM event CROSS JOIN jsonb_array_elements(?::jsonb) status
            """, event, decision, metrics.toString(), prepared.path("prompt_version").asText(), statuses.toString());
        return response;
    }

    boolean recordAction(UUID searchId, long candidateId, String action, String reasonCode) {
        if (!"SHORTLIST".equals(action) && !"REJECT".equals(action)) throw new IllegalArgumentException("Action invalide");
        if ("REJECT".equals(action) && (reasonCode == null ||
                !List.of("REQUIREMENTS", "RELEVANCE", "AVAILABILITY").contains(reasonCode)))
            throw new IllegalArgumentException("Motif métier requis");
        if ("SHORTLIST".equals(action) && reasonCode != null)
            throw new IllegalArgumentException("Motif réservé aux rejets");
        return jdbc.update("""
            INSERT INTO ai_v2.recruiter_actions(search_id,candidate_id,action,reason_code)
            SELECT search_id,candidate_id,?,? FROM ai_v2.search_candidates WHERE search_id=? AND candidate_id=?
            """, action, reasonCode, searchId, candidateId) == 1;
    }

    private void fuse(Map<Long, Double> fused, List<Hit> ranking) {
        for (int index = 0; index < ranking.size(); index++)
            fused.merge(ranking.get(index).id(), 1.0 / (rrfK + index + 1), Double::sum);
    }

    private JsonNode post(String path, Object body, boolean array) {
        try {
            JsonNode result = ai.post().uri(path).body(body).retrieve().body(JsonNode.class);
            if (result == null || (array ? !result.isArray() : !result.isObject())) throw invalid();
            return result;
        } catch (RestClientException error) {
            throw new SemanticSearchException(502, "Traitement AI V2 indisponible");
        }
    }

    private JsonNode json(String text) {
        try { return mapper.readTree(text); }
        catch (JsonProcessingException error) { throw invalid(); }
    }

    private static SemanticSearchException invalid() {
        return new SemanticSearchException(502, "Réponse AI V2 invalide");
    }

    private static String ids(List<Long> ids) {
        return ids.stream().map(String::valueOf).collect(Collectors.joining(",", "{", "}"));
    }

    private record Filtered(long id, JsonNode flags, boolean eligible) {}
    private record Hit(long id, double score) {}
}
