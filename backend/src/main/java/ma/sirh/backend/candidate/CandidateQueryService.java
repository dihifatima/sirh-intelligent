package ma.sirh.backend.candidate;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class CandidateQueryService {
    private final CandidateRepository repository;
    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;

    public CandidateQueryService(CandidateRepository repository, JdbcTemplate jdbc, ObjectMapper mapper) {
        this.repository = repository;
        this.jdbc = jdbc;
        this.mapper = mapper;
    }

    @Transactional(readOnly = true)
    public CandidatePage list(int page, int size) {
        Long totalObj = jdbc.queryForObject("SELECT count(*) FROM candidates", Long.class);
        long total = totalObj == null ? 0L : totalObj;
        List<CandidateSummary> content = jdbc.query(
                """
                SELECT c.id, c.full_name, c.city,
                       (SELECT count(*) FROM cv_activities a WHERE a.candidate_id = c.id) AS activity_count
                FROM candidates c
                ORDER BY c.id ASC
                LIMIT ? OFFSET ?
                """,
                (rs, rowNum) -> new CandidateSummary(
                        rs.getLong("id"),
                        rs.getString("full_name"),
                        rs.getString("city"),
                        rs.getLong("activity_count")),
                size,
                (long) page * size);
        int totalPages = total == 0 ? 0 : (int) ((total + size - 1) / size);
        return new CandidatePage(content, page, size, total, totalPages);
    }

    @Transactional(readOnly = true)
    public CandidateProfile get(long id) {
        var candidate = repository.findById(id).orElse(null);
        if (candidate == null) return null;
        var stored = loadAnalysis(candidate.id);

        return new CandidateProfile(
                candidate.id,
                candidate.fullName,
                candidate.email,
                candidate.phone,
                candidate.city,
                candidate.source,
                candidate.sourceUrl,
                candidate.contactStatus,
                loadIdentityProofs(candidate, stored),
                loadSkills(candidate.id),
                loadEvents(candidate.id, stored),
                stored.analysis());
    }

    private List<CandidateProfile.IdentityProof> loadIdentityProofs(Candidate candidate, StoredAnalysis stored) {
        List<CandidateProfile.IdentityProof> proofs = new ArrayList<>();
        if (stored.analysis() != null) {
            JsonNode draft = stored.analysis().path("draft");
            addIdentityProof(proofs, CandidateProfile.FieldName.FULL_NAME, candidate.fullName, draft.path("name"), stored);
            addIdentityProof(proofs, CandidateProfile.FieldName.EMAIL, candidate.email, draft.path("email"), stored);
            addIdentityProof(proofs, CandidateProfile.FieldName.PHONE, candidate.phone, draft.path("phone"), stored);
            addIdentityProof(proofs, CandidateProfile.FieldName.CITY, candidate.city, draft.path("residence_city"), stored);
        }
        if (proofs.stream().anyMatch(proof -> proof.fieldName() == CandidateProfile.FieldName.CITY)) return proofs;
        proofs.addAll(jdbc.query(
                """
                SELECT city_display, city_block_id FROM cv_residences WHERE candidate_id = ?
                """,
                (rs, rowNum) -> new CandidateProfile.IdentityProof(
                        CandidateProfile.FieldName.CITY,
                        rs.getString("city_display"),
                        sourcePage(stored.blocks().get(rs.getInt("city_block_id")), 1),
                        rs.getInt("city_block_id")),
                candidate.id));
        return proofs;
    }

    private static void addIdentityProof(List<CandidateProfile.IdentityProof> proofs,
            CandidateProfile.FieldName field, String value, JsonNode fact, StoredAnalysis stored) {
        if (value == null || value.isBlank() || !value.equals(fact.path("text").asText())) return;
        int id = fact.path("block_id").asInt(-1);
        JsonNode block = stored.blocks().get(id);
        int page = sourcePage(block, 0);
        if (page > 0 && block.path("text").asText().contains(value)) {
            proofs.add(new CandidateProfile.IdentityProof(field, value, page, id));
        }
    }

    private static int sourcePage(JsonNode block, int fallback) {
        if (block != null) {
            for (JsonNode page : block.path("pages")) {
                if (page.isInt() && page.intValue() > 0) return page.intValue();
            }
        }
        return fallback;
    }

    private List<CandidateProfile.Skill> loadSkills(long candidateId) {
        return jdbc.query(
                """
                SELECT sf.display_name,
                       COALESCE(MIN(so.evidence_block_id), 1) AS source_block
                FROM cv_skill_facts sf
                LEFT JOIN cv_skill_occurrences so
                       ON so.candidate_id = sf.candidate_id AND so.canonical_key = sf.canonical_key
                WHERE sf.candidate_id = ?
                GROUP BY sf.canonical_key, sf.display_name
                ORDER BY sf.canonical_key
                """,
                (rs, rowNum) -> new CandidateProfile.Skill(
                        rs.getString("display_name"),
                        rs.getString("display_name"),
                        1,
                        rs.getInt("source_block")),
                candidateId);
    }

    private List<CandidateProfile.Event> loadEvents(long candidateId, StoredAnalysis stored) {
        List<CandidateProfile.Event> events = new ArrayList<>();
        events.addAll(jdbc.query(
                """
                SELECT activity_kind, relationship, organization_or_project_name, position_text,
                       start_value, end_value, section_index
                FROM cv_activities
                WHERE candidate_id = ?
                ORDER BY start_value NULLS LAST, section_index, activity_id
                """,
                (rs, rowNum) -> {
                    String kind = rs.getString("activity_kind");
                    String relationship = rs.getString("relationship");
                    CandidateProfile.EventType eventType = "project".equals(kind)
                            ? CandidateProfile.EventType.PROJECT
                            : "internship".equals(relationship)
                                    ? CandidateProfile.EventType.INTERNSHIP
                                    : CandidateProfile.EventType.EXPERIENCE;
                    String org = rs.getString("organization_or_project_name");
                    String pos = rs.getString("position_text");
                    String title = pos != null && !pos.isBlank() ? pos : (org != null ? org : kind);
                    String orgField = "project".equals(kind) ? null : org;
                    return new CandidateProfile.Event(
                            eventType,
                            title,
                            orgField,
                            rs.getString("start_value"),
                            rs.getString("end_value"),
                            null,
                            title,
                            1,
                            rs.getInt("section_index"));
                },
                candidateId));

        events.addAll(jdbc.query(
                """
                SELECT qualification_label, institution_text, dates_raw, section_index,
                       COALESCE(evidence_refs->'qualification_ref'->>'block_id',
                                evidence_refs->'institution_ref'->>'block_id',
                                evidence_refs->'dates_ref'->>'block_id')::integer AS source_block
                FROM cv_education
                WHERE candidate_id = ?
                ORDER BY section_index, record_id
                """,
                (rs, rowNum) -> {
                    String label = rs.getString("qualification_label");
                    String inst = rs.getString("institution_text");
                    String title = label != null ? label : (inst != null ? inst : "Formation");
                    Integer sourceBlock = rs.getObject("source_block", Integer.class);
                    return new CandidateProfile.Event(
                            CandidateProfile.EventType.EDUCATION,
                            title,
                            inst,
                            null,
                            null,
                            rs.getString("dates_raw"),
                            title,
                            sourceBlock == null ? 1 : sourcePage(stored.blocks().get(sourceBlock), 1),
                            sourceBlock == null ? rs.getInt("section_index") : sourceBlock);
                },
                candidateId));

        events.addAll(jdbc.query(
                """
                SELECT label, issuer_text, date_raw, section_index
                FROM cv_certifications
                WHERE candidate_id = ?
                ORDER BY section_index, record_id
                """,
                (rs, rowNum) -> new CandidateProfile.Event(
                        CandidateProfile.EventType.CERTIFICATION,
                        rs.getString("label"),
                        rs.getString("issuer_text"),
                        null,
                        null,
                        rs.getString("date_raw"),
                        rs.getString("label"),
                        1,
                        rs.getInt("section_index")),
                candidateId));

        events.sort(Comparator.comparing(
                CandidateProfile.Event::startDate,
                Comparator.nullsLast(Comparator.naturalOrder())));
        return events;
    }

    private record StoredAnalysis(JsonNode analysis, Map<Integer, JsonNode> blocks) {}

    private StoredAnalysis loadAnalysis(long candidateId) {
        var analyses = jdbc.query(
                "SELECT profile::text AS profile, blocks::text AS blocks FROM cv_analyses WHERE candidate_id = ?",
                (row, index) -> {
                    try {
                        JsonNode storedProfile = mapper.readTree(row.getString("profile"));
                        JsonNode extraction = storedProfile.path("extraction_v2");
                        Map<Integer, JsonNode> blocks = new HashMap<>();
                        ObjectNode pages = mapper.createObjectNode();
                        for (JsonNode block : mapper.readTree(row.getString("blocks"))) {
                            int id = block.path("id").asInt(-1);
                            if (id < 1) continue;
                            blocks.put(id, block);
                            if (block.path("pages").isArray()) pages.set(Integer.toString(id), block.path("pages"));
                        }
                        if (extraction instanceof ObjectNode v2) v2.set("block_pages", pages);
                        return new StoredAnalysis(extraction.isObject() ? extraction : storedProfile, blocks);
                    } catch (JsonProcessingException error) {
                        throw new IllegalStateException("Profil CV enregistré invalide", error);
                    }
                }, candidateId);
        return analyses.isEmpty() ? new StoredAnalysis(null, Map.of()) : analyses.getFirst();
    }
}
