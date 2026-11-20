package ma.sirh.backend.dto;

import java.util.List;

public record CandidateMatchRequest(String query, List<String> requiredSkills, List<String> preferredSkills,
        String preferredCity, Integer minExperienceMonths, Integer page, Integer size) {}
