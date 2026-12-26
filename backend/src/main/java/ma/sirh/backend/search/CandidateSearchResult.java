package ma.sirh.backend.search;

import java.util.List;

public record CandidateSearchResult(Long id, String name, String city, List<String> matchingSkills, List<String> explanations) {}
