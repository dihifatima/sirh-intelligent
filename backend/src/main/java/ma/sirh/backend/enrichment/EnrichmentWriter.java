package ma.sirh.backend.enrichment;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.LocalDate;
import java.util.UUID;
import ma.sirh.backend.ingestion.CandidateImportService;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Persists one V2-normalized LinkedIn profile and its provenance in a single transaction.
 *
 * <p>Delegates core candidate, analysis, passage embeddings, and V2 relational
 * fact-table projection ({@code cv_fact_sets}, {@code cv_activities},
 * {@code cv_skill_occurrences}, {@code cv_languages}, {@code cv_residences},
 * {@code cv_roles}) to {@link CandidateImportService}.</p>
 */
@Service
public class EnrichmentWriter {
    public record Provenance(
            UUID jobId,
            String pdfSha256,
            String sourceUrl,
            String providerProfileId,
            String contactStatus,
            int retentionMonths) {}

    private final CandidateImportService importer;
    private final JdbcTemplate jdbc;

    public EnrichmentWriter(CandidateImportService importer, JdbcTemplate jdbc) {
        this.importer = importer;
        this.jdbc = jdbc;
    }

    @Transactional
    public Long ingest(Provenance provenance, JsonNode v2Document) {
        Long candidateId = importer.save(provenance.jobId(), provenance.pdfSha256(), v2Document);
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
                provenance.sourceUrl(),
                provenance.providerProfileId(),
                provenance.contactStatus(),
                LocalDate.now().plusMonths(provenance.retentionMonths()),
                candidateId);
        return candidateId;
    }
}
