package ma.sirh.backend.dto;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class VerifiedSearchRequestTest {

    @Test
    void accessors_equalsHashCodeToString() {
        VerifiedSearchRequest r = new VerifiedSearchRequest("java", 1, 5);

        assertThat(r.query()).isEqualTo("java");
        assertThat(r.page()).isEqualTo(1);
        assertThat(r.size()).isEqualTo(5);
        assertThat(r).isEqualTo(new VerifiedSearchRequest("java", 1, 5))
                .hasSameHashCodeAs(new VerifiedSearchRequest("java", 1, 5))
                .isNotEqualTo(new VerifiedSearchRequest("spring", 1, 5));
        assertThat(r.toString()).contains("java");
    }
}