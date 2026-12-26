package ma.sirh.backend.repository;

import java.util.Optional;
import java.util.UUID;
import ma.sirh.backend.entity.Candidate;
import org.springframework.data.jpa.repository.JpaRepository;

public interface CandidateRepository extends JpaRepository<Candidate, Long> {
    Optional<Candidate> findByJobId(UUID jobId);
    Optional<Candidate> findByPdfSha256(String pdfSha256);
    Optional<Candidate> findByProviderProfileId(String providerProfileId);
}
