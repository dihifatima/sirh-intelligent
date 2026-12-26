package ma.sirh.backend.candidate;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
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

        return new CandidateProfile(
                candidate.id,
                candidate.fullName,
                candidate.email,
                candidate.phone,
                candidate.city,
                candidate.source,
                candidate.sourceUrl,
                candidate.contactStatus,
                loadIdentityProofs(candidate.id),
                loadSkills(candidate.id),
                loadEvents(candidate.id),
                loadAnalysis(candidate.id));
    }
    private List<CandidateProfile.IdentityProof> loadIdentityProofs(long candidateId) {
        return jdbc.query(
                """
                SELECT city_display, city_block_id FROM cv_residences WHERE candidate_id = ?
                """,
                (rs, rowNum) -> new CandidateProfile.IdentityProof(
                        CandidateProfile.FieldName.CITY,
                        rs.getString("city_display"),
                        1,
                        rs.getInt("city_block_id")),
                candidateId);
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

    private List<CandidateProfile.Event> loadEvents(long candidateId) {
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
                SELECT qualification_label, institution_text, dates_raw, section_index
                FROM cv_education
                WHERE candidate_id = ?
                ORDER BY section_index, record_id
                """,
                (rs, rowNum) -> {
                    String label = rs.getString("qualification_label");
                    String inst = rs.getString("institution_text");
                    String title = label != null ? label : (inst != null ? inst : "Formation");
                    return new CandidateProfile.Event(
                            CandidateProfile.EventType.EDUCATION,
                            title,
                            inst,
                            null,
                            null,
                            rs.getString("dates_raw"),
                            title,
                            1,
                            rs.getInt("section_index"));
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

    private JsonNode loadAnalysis(long candidateId) {
        var analyses = jdbc.queryForList(
                "SELECT profile::text FROM cv_analyses WHERE candidate_id = ?",
                String.class,
                candidateId);
        JsonNode analysis = null;
        if (!analyses.isEmpty()) {
            try {
                JsonNode storedProfile = mapper.readTree(analyses.getFirst());
                JsonNode extractionV2 = storedProfile.path("extraction_v2");
                analysis = extractionV2.isObject() ? extractionV2 : storedProfile;
            } catch (JsonProcessingException error) {
                throw new IllegalStateException("Profil CV enregistré invalide", error);
            }
        }
        return analysis;
    }
}
