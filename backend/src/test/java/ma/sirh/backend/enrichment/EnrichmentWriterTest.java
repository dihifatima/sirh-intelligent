package ma.sirh.backend.enrichment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.LocalDate;
import java.util.UUID;
import ma.sirh.backend.ingestion.CandidateImportService;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

class EnrichmentWriterTest {
    @Test void enregistreLaProvenance() {
        var importer = mock(CandidateImportService.class);
        var jdbc = mock(JdbcTemplate.class);
        var document = new ObjectMapper().createObjectNode();
        var jobId = UUID.randomUUID();
        when(importer.save(jobId, "sha", document)).thenReturn(5L);
        var provenance = new EnrichmentWriter.Provenance(jobId, "sha", "url", "pid", "NONE", 6);
        assertThat(new EnrichmentWriter(importer, jdbc).ingest(provenance, document)).isEqualTo(5L);
        verify(jdbc).update(anyString(), eq("url"), eq("pid"), eq("NONE"), any(LocalDate.class), eq(5L));
    }
}
