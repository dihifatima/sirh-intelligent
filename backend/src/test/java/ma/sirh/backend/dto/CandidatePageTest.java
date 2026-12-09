package ma.sirh.backend.dto;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

class CandidatePageTest {

    @Test
    void accessors_equalsHashCodeToString() {
        CandidateSummary s = new CandidateSummary(1L, "Salma El Amrani", "Marrakech", 0L);
        CandidatePage p = new CandidatePage(List.of(s), 0, 20, 1L, 1);

        assertThat(p.content()).containsExactly(s);
        assertThat(p.page()).isZero();
        assertThat(p.size()).isEqualTo(20);
        assertThat(p.totalElements()).isEqualTo(1L);
        assertThat(p.totalPages()).isEqualTo(1);
        assertThat(p).isEqualTo(new CandidatePage(List.of(s), 0, 20, 1L, 1))
                .hasSameHashCodeAs(new CandidatePage(List.of(s), 0, 20, 1L, 1))
                .isNotEqualTo(new CandidatePage(List.of(), 0, 20, 0L, 0));
        assertThat(p.toString()).contains("20");
    }
}