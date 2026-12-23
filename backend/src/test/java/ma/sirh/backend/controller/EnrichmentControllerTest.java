package ma.sirh.backend.controller;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.List;
import ma.sirh.backend.config.EnrichmentException;
import ma.sirh.backend.dto.EnrichmentRequest;
import ma.sirh.backend.dto.EnrichmentRunResponse;
import ma.sirh.backend.service.EnrichmentService;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

class EnrichmentControllerTest {

    @Test
    void startsAndReplaysRunsAndMapsErrors() {
        EnrichmentService service = mock(EnrichmentService.class);
        EnrichmentController controller = new EnrichmentController(service);
        var req = new EnrichmentRequest("Java", "Morocco", "Java Dev", 50);

        when(service.start(req, "conseiller"))
                .thenReturn(10L)
                .thenThrow(new IllegalArgumentException("bad"))
                .thenThrow(new EnrichmentException("apify down"))
                .thenThrow(new IllegalStateException("quota"));
        assertEquals(HttpStatus.ACCEPTED, controller.start(req, null).getStatusCode());
        assertEquals(HttpStatus.BAD_REQUEST, controller.start(req, null).getStatusCode());
        assertEquals(HttpStatus.BAD_GATEWAY, controller.start(req, null).getStatusCode());
        assertEquals(HttpStatus.TOO_MANY_REQUESTS, controller.start(req, null).getStatusCode());

        when(service.replayRun(10L, "conseiller")).thenReturn(11L);
        assertEquals(HttpStatus.ACCEPTED, controller.replayRun(10L, null).getStatusCode());

        when(service.replayRun(99L, "conseiller")).thenThrow(new IllegalArgumentException("not found"));
        assertEquals(HttpStatus.BAD_REQUEST, controller.replayRun(99L, null).getStatusCode());

        when(service.replayRun(98L, "conseiller")).thenThrow(new IllegalStateException("busy"));
        assertEquals(HttpStatus.TOO_MANY_REQUESTS, controller.replayRun(98L, null).getStatusCode());

        when(service.replayApifyRun("run_abc1", "conseiller")).thenReturn(12L);
        assertEquals(HttpStatus.ACCEPTED,
                controller.replayApifyRun(new EnrichmentController.ReplayRequest("run_abc1"), null).getStatusCode());

        when(service.replayApifyRun(null, "conseiller")).thenThrow(new IllegalArgumentException("invalid"));
        assertEquals(HttpStatus.BAD_REQUEST, controller.replayApifyRun(null, null).getStatusCode());

        when(service.replayApifyRun("run_busy", "conseiller")).thenThrow(new IllegalStateException("busy"));
        assertEquals(HttpStatus.TOO_MANY_REQUESTS,
                controller.replayApifyRun(new EnrichmentController.ReplayRequest("run_busy"), null).getStatusCode());

        var sample = new EnrichmentRunResponse(10L, "SUCCEEDED", "APIFY", "Java", "Morocco", 50,
                50, 40, 5, 5, BigDecimal.valueOf(0.7), "run_abc1", null, OffsetDateTime.now(), OffsetDateTime.now());
        when(service.recent()).thenReturn(List.of(sample));
        when(service.get(10L)).thenReturn(sample);
        when(service.get(404L)).thenReturn(null);

        assertEquals(1, controller.recent().size());
        assertEquals(HttpStatus.OK, controller.get(10L).getStatusCode());
        assertEquals(HttpStatus.NOT_FOUND, controller.get(404L).getStatusCode());
    }
}
