package ma.sirh.backend.dto;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class AiHealthResponseTest {

    @Test
    void accessors_equalsHashCodeToString() {
        AiHealthResponse r = new AiHealthResponse("UP", "ok");

        assertThat(r.status()).isEqualTo("UP");
        assertThat(r.detail()).isEqualTo("ok");
        assertThat(r).isEqualTo(new AiHealthResponse("UP", "ok"))
                .hasSameHashCodeAs(new AiHealthResponse("UP", "ok"))
                .isNotEqualTo(new AiHealthResponse("DOWN", "ok"));
        assertThat(r.toString()).contains("UP", "ok");
    }
}