package ma.sirh.backend.controller;

import static org.junit.jupiter.api.Assertions.assertSame;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import ma.sirh.backend.dto.HealthResponse;
import ma.sirh.backend.service.HealthService;
import org.junit.jupiter.api.Test;

class HealthControllerTest {

    @Test
    void healthDelegatesToService() {
        HealthService service = mock(HealthService.class);
        HealthResponse expected = mock(HealthResponse.class);
        doReturn(expected).when(service).status();

        HealthController controller = new HealthController(service);

        assertSame(expected, controller.health());
        verify(service).status();
    }
}