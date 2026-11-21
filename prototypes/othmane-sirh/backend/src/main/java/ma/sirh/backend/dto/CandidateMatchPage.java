package ma.sirh.backend.dto;

import java.util.List;

public record CandidateMatchPage(List<CandidateMatchResult> content, int page, int size,
        long totalElements, int totalPages) {}
