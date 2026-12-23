package ma.sirh.backend.service;

import java.time.LocalDate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Persists one enriched profile and its provenance in a single transaction. */
@Service
public class EnrichmentWriter {
    private final CandidateImportService importer;
    private final JdbcTemplate jdbc;

    public EnrichmentWriter(CandidateImportService importer, JdbcTemplate jdbc) {
        this.importer = importer;
        this.jdbc = jdbc;
    }

    @Transactional
    public Long ingest(ApifyProfileMapper.Mapped mapped) {
        Long candidateId = importer.save(mapped.jobId(), mapped.pdfSha256(), mapped.document());
        jdbc.update("""
                UPDATE candidates
                   SET source = 'APIFY',
                       source_url = ?,
                       provider_profile_id = ?,
                       contact_status = ?,
                       retrieved_at = now(),
                       retention_until = ?
                 WHERE id = ?
                """,
                mapped.sourceUrl(), mapped.providerProfileId(), mapped.contactStatus(),
                LocalDate.now().plusMonths(mapped.retentionMonths()), candidateId);
        insertSkillsIfAbsent(candidateId, mapped.skills());
        insertEventsIfAbsent(candidateId, mapped.events());
        return candidateId;
    }

    private void insertSkillsIfAbsent(long candidateId, java.util.List<ApifyProfileMapper.MappedSkill> skills) {
        if (skills == null || skills.isEmpty()) return;
        Integer existing = jdbc.queryForObject(
                "SELECT count(*) FROM candidate_skills WHERE candidate_id = ?", Integer.class, candidateId);
        if (existing != null && existing > 0) return;
        for (ApifyProfileMapper.MappedSkill skill : skills) {
            jdbc.update("""
                    INSERT INTO candidate_skills(candidate_id, name, evidence, source_page, source_block)
                    VALUES (?, ?, ?, ?, ?)
                    """, candidateId, skill.name(), skill.evidence(), skill.sourcePage(), skill.sourceBlock());
        }
    }

    private void insertEventsIfAbsent(long candidateId, java.util.List<ApifyProfileMapper.MappedEvent> events) {
        if (events == null || events.isEmpty()) return;
        Integer existing = jdbc.queryForObject(
                "SELECT count(*) FROM candidate_events WHERE candidate_id = ?", Integer.class, candidateId);
        if (existing != null && existing > 0) return;
        for (ApifyProfileMapper.MappedEvent event : events) {
            jdbc.update("""
                    INSERT INTO candidate_events(
                        candidate_id, type, title, organization, start_date, end_date,
                        description, evidence, source_page, source_block)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """,
                    candidateId, event.type(), event.title(), event.organization(),
                    event.startDate(), event.endDate(), event.description(),
                    event.evidence(), event.sourcePage(), event.sourceBlock());
        }
    }
}
