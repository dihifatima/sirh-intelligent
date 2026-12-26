package ma.sirh.backend.enrichment;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import java.math.BigDecimal;
import org.junit.jupiter.api.Test;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class EnrichmentServiceTest {
    private final ObjectMapper mapper = new ObjectMapper();
    private final ApifyLinkedInClient apify = mock(ApifyLinkedInClient.class);
    private final LinkedInProfileIngestor ingestor = mock(LinkedInProfileIngestor.class);
    private final EnrichmentRunRepository runs = mock(EnrichmentRunRepository.class);
    private final EnrichmentService service = new EnrichmentService(runs, apify, ingestor, 350, 5);

    @Test
    void replayAccountsForImportedDuplicateAndSkippedProfilesWithoutScraping() {
        ArrayNode items = mapper.createArrayNode();
        for (int i = 0; i < 4; i++) items.addObject().put("id", "profile-" + i);
        when(apify.fetchRunDataset("existing-run")).thenReturn(new ApifyLinkedInClient.Result(items, 4.0));
        when(ingestor.ingest(any())).thenReturn(
                LinkedInProfileIngestor.Outcome.IMPORTED,
                LinkedInProfileIngestor.Outcome.DUPLICATE,
                LinkedInProfileIngestor.Outcome.MISSING_EMAIL,
                LinkedInProfileIngestor.Outcome.SKIPPED);

        service.executeReplay(42L, "existing-run");

        verify(runs).markRunning(42L);
        verify(runs).recordDataset(42L, 4, BigDecimal.ZERO);
        verify(runs).complete(42L, "SUCCEEDED", 4, 1, 1, 2, BigDecimal.ZERO, null);
        verify(apify, never()).start(any(), any(), any(), anyInt());
    }

    @Test
    void stopsAfterFiveConsecutiveProviderFailures() {
        ArrayNode items = mapper.createArrayNode();
        for (int i = 0; i < 6; i++) items.addObject().put("id", "profile-" + i);
        when(apify.fetchRunDataset("existing-run")).thenReturn(new ApifyLinkedInClient.Result(items, 0.0));
        when(ingestor.ingest(any())).thenThrow(new EnrichmentException("service indisponible"));

        service.executeReplay(7L, "existing-run");

        verify(ingestor, times(5)).ingest(any());
        verify(runs).complete(
                7L, "FAILED", 6, 0, 0, 0, BigDecimal.ZERO,
                "Arrêt anticipé après 5 échecs consécutifs (service indisponible)");
    }
}
