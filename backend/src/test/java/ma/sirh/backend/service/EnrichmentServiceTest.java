package ma.sirh.backend.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import ma.sirh.backend.config.EnrichmentException;
import ma.sirh.backend.dto.EnrichmentRequest;
import ma.sirh.backend.repository.CandidateRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

class EnrichmentServiceTest {
    private final ObjectMapper mapper = new ObjectMapper();
    private JdbcTemplate jdbc;
    private ApifyLinkedInClient client;
    private ApifyProfileMapper profileMapper;
    private AiEmbeddingClient embeddings;
    private EnrichmentWriter writer;
    private CandidateRepository candidates;
    private EnrichmentService service;

    @BeforeEach
    void setUp() {
        jdbc = mock(JdbcTemplate.class);
        client = mock(ApifyLinkedInClient.class);
        profileMapper = mock(ApifyProfileMapper.class);
        embeddings = mock(AiEmbeddingClient.class);
        writer = mock(EnrichmentWriter.class);
        candidates = mock(CandidateRepository.class);
        service = new EnrichmentService(jdbc, client, profileMapper, embeddings, writer, candidates, 350, 2, true);
    }

    private ApifyProfileMapper.Mapped mapped(String urn) {
        ObjectNode document = mapper.createObjectNode();
        document.put("embedding_model", CandidateImportService.EMBEDDING_MODEL);
        document.put("embedding_dimensions", CandidateImportService.DIMENSIONS);
        document.putObject("profile").put("name", "Profil " + urn).put("email", urn + "@example.test");
        document.putArray("passages").addObject().put("section", "experience").put("text", "Java");
        return new ApifyProfileMapper.Mapped(
                UUID.nameUUIDFromBytes(urn.getBytes()), "a".repeat(64), document,
                "https://linkedin.com/in/" + urn, urn, "DISCOVERED", 12);
    }

    private ApifyProfileMapper.Mapped mappedWithoutEmail(String urn) {
        ObjectNode document = mapper.createObjectNode();
        document.put("embedding_model", CandidateImportService.EMBEDDING_MODEL);
        document.put("embedding_dimensions", CandidateImportService.DIMENSIONS);
        document.putObject("profile").put("name", "Profil " + urn);
        document.putArray("passages").addObject().put("section", "experience").put("text", "Java");
        return new ApifyProfileMapper.Mapped(
                UUID.nameUUIDFromBytes(urn.getBytes()), "b".repeat(64), document,
                "https://linkedin.com/in/" + urn, urn, "MISSING", 12);
    }

    @Test
    void rejectsAnEmptyQuery() {
        assertThrows(IllegalArgumentException.class, () -> service.start(new EnrichmentRequest("  ", null, null, 5), "c"));
        assertThrows(IllegalArgumentException.class, () -> service.start(new EnrichmentRequest(null, null, null, 5), "c"));
    }

    @Test
    void rejectsAnOutOfRangeProfileCount() {
        assertThrows(IllegalArgumentException.class,
                () -> service.start(new EnrichmentRequest("Java", null, null, 0), "c"));
        assertThrows(IllegalArgumentException.class,
                () -> service.start(new EnrichmentRequest("Java", null, null, 500), "c"));
    }

    @Test
    void rejectsWhenTheDailyQuotaIsReached() {
        when(jdbc.queryForObject(any(String.class), eq(Integer.class))).thenReturn(2);
        IllegalStateException error = assertThrows(IllegalStateException.class,
                () -> service.start(new EnrichmentRequest("Java", null, null, 5), "c"));
        assertEquals(true, error.getMessage().contains("Quota"));
    }

    @Test
    void importsNewProfilesAndCountsDuplicates() {
        when(jdbc.queryForObject(any(String.class), eq(Long.class))).thenReturn(7L);
        when(jdbc.queryForObject(any(String.class), eq(Integer.class))).thenReturn(0);
        when(client.start("Java", "Casablanca", "", 2)).thenReturn(new ApifyLinkedInClient.Start("run", "set"));
        when(client.waitForDataset("run", "set")).thenReturn(new ApifyLinkedInClient.Result(
                mapper.createArrayNode().add(mapper.createObjectNode()).add(mapper.createObjectNode()), 0.2));
        when(profileMapper.map(any())).thenReturn(mapped("new"), mapped("known"));
        when(candidates.findByJobId(any())).thenReturn(Optional.empty(), Optional.of(new ma.sirh.backend.entity.Candidate()));
        when(embeddings.embed(any())).thenReturn(List.of(List.of(0.5)));
        when(writer.ingest(any())).thenReturn(42L);

        service.execute(7, "Java", "Casablanca", "", 2);

        verify(writer).ingest(any());
        verify(jdbc).update(contains("SUCCEEDED"), eq(2), eq(1), eq(1), eq(0), any(), eq(7L));
    }

    @Test
    void doesNotImportProfilesWithoutARealEmail() {
        when(client.start("Java", "", "", 1)).thenReturn(new ApifyLinkedInClient.Start("run", "set"));
        when(client.waitForDataset("run", "set")).thenReturn(new ApifyLinkedInClient.Result(
                mapper.createArrayNode().add(mapper.createObjectNode()), 0.2));
        when(profileMapper.map(any())).thenReturn(mappedWithoutEmail("no-mail"));

        service.execute(11, "Java", "", "", 1);

        verify(writer, never()).ingest(any());
        verify(jdbc).update(contains("SUCCEEDED"), eq(1), eq(0), eq(0), eq(1), any(), eq(11L));
    }

    @Test
    void skipsOneMalformedProfileWithoutFailingTheRun() {
        when(client.start("Java", "", "", 1)).thenReturn(new ApifyLinkedInClient.Start("run", "set"));
        when(client.waitForDataset("run", "set")).thenReturn(new ApifyLinkedInClient.Result(
                mapper.createArrayNode().add(mapper.createObjectNode()), 0.1));
        when(profileMapper.map(any())).thenThrow(new IllegalArgumentException("Profil sans identifiant"));

        service.execute(8, "Java", "", "", 1);

        verify(writer, never()).ingest(any());
        verify(jdbc).update(contains("SUCCEEDED"), eq(1), eq(0), eq(0), eq(1), any(), eq(8L));
    }

    @Test
    void marksTheRunFailedWhenTheProviderFails() {
        when(client.start(any(), any(), any(), anyInt()))
                .thenThrow(new EnrichmentException("Crédit du fournisseur épuisé"));

        service.execute(9, "Java", "", "", 1);

        verify(jdbc).update(contains("FAILED"), eq("Crédit du fournisseur épuisé"), eq(9L));
    }
}
