package ma.sirh.backend.dto;

import java.util.List;
import java.util.Map;

public record CandidateMatchResult(Long id, String name, String city, double score,
        Map<String, Double> subScores, Map<String, Double> appliedWeights,
        List<String> matchingSkills, List<String> missingPreferredSkills, int documentedExperienceMonths,
        List<String> explanations) {}
