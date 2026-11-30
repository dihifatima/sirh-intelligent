package ma.sirh.backend.repository;

import java.util.Optional;
import java.util.UUID;
import ma.sirh.backend.entity.Candidate;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import ma.sirh.backend.dto.CandidateSummary;

public interface CandidateRepository extends JpaRepository<Candidate, Long> {
    Optional<Candidate> findByJobId(UUID jobId);
    Optional<Candidate> findByPdfSha256(String pdfSha256);
    @Query(value = "select new ma.sirh.backend.dto.CandidateSummary(c.id, c.fullName, c.city, count(e.id)) from Candidate c left join c.events e group by c.id, c.fullName, c.city",
           countQuery = "select count(c) from Candidate c")
    Page<CandidateSummary> findSummaries(Pageable pageable);
}
