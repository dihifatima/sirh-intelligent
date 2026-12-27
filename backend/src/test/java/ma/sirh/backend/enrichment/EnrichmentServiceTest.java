package ma.sirh.backend.enrichment;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.util.concurrent.CountDownLatch;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class EnrichmentServiceTest {
    EnrichmentRunRepository runs = mock(EnrichmentRunRepository.class);
    ApifyLinkedInClient apify = mock(ApifyLinkedInClient.class);
    LinkedInProfileIngestor ingestor = mock(LinkedInProfileIngestor.class);
    EnrichmentService service = new EnrichmentService(runs, apify, ingestor, 350, 5);

    static EnrichmentRequest request(String query, String location, String title, Integer max) {
        return new EnrichmentRequest(query, location, title, max);
    }

    ApifyLinkedInClient.Result items(int count) {
        var array = new ObjectMapper().createArrayNode();
        for (int i = 0; i < count; i++) array.addObject().put("id", i);
        return new ApifyLinkedInClient.Result(array, 0.5);
    }

    @Test void requetesInvalides() {
        String longue = "x".repeat(121);
        for (var r : new EnrichmentRequest[] {null, request(null, null, null, null), request(" ", null, null, null),
                request("x".repeat(301), null, null, null), request("q", longue, null, null),
                request("q", null, longue, null), request("q", null, null, 0), request("q", null, null, 351)}) {
            assertThatIllegalArgumentException().isThrownBy(() -> service.start(r, "u"));
        }
        verifyNoInteractions(runs);
    }

    @Test void quotaQuotidien() {
        when(runs.countToday()).thenReturn(5);
        assertThatIllegalStateException().isThrownBy(() -> service.start(request("q", null, null, null), "u"));
    }

    @Test void startExecuteEnArrierePlan() {
        when(runs.createQueued("q", "", 10, "u")).thenReturn(3L);
        assertThat(service.start(request(" q ", null, null, null), "u")).isEqualTo(3);
        verify(runs, timeout(2000)).markRunning(3);
    }

    @Test void fileDAttentePleine() throws Exception {
        var release = new CountDownLatch(1);
        doAnswer(c -> { release.await(); return null; }).when(runs).markRunning(anyLong());
        for (int i = 0; i < 3; i++) service.start(request("q", null, null, 1), "u");
        try {
            assertThatIllegalStateException().isThrownBy(() -> service.start(request("q", null, null, 1), "u"));
            assertThatIllegalStateException().isThrownBy(() -> service.replayApifyRun("abcd", "u"));
            verify(runs, times(2)).markFailed(anyLong(), anyString());
        } finally {
            release.countDown();
        }
    }

    @Test void replay() {
        assertThatIllegalArgumentException().isThrownBy(() -> service.replayRun(1, "u"));
        var sansId = mock(EnrichmentRunResponse.class);
        when(runs.get(2)).thenReturn(sansId);
        assertThatIllegalArgumentException().isThrownBy(() -> service.replayRun(2, "u"));
        when(sansId.apifyRunId()).thenReturn(" ");
        assertThatIllegalArgumentException().isThrownBy(() -> service.replayRun(2, "u"));
        when(sansId.apifyRunId()).thenReturn("abcd");
        when(sansId.query()).thenReturn("q");
        service.replayRun(2, "u");
        verify(runs).createReplay("abcd", "q", null, 0, "u");
        assertThatIllegalArgumentException().isThrownBy(() -> service.replayApifyRun(null, "u"));
        assertThatIllegalArgumentException().isThrownBy(() -> service.replayApifyRun("!", "u"));
    }

    @Test void executeImporteEtCompteLesResultats() {
        var result = items(5);
        when(apify.start("q", "l", "t", 5)).thenReturn(new ApifyLinkedInClient.Start("r", "d"));
        when(apify.waitForDataset("r", "d")).thenReturn(result);
        when(ingestor.ingest(any())).thenReturn(LinkedInProfileIngestor.Outcome.IMPORTED,
                LinkedInProfileIngestor.Outcome.DUPLICATE, LinkedInProfileIngestor.Outcome.SKIPPED,
                LinkedInProfileIngestor.Outcome.MISSING_EMAIL).thenThrow(new IllegalArgumentException("x"));
        service.execute(1, "q", "l", "t", 5);
        verify(runs).complete(1, "SUCCEEDED", 5, 1, 1, 3, BigDecimal.valueOf(0.5), null, 1, 1, 1, 0, 0);
    }

    @Test void aucunEmail() {
        when(apify.fetchRunDataset("r")).thenReturn(items(1));
        when(ingestor.ingest(any())).thenReturn(LinkedInProfileIngestor.Outcome.MISSING_EMAIL);
        service.executeReplay(1, "r", 1);
        verify(runs).complete(eq(1L), eq("SUCCEEDED"), eq(1), eq(0), eq(0), eq(1), eq(BigDecimal.ZERO),
                contains("e-mail"), eq(0), eq(1), eq(0), eq(0), eq(0));
    }

    @Test void arretApresCinqEchecs() {
        for (RuntimeException error : new RuntimeException[] {new EnrichmentException("ko"), new RuntimeException()}) {
            reset(runs, ingestor);
            when(apify.fetchRunDataset("r")).thenReturn(items(8));
            when(ingestor.ingest(any())).thenThrow(error);
            service.executeReplay(1, "r", 8);
            verify(ingestor, times(5)).ingest(any());
            verify(runs).complete(eq(1L), eq("FAILED"), eq(8), eq(0), eq(0), eq(0), any(), contains("Arrêt"), eq(0), eq(0), eq(0), eq(5), eq(3));
        }
    }

    @Test void erreursPartielles() {
        for (RuntimeException error : new RuntimeException[] {new EnrichmentException("ko"), new RuntimeException()}) {
            reset(runs, ingestor);
            when(apify.fetchRunDataset("r")).thenReturn(items(1));
            when(ingestor.ingest(any())).thenThrow(error);
            service.executeReplay(1, "r", 1);
            verify(runs).complete(eq(1L), eq("FAILED"), eq(1), eq(0), eq(0), eq(0), any(), contains("en erreur"), eq(0), eq(0), eq(0), eq(1), eq(0));
        }
    }

    @Test void echecsGlobaux() {
        when(apify.start(any(), any(), any(), anyInt())).thenThrow(new EnrichmentException("a"), new RuntimeException());
        service.execute(1, "q", "", "", 1);
        service.execute(2, "q", "", "", 1);
        verify(runs).markFailed(1, "a");
        verify(runs).markFailed(2, "Import interrompu");
        when(apify.fetchRunDataset(any())).thenThrow(new EnrichmentException("b"), new RuntimeException());
        service.executeReplay(3, "r", 1);
        service.executeReplay(4, "r", 1);
        verify(runs).markFailed(3, "b");
        verify(runs).markFailed(4, "Reprise interrompue");
    }

    @Test void lecture() {
        assertThat(service.recent()).isEmpty();
        assertThat(service.get(9)).isNull();
    }
}
