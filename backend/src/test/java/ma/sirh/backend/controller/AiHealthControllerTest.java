package ma.sirh.backend.controller;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;

import ma.sirh.backend.dto.AiHealthResponse;
import ma.sirh.backend.service.AiHealthService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.ResponseEntity;

class AiHealthControllerTest {

    private AiHealthService service;
    private AiHealthController controller;

    @BeforeEach
    void setUp() {
        service = mock(AiHealthService.class);
        controller = new AiHealthController(service);
    }

    @Test
    void healthReturns200WhenStatusIsUp() {
        AiHealthResponse result = mock(AiHealthResponse.class);
        doReturn("UP").when(result).status();
        doReturn(result).when(service).check();

        ResponseEntity<AiHealthResponse> response = controller.health();

        assertEquals(200, response.getStatusCode().value());
        assertSame(result, response.getBody());
    }

    @ParameterizedTest
    @ValueSource(strings = {"DOWN", "UNKNOWN", "up", ""})
    void healthReturns503WhenStatusIsNotUp(String status) {
        AiHealthResponse result = mock(AiHealthResponse.class);
        doReturn(status).when(result).status();
        doReturn(result).when(service).check();

        ResponseEntity<AiHealthResponse> response = controller.health();

        assertEquals(503, response.getStatusCode().value());
        assertSame(result, response.getBody());
    }

    @Test
    void healthReturns503WhenStatusIsNull() {
        AiHealthResponse result = mock(AiHealthResponse.class);
        doReturn(null).when(result).status();
        doReturn(result).when(service).check();

        ResponseEntity<AiHealthResponse> response = controller.health();

        assertEquals(503, response.getStatusCode().value());
    }
}