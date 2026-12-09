package ma.sirh.backend.dto;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class HealthResponseTest {

    @Test
    void accessors_equalsHashCodeToString() {
        HealthResponse r = new HealthResponse("UP");

        assertThat(r.status()).isEqualTo("UP");
        assertThat(r).isEqualTo(new HealthResponse("UP"))
                .hasSameHashCodeAs(new HealthResponse("UP"))
                .isNotEqualTo(new HealthResponse("DOWN"));
        assertThat(r.toString()).contains("UP");
    }
}