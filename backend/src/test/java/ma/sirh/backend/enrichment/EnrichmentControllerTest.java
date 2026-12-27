package ma.sirh.backend.enrichment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import java.security.Principal;
import java.util.List;
import org.junit.jupiter.api.Test;

class EnrichmentControllerTest {
    EnrichmentService service = mock(EnrichmentService.class);
    EnrichmentController controller = new EnrichmentController(service);
    EnrichmentRequest request = new EnrichmentRequest("java", "Maroc", null, 5);
    Principal principal = () -> "imane";

    @Test void start() {
        when(service.start(request, "imane")).thenReturn(1L);
        assertThat(controller.start(request, principal).getStatusCode().value()).isEqualTo(202);
        assertThat(controller.start(request, null).getStatusCode().value()).isEqualTo(202);
    }

    @Test void erreursStart() {
        when(service.start(any(), anyString())).thenThrow(new IllegalArgumentException("a"),
                new EnrichmentException("b"), new IllegalStateException("c"));
        for (int code : new int[] {400, 502, 429}) {
            assertThat(controller.start(request, null).getStatusCode().value()).isEqualTo(code);
        }
    }

    @Test void replayRun() {
        assertThat(controller.replayRun(1, principal).getStatusCode().value()).isEqualTo(202);
        when(service.replayRun(anyLong(), anyString())).thenThrow(
                new IllegalArgumentException("a"), new IllegalStateException("b"));
        assertThat(controller.replayRun(1, null).getStatusCode().value()).isEqualTo(400);
        assertThat(controller.replayRun(1, null).getStatusCode().value()).isEqualTo(429);
    }

    @Test void replayApify() {
        var body = new EnrichmentController.ReplayRequest("abc");
        assertThat(controller.replayApifyRun(body, principal).getStatusCode().value()).isEqualTo(202);
        assertThat(controller.replayApifyRun(null, null).getStatusCode().value()).isEqualTo(202);
        when(service.replayApifyRun(any(), anyString())).thenThrow(
                new IllegalArgumentException("a"), new IllegalStateException("b"));
        assertThat(controller.replayApifyRun(body, null).getStatusCode().value()).isEqualTo(400);
        assertThat(controller.replayApifyRun(body, null).getStatusCode().value()).isEqualTo(429);
    }

    @Test void lecture() {
        when(service.recent()).thenReturn(List.of());
        assertThat(controller.recent()).isEmpty();
        assertThat(controller.get(1).getStatusCode().value()).isEqualTo(404);
        when(service.get(2)).thenReturn(mock(EnrichmentRunResponse.class));
        assertThat(controller.get(2).getStatusCode().value()).isEqualTo(200);
    }
}
