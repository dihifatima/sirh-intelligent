package ma.sirh.backend.dto;

import java.util.List;

public record CandidateSemanticSearchResult(Long id, String name, String city, double score,
        List<String> matchingSkills, List<String> explanations) {}
