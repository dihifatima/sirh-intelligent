package ma.sirh.backend.service;

import java.util.Comparator;
import ma.sirh.backend.dto.CandidateProfile;
import ma.sirh.backend.dto.CandidateSummary;
import ma.sirh.backend.dto.CandidatePage;
import ma.sirh.backend.entity.CandidateEvent;
import ma.sirh.backend.repository.CandidateRepository;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class CandidateQueryService {
    private final CandidateRepository repository;
    public CandidateQueryService(CandidateRepository repository) { this.repository = repository; }

    @Transactional(readOnly = true)
    public CandidatePage list(int page, int size) {
        Page<CandidateSummary> result = repository.findSummaries(PageRequest.of(page, size, org.springframework.data.domain.Sort.by("id").ascending()));
        return new CandidatePage(result.getContent(), page, size, result.getTotalElements(), result.getTotalPages());
    }

    @Transactional(readOnly = true)
    public CandidateProfile get(long id) {
        var candidate = repository.findById(id).orElse(null);
        if (candidate == null) return null;
        var proofs = candidate.identitySources.stream()
                .map(source -> new CandidateProfile.IdentityProof(source.fieldName, source.evidence, source.sourcePage, source.sourceBlock)).toList();
        var skills = candidate.skills.stream()
                .map(skill -> new CandidateProfile.Skill(skill.name, skill.evidence, skill.sourcePage, skill.sourceBlock)).toList();
        var events = candidate.events.stream()
                .sorted(Comparator.comparing((CandidateEvent event) -> event.startDate,
                        Comparator.nullsLast(Comparator.naturalOrder())).thenComparing(event -> event.id))
                .map(event -> new CandidateProfile.Event(event.type, event.title, event.organization, event.startDate,
                        event.endDate, event.description, event.evidence, event.sourcePage, event.sourceBlock)).toList();
        return new CandidateProfile(candidate.id, candidate.fullName, candidate.email, candidate.phone, candidate.city,
                proofs, skills, events);
    }
}
