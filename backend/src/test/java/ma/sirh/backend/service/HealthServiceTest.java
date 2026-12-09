package ma.sirh.backend.service;

import static org.assertj.core.api.Assertions.assertThat;

import ma.sirh.backend.dto.HealthResponse;
import org.junit.jupiter.api.Test;

class HealthServiceTest {

    @Test
    void status_returnsUp() {
        assertThat(new HealthService().status()).isEqualTo(new HealthResponse("UP"));
    }
}