package ma.sirh.backend.health;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class HealthUnitTest {
    @Mock AiHealthService ai;

    @Test void backendIsUp() {
        assertEquals("UP", new HealthController(new HealthService()).health().status());
    }

    @Test void aiUpReturns200() {
        when(ai.check()).thenReturn(new AiHealthResponse("UP", "ok"));
        assertEquals(200, new AiHealthController(ai).health().getStatusCode().value());
    }

    @Test void aiDownReturns503() {
        when(ai.check()).thenReturn(new AiHealthResponse("DOWN", "ko"));
        assertEquals(503, new AiHealthController(ai).health().getStatusCode().value());
    }
}
