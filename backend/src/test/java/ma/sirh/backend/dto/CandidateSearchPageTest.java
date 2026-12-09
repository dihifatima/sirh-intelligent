package ma.sirh.backend.dto;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

class CandidateSearchPageTest {

    @Test
    void accessors_equalsHashCodeToString() {
        CandidateSearchResult r = new CandidateSearchResult(
                1L, "Salma El Amrani", "Rabat", List.of(), List.of());
        CandidateSearchPage p = new CandidateSearchPage(List.of(r), 1, 10, 11L, 2);

        assertThat(p.content()).containsExactly(r);
        assertThat(p.page()).isEqualTo(1);
        assertThat(p.size()).isEqualTo(10);
        assertThat(p.totalElements()).isEqualTo(11L);
        assertThat(p.totalPages()).isEqualTo(2);
        assertThat(p).isEqualTo(new CandidateSearchPage(List.of(r), 1, 10, 11L, 2))
                .hasSameHashCodeAs(new CandidateSearchPage(List.of(r), 1, 10, 11L, 2))
                .isNotEqualTo(new CandidateSearchPage(List.of(), 0, 10, 0L, 0));
        assertThat(p.toString()).contains("11");
    }
}