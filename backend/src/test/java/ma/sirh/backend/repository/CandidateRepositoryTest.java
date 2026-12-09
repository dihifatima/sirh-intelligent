package ma.sirh.backend.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import java.util.Optional;
import java.util.UUID;
import ma.sirh.backend.dto.CandidateSummary;
import ma.sirh.backend.entity.Candidate;
import ma.sirh.backend.entity.CandidateEvent;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.autoconfigure.flyway.FlywayAutoConfiguration;
import org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration;
import org.springframework.boot.autoconfigure.orm.jpa.HibernateJpaAutoConfiguration;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.autoconfigure.orm.jpa.TestEntityManager;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.test.context.TestPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Testcontainers
// Le projet exclut DataSource/Hibernate/Flyway : on les réactive pour ce test uniquement.
@TestPropertySource(properties = "spring.autoconfigure.exclude=")
@ImportAutoConfiguration({
        DataSourceAutoConfiguration.class,
        HibernateJpaAutoConfiguration.class,
        FlywayAutoConfiguration.class
})
class CandidateRepositoryTest {

    // SHA-256 valides : 64 caractères hexadécimaux en minuscules (contrainte CHECK en base)
    private static final String SHA_SALMA = "a".repeat(64);
    private static final String SHA_BOB = "b".repeat(64);
    private static final String SHA_UNKNOWN = "c".repeat(64);

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>(
            DockerImageName.parse("pgvector/pgvector:pg16").asCompatibleSubstituteFor("postgres"));

    @Autowired
    private CandidateRepository repository;

    @Autowired
    private TestEntityManager em;

    private UUID salmaJobId;

    private Candidate persist(String fullName, String city, UUID jobId, String sha) {
        Candidate c = new Candidate();
        c.fullName = fullName;
        c.city = city;
        c.jobId = jobId;
        c.pdfSha256 = sha;
        c.email = fullName.split(" ")[0].toLowerCase() + "@test.ma";
        return em.persistAndFlush(c);
    }

    private void persistEvent(Candidate candidate, String title) {
        CandidateEvent e = new CandidateEvent();
        e.candidate = candidate;
        e.type = CandidateEvent.Type.EXPERIENCE;
        e.title = title;
        e.evidence = "preuve";
        e.sourcePage = 1;
        e.sourceBlock = 1;
        em.persist(e);
    }

    @BeforeEach
    void setUp() {
        salmaJobId = UUID.randomUUID();
        Candidate salma = persist("Salma El Amrani", "Marrakech", salmaJobId, SHA_SALMA);
        persist("Bob Alaoui", "Casablanca", UUID.randomUUID(), SHA_BOB);
        persistEvent(salma, "Stage EMSI");
        persistEvent(salma, "Projet SIRH");
        em.flush();
        em.clear();
    }

    @Test
    void findByJobId_found() {
        Optional<Candidate> result = repository.findByJobId(salmaJobId);

        assertThat(result).isPresent();
        assertThat(result.get().fullName).isEqualTo("Salma El Amrani");
    }

    @Test
    void findByJobId_notFound() {
        assertThat(repository.findByJobId(UUID.randomUUID())).isEmpty();
    }

    @Test
    void findByPdfSha256_found() {
        Optional<Candidate> result = repository.findByPdfSha256(SHA_BOB);

        assertThat(result).isPresent();
        assertThat(result.get().city).isEqualTo("Casablanca");
    }

    @Test
    void findByPdfSha256_notFound() {
        assertThat(repository.findByPdfSha256(SHA_UNKNOWN)).isEmpty();
    }

    @Test
    void findSummaries_returnsAllCandidates_withEventCount() {
        Page<CandidateSummary> page = repository.findSummaries(PageRequest.of(0, 10));

        assertThat(page.getTotalElements()).isEqualTo(2);
        assertThat(page.getContent())
                .extracting(CandidateSummary::name, CandidateSummary::city, CandidateSummary::eventCount)
                .containsExactlyInAnyOrder(
                        tuple("Salma El Amrani", "Marrakech", 2L),
                        tuple("Bob Alaoui", "Casablanca", 0L));
    }

    @Test
    void findSummaries_pagination() {
        Page<CandidateSummary> page = repository.findSummaries(PageRequest.of(0, 1));

        assertThat(page.getContent()).hasSize(1);
        assertThat(page.getTotalElements()).isEqualTo(2);
        assertThat(page.getTotalPages()).isEqualTo(2);
    }

    @Test
    void findSummaries_emptyPage() {
        Page<CandidateSummary> page = repository.findSummaries(PageRequest.of(5, 10));

        assertThat(page.getContent()).isEmpty();
        assertThat(page.getTotalElements()).isEqualTo(2);
    }
}