package ma.sirh.backend.dto;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

class CandidateSearchResultTest {

    @Test
    void accessors_equalsHashCodeToString() {
        CandidateSearchResult r = new CandidateSearchResult(
                1L, "Salma El Amrani", "Marrakech", List.of("Java"), List.of("Maîtrise Java"));

        assertThat(r.id()).isEqualTo(1L);
        assertThat(r.name()).isEqualTo("Salma El Amrani");
        assertThat(r.city()).isEqualTo("Marrakech");
        assertThat(r.matchingSkills()).containsExactly("Java");
        assertThat(r.explanations()).containsExactly("Maîtrise Java");
        assertThat(r).isEqualTo(new CandidateSearchResult(
                        1L, "Salma El Amrani", "Marrakech", List.of("Java"), List.of("Maîtrise Java")))
                .hasSameHashCodeAs(new CandidateSearchResult(
                        1L, "Salma El Amrani", "Marrakech", List.of("Java"), List.of("Maîtrise Java")));
        assertThat(r.toString()).contains("Salma El Amrani");
    }
}