package ma.sirh.backend.enrichment;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import com.fasterxml.jackson.databind.JsonNode;
import java.time.LocalDate;
import java.util.UUID;
import ma.sirh.backend.ingestion.CandidateImportService;
import org.springframework.jdbc.core.JdbcTemplate;

@ExtendWith(MockitoExtension.class)
class EnrichmentWriterUnitTest {
    @Mock CandidateImportService importer;
    @Mock JdbcTemplate jdbc;
    @Mock JsonNode document;

    @Test void savesCandidateThenProvenance() {
        UUID job = UUID.randomUUID();
        when(importer.save(job, "hash", document)).thenReturn(5L);
        var provenance = new EnrichmentWriter.Provenance(job, "hash", "url", "pid", "FOUND", 12);

        assertEquals(5L, new EnrichmentWriter(importer, jdbc).ingest(provenance, document));

        verify(jdbc).update(contains("source = 'APIFY'"), eq("url"), eq("pid"), eq("FOUND"),
                any(LocalDate.class), eq(5L));
    }
}
