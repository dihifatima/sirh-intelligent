package ma.sirh.backend.enrichment;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class EnrichmentStartUnitTest {
    @Mock EnrichmentRunRepository runs;
    @Mock ApifyLinkedInClient apify;
    @Mock LinkedInProfileIngestor ingestor;

    private EnrichmentService service() {
        return new EnrichmentService(runs, apify, ingestor, 20, 2);
    }

    @Test void rejectsInvalidRequests() {
        EnrichmentService service = service();
        for (EnrichmentRequest bad : new EnrichmentRequest[] {
                null,
                new EnrichmentRequest(" ", null, null, 1),
                new EnrichmentRequest("q".repeat(301), null, null, 1),
                new EnrichmentRequest("java", "l".repeat(121), null, 1),
                new EnrichmentRequest("java", null, "t".repeat(121), 1),
                new EnrichmentRequest("java", null, null, 0),
                new EnrichmentRequest("java", null, null, 21)}) {
            assertThrows(IllegalArgumentException.class, () -> service.start(bad, "alice"));
        }
        verifyNoMoreInteractions(runs, apify, ingestor);
    }

    @Test void exposesConfiguredLimitAndHardCap() {
        assertEquals(20, service().maxProfiles());
        assertEquals(350, new EnrichmentService(runs, apify, ingestor, 500, 2).maxProfiles());
        assertThrows(IllegalArgumentException.class, () ->
                new EnrichmentService(runs, apify, ingestor, 500, 2)
                        .start(new EnrichmentRequest("java", null, null, 351), "alice"));
        verifyNoInteractions(runs, apify, ingestor);
    }

    @Test void enforcesDailyQuota() {
        when(runs.countToday()).thenReturn(2);
        EnrichmentService service = service();
        EnrichmentRequest request = new EnrichmentRequest("java", null, null, null);
        assertThrows(IllegalStateException.class, () -> service.start(request, "alice"));
        verify(apify).ensureCredit(10);
        verify(runs, never()).createQueued(anyString(), anyString(), anyInt(), anyString());
    }
}
