package ma.sirh.backend.entity;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class CandidateEventTest {

    @Test
    void fields_canBeAssigned() {
        Candidate c = new Candidate();
        CandidateEvent e = new CandidateEvent();

        e.id = 5L;
        e.candidate = c;
        e.type = CandidateEvent.Type.EXPERIENCE;
        e.title = "Développeur Java";
        e.organization = "Norsys";
        e.startDate = "2025-01";
        e.endDate = "2025-06";
        e.description = "Backend Spring Boot";
        e.evidence = "Stage chez Norsys";
        e.sourcePage = 1;
        e.sourceBlock = 3;

        assertThat(e.id).isEqualTo(5L);
        assertThat(e.candidate).isSameAs(c);
        assertThat(e.type).isEqualTo(CandidateEvent.Type.EXPERIENCE);
        assertThat(e.title).isEqualTo("Développeur Java");
        assertThat(e.organization).isEqualTo("Norsys");
        assertThat(e.startDate).isEqualTo("2025-01");
        assertThat(e.endDate).isEqualTo("2025-06");
        assertThat(e.description).isEqualTo("Backend Spring Boot");
        assertThat(e.evidence).isEqualTo("Stage chez Norsys");
        assertThat(e.sourcePage).isEqualTo(1);
        assertThat(e.sourceBlock).isEqualTo(3);
    }

    @Test
    void type_enumValues() {
        assertThat(CandidateEvent.Type.values()).containsExactly(
                CandidateEvent.Type.EDUCATION,
                CandidateEvent.Type.INTERNSHIP,
                CandidateEvent.Type.EXPERIENCE,
                CandidateEvent.Type.PROJECT,
                CandidateEvent.Type.CERTIFICATION);
        assertThat(CandidateEvent.Type.valueOf("PROJECT")).isEqualTo(CandidateEvent.Type.PROJECT);
    }
}