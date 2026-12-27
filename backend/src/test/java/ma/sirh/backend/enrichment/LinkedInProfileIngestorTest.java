package ma.sirh.backend.enrichment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Optional;
import ma.sirh.backend.candidate.Candidate;
import ma.sirh.backend.candidate.CandidateRepository;
import org.junit.jupiter.api.Test;

class LinkedInProfileIngestorTest {
    AiLinkedInIngestClient ai = mock(AiLinkedInIngestClient.class);
    EnrichmentWriter writer = mock(EnrichmentWriter.class);
    CandidateRepository repo = mock(CandidateRepository.class);
    LinkedInProfileIngestor ingestor = new LinkedInProfileIngestor(ai, writer, repo, true, 0);

    static JsonNode json(String value) throws Exception { return new ObjectMapper().readTree(value); }

    @Test void issues() throws Exception {
        assertThat(ingestor.ingest(json("{}"))).isEqualTo(LinkedInProfileIngestor.Outcome.SKIPPED);
        assertThat(ingestor.ingest(json("{\"id\":\"1\"}"))).isEqualTo(LinkedInProfileIngestor.Outcome.MISSING_EMAIL);
        var profile = json("{\"id\":\"1\",\"email\":\"a@b.ma\"}");
        assertThat(ingestor.ingest(profile)).isEqualTo(LinkedInProfileIngestor.Outcome.IMPORTED);
        verify(writer).ingest(any(), any());
        when(repo.findByProviderProfileId("1")).thenReturn(Optional.of(new Candidate()));
        assertThat(ingestor.ingest(profile)).isEqualTo(LinkedInProfileIngestor.Outcome.DUPLICATE);
    }

    @Test void sansEmailAccepteEtDoublonParHash() throws Exception {
        var souple = new LinkedInProfileIngestor(ai, writer, repo, false, 12);
        var profile = json("{\"publicIdentifier\":\"imane-h\"}");
        assertThat(souple.ingest(profile)).isEqualTo(LinkedInProfileIngestor.Outcome.IMPORTED);
        when(repo.findByPdfSha256(anyString())).thenReturn(Optional.of(new Candidate()));
        assertThat(souple.ingest(profile)).isEqualTo(LinkedInProfileIngestor.Outcome.DUPLICATE);
    }

    @Test void urls() throws Exception {
        assertThat(LinkedInProfileIngestor.linkedinUrl(json("{\"url\":\"https://www.linkedin.com/in/x\"}")))
                .endsWith("/in/x");
        assertThat(LinkedInProfileIngestor.linkedinUrl(json("{\"publicIdentifier\":\"abc\"}"))).endsWith("/in/abc");
        assertThat(LinkedInProfileIngestor.linkedinUrl(json("{\"url\":\"http://x.com\"}"))).isEmpty();
    }

    @Test void emails() throws Exception {
        for (String source : new String[] {"{\"emails\":[{\"email\":\"a@b.ma\"}]}", "{\"emails\":[1,\"a@b.ma\"]}",
                "{\"emails\":{\"email\":\"a@b.ma\"}}", "{\"emails\":\"a@b.ma\"}", "{\"contactEmail\":\"a@b.ma\"}"}) {
            assertThat(LinkedInProfileIngestor.extractEmail(json(source))).isEqualTo("a@b.ma");
        }
        assertThat(LinkedInProfileIngestor.extractEmail(json("{\"emails\":[],\"email\":\"faux\"}"))).isEmpty();
    }
}
