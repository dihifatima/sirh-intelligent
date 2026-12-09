package ma.sirh.backend.dto;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class CandidateSummaryTest {

    @Test
    void accessors_equalsHashCodeToString() {
        CandidateSummary s = new CandidateSummary(1L, "Salma El Amrani", "Marrakech", 3L);

        assertThat(s.id()).isEqualTo(1L);
        assertThat(s.name()).isEqualTo("Salma El Amrani");
        assertThat(s.city()).isEqualTo("Marrakech");
        assertThat(s.eventCount()).isEqualTo(3L);
        assertThat(s).isEqualTo(new CandidateSummary(1L, "Salma El Amrani", "Marrakech", 3L))
                .hasSameHashCodeAs(new CandidateSummary(1L, "Salma El Amrani", "Marrakech", 3L))
                .isNotEqualTo(new CandidateSummary(2L, "Salma El Amrani", "Marrakech", 3L));
        assertThat(s.toString()).contains("Salma El Amrani");
    }
}