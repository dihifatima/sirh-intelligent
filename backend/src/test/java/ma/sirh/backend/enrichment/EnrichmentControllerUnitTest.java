package ma.sirh.backend.enrichment;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import java.security.Principal;
import java.util.List;
import java.util.Map;
import org.mockito.InjectMocks;

@ExtendWith(MockitoExtension.class)
class EnrichmentControllerUnitTest {
    @Mock EnrichmentService service;
    @Mock Principal principal;
    @InjectMocks EnrichmentController controller;

    private final EnrichmentRequest request = new EnrichmentRequest("java", null, null, 5);

    @Test void startUsesPrincipalName() {
        when(principal.getName()).thenReturn("alice");
        when(service.start(request, "alice")).thenReturn(7L);
        var response = controller.start(request, principal);
        assertEquals(202, response.getStatusCode().value());
        assertEquals(Map.of("runId", 7L), response.getBody());
    }

    @Test void startMapsErrorsToStatusCodes() {
        when(service.start(request, "conseiller"))
                .thenThrow(new IllegalArgumentException("bad"))
                .thenThrow(new EnrichmentException("provider"))
                .thenThrow(new IllegalStateException("busy"));
        assertEquals(400, controller.start(request, null).getStatusCode().value());
        assertEquals(502, controller.start(request, null).getStatusCode().value());
        assertEquals(429, controller.start(request, null).getStatusCode().value());
    }

    @Test void replaysByRunId() {
        when(service.replayRun(3L, "conseiller")).thenReturn(4L)
                .thenThrow(new IllegalArgumentException("bad"))
                .thenThrow(new IllegalStateException("busy"));
        assertEquals(202, controller.replayRun(3L, null).getStatusCode().value());
        assertEquals(400, controller.replayRun(3L, null).getStatusCode().value());
        assertEquals(429, controller.replayRun(3L, null).getStatusCode().value());
    }

    @Test void replaysByApifyRunId() {
        when(service.replayApifyRun("abc", "conseiller")).thenReturn(9L)
                .thenThrow(new IllegalStateException("busy"));
        var body = new EnrichmentController.ReplayRequest("abc");
        assertEquals(202, controller.replayApifyRun(body, null).getStatusCode().value());
        assertEquals(429, controller.replayApifyRun(body, null).getStatusCode().value());
    }

    @Test void listsAndGetsRuns() {
        when(service.recent()).thenReturn(List.of());
        when(service.get(1L)).thenReturn(null);
        assertTrue(controller.recent().isEmpty());
        assertEquals(404, controller.get(1L).getStatusCode().value());
    }
}
