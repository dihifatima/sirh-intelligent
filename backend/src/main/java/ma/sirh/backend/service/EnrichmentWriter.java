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
        return candidateId;
    }
}
