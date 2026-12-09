package ma.sirh.backend.dto;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

class CandidateSearchRequestTest {

    @Test
    void accessors_equalsHashCodeToString() {
        CandidateSearchRequest r = new CandidateSearchRequest("dev", List.of("Java"), "Rabat", 0, 20);

        assertThat(r.query()).isEqualTo("dev");
        assertThat(r.requiredSkills()).containsExactly("Java");
        assertThat(r.city()).isEqualTo("Rabat");
        assertThat(r.page()).isZero();
        assertThat(r.size()).isEqualTo(20);
        assertThat(r).isEqualTo(new CandidateSearchRequest("dev", List.of("Java"), "Rabat", 0, 20))
                .hasSameHashCodeAs(new CandidateSearchRequest("dev", List.of("Java"), "Rabat", 0, 20));
        assertThat(r.toString()).contains("dev");
    }

    @Test
    void allowsNullValues() {
        CandidateSearchRequest r = new CandidateSearchRequest(null, null, null, null, null);

        assertThat(r.query()).isNull();
        assertThat(r.requiredSkills()).isNull();
        assertThat(r.city()).isNull();
        assertThat(r.page()).isNull();
        assertThat(r.size()).isNull();
    }
}