package ma.sirh.backend.enrichment;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Optional;
import ma.sirh.backend.candidate.Candidate;
import ma.sirh.backend.candidate.CandidateRepository;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class LinkedInProfileIngestorTest {
    private final ObjectMapper mapper = new ObjectMapper();
    private final AiLinkedInIngestClient ai = mock(AiLinkedInIngestClient.class);
    private final EnrichmentWriter writer = mock(EnrichmentWriter.class);
    private final CandidateRepository candidates = mock(CandidateRepository.class);
    private final LinkedInProfileIngestor ingestor = new LinkedInProfileIngestor(ai, writer, candidates, true, 12);

    @Test
    void skipsMissingIdentityAndRequiredEmailBeforeCallingAi() {
        assertEquals(LinkedInProfileIngestor.Outcome.SKIPPED, ingestor.ingest(mapper.createObjectNode()));
        assertEquals(LinkedInProfileIngestor.Outcome.MISSING_EMAIL,
                ingestor.ingest(mapper.createObjectNode().put("id", "profile-one")));
        verifyNoInteractions(ai, writer);
    }

    @Test
    void deduplicatesProviderIdentityBeforeCallingAi() {
        JsonNode profile = mapper.createObjectNode().put("id", "profile-one").put("email", "person@example.test");
        when(candidates.findByProviderProfileId("profile-one")).thenReturn(Optional.of(new Candidate()));

        assertEquals(LinkedInProfileIngestor.Outcome.DUPLICATE, ingestor.ingest(profile));

        verifyNoInteractions(ai, writer);
    }

    @Test
    void replayRecognizesExistingProfileEvenWithoutEmailInDataset() {
        when(candidates.findByProviderProfileId("profile-one")).thenReturn(Optional.of(new Candidate()));
        assertEquals(LinkedInProfileIngestor.Outcome.DUPLICATE,
                ingestor.ingest(mapper.createObjectNode().put("id", "profile-one")));
        verifyNoInteractions(ai, writer);
    }

    @Test
    void passesSourceProvenanceToSharedWriter() {
        JsonNode profile = mapper.createObjectNode().put("id", "profile-one")
                .put("email", "person@example.test").put("publicIdentifier", "profile-one");
        JsonNode document = mapper.createObjectNode().putObject("profile");
        when(ai.ingest(profile)).thenReturn(document);

        assertEquals(LinkedInProfileIngestor.Outcome.IMPORTED, ingestor.ingest(profile));

        ArgumentCaptor<EnrichmentWriter.Provenance> captured =
                ArgumentCaptor.forClass(EnrichmentWriter.Provenance.class);
        verify(writer).ingest(captured.capture(), same(document));
        EnrichmentWriter.Provenance provenance = captured.getValue();
        assertEquals("profile-one", provenance.providerProfileId());
        assertEquals("https://www.linkedin.com/in/profile-one", provenance.sourceUrl());
        assertEquals("DISCOVERED", provenance.contactStatus());
        assertEquals(12, provenance.retentionMonths());
        assertEquals(64, provenance.pdfSha256().length());
    }
}
