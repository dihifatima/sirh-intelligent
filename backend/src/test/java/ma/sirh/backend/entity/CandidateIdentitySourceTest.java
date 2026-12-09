package ma.sirh.backend.entity;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class CandidateIdentitySourceTest {

    @Test
    void fields_canBeAssigned() {
        Candidate c = new Candidate();
        CandidateIdentitySource s = new CandidateIdentitySource();

        s.id = 2L;
        s.candidate = c;
        s.fieldName = CandidateIdentitySource.FieldName.EMAIL;
        s.evidence = "alice@test.ma";
        s.sourcePage = 1;
        s.sourceBlock = 0;

        assertThat(s.id).isEqualTo(2L);
        assertThat(s.candidate).isSameAs(c);
        assertThat(s.fieldName).isEqualTo(CandidateIdentitySource.FieldName.EMAIL);
        assertThat(s.evidence).isEqualTo("alice@test.ma");
        assertThat(s.sourcePage).isEqualTo(1);
        assertThat(s.sourceBlock).isZero();
    }

    @Test
    void fieldName_enumValues() {
        assertThat(CandidateIdentitySource.FieldName.values()).containsExactly(
                CandidateIdentitySource.FieldName.FULL_NAME,
                CandidateIdentitySource.FieldName.EMAIL,
                CandidateIdentitySource.FieldName.PHONE,
                CandidateIdentitySource.FieldName.CITY);
        assertThat(CandidateIdentitySource.FieldName.valueOf("CITY"))
                .isEqualTo(CandidateIdentitySource.FieldName.CITY);
    }
}