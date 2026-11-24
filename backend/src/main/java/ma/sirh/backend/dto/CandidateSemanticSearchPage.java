package ma.sirh.backend.dto;

import java.util.List;

public record CandidateSemanticSearchPage(List<CandidateSemanticSearchResult> content, int page, int size,
        long totalElements, int totalPages) {}
