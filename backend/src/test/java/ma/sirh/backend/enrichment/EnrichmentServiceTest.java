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

        service.executeReplay(42L, "existing-run", 350);

        verify(runs).markRunning(42L);
        verify(runs).recordDataset(42L, 4, BigDecimal.ZERO);
        verify(runs).complete(42L, "SUCCEEDED", 4, 1, 1, 2, BigDecimal.ZERO, null, 1, 1, 0, 0, 0);
        verify(apify, never()).start(any(), any(), any(), anyInt());
    }

    @Test
    void stopsAfterFiveConsecutiveProviderFailures() {
        ArrayNode items = mapper.createArrayNode();
        for (int i = 0; i < 6; i++) items.addObject().put("id", "profile-" + i);
        when(apify.fetchRunDataset("existing-run")).thenReturn(new ApifyLinkedInClient.Result(items, 0.0));
        when(ingestor.ingest(any())).thenThrow(new EnrichmentException("service indisponible"));

        service.executeReplay(7L, "existing-run", 350);

        verify(ingestor, times(5)).ingest(any());
        verify(runs).complete(
                7L, "FAILED", 6, 0, 0, 0, BigDecimal.ZERO,
                "Arrêt anticipé après 5 échecs consécutifs", 0, 0, 0, 5, 1);
    }

    @Test
    void accountsForTenRowsAndSeparatesActualCostFromSkippedAndFailed() {
        ArrayNode items = mapper.createArrayNode();
        for (int i = 0; i < 10; i++) items.addObject().put("id", "profile-" + i);
        when(apify.start("java", "Casablanca", "", 10))
                .thenReturn(new ApifyLinkedInClient.Start("run", "dataset"));
        when(apify.waitForDataset("run", "dataset"))
                .thenReturn(new ApifyLinkedInClient.Result(items, 0.178));
        when(ingestor.ingest(any()))
                .thenReturn(LinkedInProfileIngestor.Outcome.IMPORTED,
                        LinkedInProfileIngestor.Outcome.IMPORTED,
                        LinkedInProfileIngestor.Outcome.IMPORTED,
                        LinkedInProfileIngestor.Outcome.IMPORTED,
                        LinkedInProfileIngestor.Outcome.DUPLICATE,
                        LinkedInProfileIngestor.Outcome.MISSING_EMAIL,
                        LinkedInProfileIngestor.Outcome.MISSING_EMAIL,
                        LinkedInProfileIngestor.Outcome.SKIPPED)
                .thenThrow(new IllegalArgumentException("invalid"))
                .thenThrow(new EnrichmentException("provider unavailable"));
        service.execute(8L, "java", "Casablanca", "", 10);
        verify(runs).complete(8L, "SUCCEEDED", 10, 4, 1, 4,
                BigDecimal.valueOf(0.178), "1 profil(s) en erreur", 1, 2, 1, 1, 0);
    }

    @Test
    void enforcesLimitEvenWhenProviderReturnsTooManyRows() {
        ArrayNode items = mapper.createArrayNode();
        for (int i = 0; i < 3; i++) items.addObject().put("id", "profile-" + i);
        when(apify.fetchRunDataset("existing-run")).thenReturn(new ApifyLinkedInClient.Result(items, 1));
        when(ingestor.ingest(any())).thenReturn(LinkedInProfileIngestor.Outcome.DUPLICATE);
        service.executeReplay(9L, "existing-run", 1);
        verify(ingestor, times(1)).ingest(any());
        verify(runs).complete(9L, "SUCCEEDED", 3, 0, 1, 0, BigDecimal.ZERO, null, 0, 0, 0, 0, 2);
        verify(apify, never()).start(any(), any(), any(), anyInt());
    }

    @Test
    void nonFailureResetsConsecutiveFailureStreak() {
        ArrayNode items = mapper.createArrayNode();
        for (int i = 0; i < 7; i++) items.addObject().put("id", "profile-" + i);
        when(apify.fetchRunDataset("existing-run")).thenReturn(new ApifyLinkedInClient.Result(items, 0));
        when(ingestor.ingest(any())).thenThrow(new EnrichmentException("provider"), new EnrichmentException("provider"),
                new EnrichmentException("provider"), new EnrichmentException("provider"))
                .thenReturn(LinkedInProfileIngestor.Outcome.DUPLICATE)
                .thenThrow(new EnrichmentException("provider"), new EnrichmentException("provider"));
        service.executeReplay(10L, "existing-run", 350);
        verify(ingestor, times(7)).ingest(any());
        verify(runs).complete(10L, "SUCCEEDED", 7, 0, 1, 0, BigDecimal.ZERO,
                "6 profil(s) en erreur", 0, 0, 0, 6, 0);
    }
}
