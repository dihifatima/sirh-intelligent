package ma.sirh.backend.entity;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.OffsetDateTime;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class CandidateTest {

    @Test
    void newCandidate_hasEmptyCollectionsAndNullFields() {
        Candidate c = new Candidate();

        assertThat(c.id).isNull();
        assertThat(c.fullName).isNull();
        assertThat(c.events).isNotNull().isEmpty();
        assertThat(c.skills).isNotNull().isEmpty();
        assertThat(c.identitySources).isNotNull().isEmpty();
    }

    @Test
    void collections_areNotSharedBetweenInstances() {
        Candidate a = new Candidate();
        Candidate b = new Candidate();

        a.events.add(new CandidateEvent());

        assertThat(a.events).hasSize(1);
        assertThat(b.events).isEmpty();
        assertThat(a.skills).isNotSameAs(b.skills);
        assertThat(a.identitySources).isNotSameAs(b.identitySources);
    }

    @Test
    void fields_canBeAssigned() {
        UUID jobId = UUID.randomUUID();
        OffsetDateTime now = OffsetDateTime.now();
        Candidate c = new Candidate();

        c.id = 1L;
        c.jobId = jobId;
        c.pdfSha256 = "abc";
        c.fullName = "Alice Benani";
        c.email = "alice@test.ma";
        c.phone = "0600000000";
        c.city = "Marrakech";
        c.createdAt = now;

        assertThat(c.id).isEqualTo(1L);
        assertThat(c.jobId).isEqualTo(jobId);
        assertThat(c.pdfSha256).isEqualTo("abc");
        assertThat(c.fullName).isEqualTo("Alice Benani");
        assertThat(c.email).isEqualTo("alice@test.ma");
        assertThat(c.phone).isEqualTo("0600000000");
        assertThat(c.city).isEqualTo("Marrakech");
        assertThat(c.createdAt).isEqualTo(now);
    }

    @Test
    void relations_canBeLinked() {
        Candidate c = new Candidate();
        CandidateEvent e = new CandidateEvent();
        CandidateSkill s = new CandidateSkill();
        CandidateIdentitySource i = new CandidateIdentitySource();

        e.candidate = c;
        s.candidate = c;
        i.candidate = c;
        c.events.add(e);
        c.skills.add(s);
        c.identitySources.add(i);

        assertThat(c.events).containsExactly(e);
        assertThat(c.skills).containsExactly(s);
        assertThat(c.identitySources).containsExactly(i);
        assertThat(e.candidate).isSameAs(c);
    }
}