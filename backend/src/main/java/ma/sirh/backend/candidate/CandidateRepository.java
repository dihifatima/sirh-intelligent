package ma.sirh.backend.candidate;

import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface CandidateRepository extends JpaRepository<Candidate, Long> {
    Optional<Candidate> findByJobId(UUID jobId);
    Optional<Candidate> findByPdfSha256(String pdfSha256);
    Optional<Candidate> findByProviderProfileId(String providerProfileId);
}
