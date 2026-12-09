package ma.sirh.backend.entity;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class CandidateSkillTest {

    @Test
    void fields_canBeAssigned() {
        Candidate c = new Candidate();
        CandidateSkill s = new CandidateSkill();

        s.id = 3L;
        s.candidate = c;
        s.name = "Java";
        s.evidence = "Compétences : Java, Spring";
        s.sourcePage = 2;
        s.sourceBlock = 4;

        assertThat(s.id).isEqualTo(3L);
        assertThat(s.candidate).isSameAs(c);
        assertThat(s.name).isEqualTo("Java");
        assertThat(s.evidence).isEqualTo("Compétences : Java, Spring");
        assertThat(s.sourcePage).isEqualTo(2);
        assertThat(s.sourceBlock).isEqualTo(4);
    }
}