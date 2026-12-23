package ma.sirh.backend.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

class EnrichmentWriterTest {
    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void persistsProvenanceSkillsAndEventsWhenAbsent() {
        CandidateImportService importer = mock(CandidateImportService.class);
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        ObjectNode doc = mapper.createObjectNode();
        UUID jobId = UUID.randomUUID();
        var mapped = new ApifyProfileMapper.Mapped(
                jobId, "a".repeat(64), doc, "https://linkedin.com/in/test", "urn:1", "DISCOVERED", 12,
                List.of(new ApifyProfileMapper.MappedSkill("Java", "Compétences : Java", 1, 3)),
                List.of(new ApifyProfileMapper.MappedEvent(
                        "EXPERIENCE", "Backend Dev", "Acme", "2021-01", null, "Spring", "Backend Dev — Acme", 1, 2)));
        when(importer.save(jobId, "a".repeat(64), doc)).thenReturn(42L);
        when(jdbc.queryForObject(anyString(), eq(Integer.class), eq(42L))).thenReturn(0, 0);

        Long id = new EnrichmentWriter(importer, jdbc).ingest(mapped);

        assertEquals(42L, id);
        verify(jdbc).update(contains("UPDATE candidates"), eq("https://linkedin.com/in/test"),
                eq("urn:1"), eq("DISCOVERED"), any(), eq(42L));
        verify(jdbc).update(contains("INSERT INTO candidate_skills"), eq(42L), eq("Java"),
                eq("Compétences : Java"), eq(1), eq(3));
        verify(jdbc).update(contains("INSERT INTO candidate_events"), eq(42L), eq("EXPERIENCE"),
                eq("Backend Dev"), eq("Acme"), eq("2021-01"), eq(null), eq("Spring"),
                eq("Backend Dev — Acme"), eq(1), eq(2));
    }

    @Test
    void doesNotDuplicateSkillsOrEventsWhenAlreadyPresent() {
        CandidateImportService importer = mock(CandidateImportService.class);
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        ObjectNode doc = mapper.createObjectNode();
        UUID jobId = UUID.randomUUID();
        var mapped = new ApifyProfileMapper.Mapped(
                jobId, "b".repeat(64), doc, "https://linkedin.com/in/test", "urn:2", "DISCOVERED", 12,
                List.of(new ApifyProfileMapper.MappedSkill("Java", "Compétences : Java", 1, 3)),
                List.of(new ApifyProfileMapper.MappedEvent(
                        "EXPERIENCE", "Backend Dev", "Acme", "2021-01", null, null, "Backend Dev", 1, 2)));
        when(importer.save(jobId, "b".repeat(64), doc)).thenReturn(43L);
        when(jdbc.queryForObject(anyString(), eq(Integer.class), eq(43L))).thenReturn(2, 1);

        new EnrichmentWriter(importer, jdbc).ingest(mapped);

        verify(jdbc, never()).update(contains("INSERT INTO candidate_skills"), any(), any(), any(), any(), any());
        verify(jdbc, never()).update(contains("INSERT INTO candidate_events"),
                any(), any(), any(), any(), any(), any(), any(), any(), any(), any());
    }
}
