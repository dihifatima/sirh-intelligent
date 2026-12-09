package ma.sirh.backend.dto;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import ma.sirh.backend.entity.CandidateEvent;
import ma.sirh.backend.entity.CandidateIdentitySource;
import org.junit.jupiter.api.Test;

class CandidateProfileTest {

    private final JsonNode json = new ObjectMapper().createObjectNode().put("score", 90);

    @Test
    void profile_accessors_equalsHashCodeToString() {
        var proof = new CandidateProfile.IdentityProof(
                CandidateIdentitySource.FieldName.EMAIL, "salma@test.ma", 1, 2);
        var skill = new CandidateProfile.Skill("Java", "Compétences", 2, 3);
        var event = new CandidateProfile.Event(CandidateEvent.Type.PROJECT, "SIRH", "EMSI",
                "2025-01", "2025-06", "Backend", "preuve", 3, 4);

        CandidateProfile p = new CandidateProfile(1L, "Salma El Amrani", "salma@test.ma",
                "0600000000", "Marrakech", List.of(proof), List.of(skill), List.of(event), json);

        assertThat(p.id()).isEqualTo(1L);
        assertThat(p.name()).isEqualTo("Salma El Amrani");
        assertThat(p.email()).isEqualTo("salma@test.ma");
        assertThat(p.phone()).isEqualTo("0600000000");
        assertThat(p.city()).isEqualTo("Marrakech");
        assertThat(p.identitySources()).containsExactly(proof);
        assertThat(p.skills()).containsExactly(skill);
        assertThat(p.events()).containsExactly(event);
        assertThat(p.analysis()).isSameAs(json);

        CandidateProfile same = new CandidateProfile(1L, "Salma El Amrani", "salma@test.ma",
                "0600000000", "Marrakech", List.of(proof), List.of(skill), List.of(event), json);
        assertThat(p).isEqualTo(same).hasSameHashCodeAs(same);
        assertThat(p.toString()).contains("Salma El Amrani");
    }

    @Test
    void identityProof() {
        var proof = new CandidateProfile.IdentityProof(
                CandidateIdentitySource.FieldName.EMAIL, "salma@test.ma", 1, 2);

        assertThat(proof.fieldName()).isEqualTo(CandidateIdentitySource.FieldName.EMAIL);
        assertThat(proof.evidence()).isEqualTo("salma@test.ma");
        assertThat(proof.sourcePage()).isEqualTo(1);
        assertThat(proof.sourceBlock()).isEqualTo(2);
        assertThat(proof).isEqualTo(new CandidateProfile.IdentityProof(
                        CandidateIdentitySource.FieldName.EMAIL, "salma@test.ma", 1, 2))
                .hasSameHashCodeAs(new CandidateProfile.IdentityProof(
                        CandidateIdentitySource.FieldName.EMAIL, "salma@test.ma", 1, 2));
        assertThat(proof.toString()).contains("EMAIL");
    }

    @Test
    void skill() {
        var skill = new CandidateProfile.Skill("Java", "Compétences", 2, 3);

        assertThat(skill.name()).isEqualTo("Java");
        assertThat(skill.evidence()).isEqualTo("Compétences");
        assertThat(skill.sourcePage()).isEqualTo(2);
        assertThat(skill.sourceBlock()).isEqualTo(3);
        assertThat(skill).isEqualTo(new CandidateProfile.Skill("Java", "Compétences", 2, 3))
                .hasSameHashCodeAs(new CandidateProfile.Skill("Java", "Compétences", 2, 3));
        assertThat(skill.toString()).contains("Java");
    }

    @Test
    void event() {
        var event = new CandidateProfile.Event(CandidateEvent.Type.PROJECT, "SIRH", "EMSI",
                "2025-01", "2025-06", "Backend", "preuve", 3, 4);

        assertThat(event.type()).isEqualTo(CandidateEvent.Type.PROJECT);
        assertThat(event.title()).isEqualTo("SIRH");
        assertThat(event.organization()).isEqualTo("EMSI");
        assertThat(event.startDate()).isEqualTo("2025-01");
        assertThat(event.endDate()).isEqualTo("2025-06");
        assertThat(event.description()).isEqualTo("Backend");
        assertThat(event.evidence()).isEqualTo("preuve");
        assertThat(event.sourcePage()).isEqualTo(3);
        assertThat(event.sourceBlock()).isEqualTo(4);
        assertThat(event).isEqualTo(new CandidateProfile.Event(CandidateEvent.Type.PROJECT, "SIRH", "EMSI",
                        "2025-01", "2025-06", "Backend", "preuve", 3, 4))
                .hasSameHashCodeAs(new CandidateProfile.Event(CandidateEvent.Type.PROJECT, "SIRH", "EMSI",
                        "2025-01", "2025-06", "Backend", "preuve", 3, 4));
        assertThat(event.toString()).contains("EMSI");
    }
}