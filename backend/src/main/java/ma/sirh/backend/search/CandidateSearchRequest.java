package ma.sirh.backend.search;

import java.util.List;

public record CandidateSearchRequest(String query, List<String> requiredSkills, String city, Integer page, Integer size) {}
