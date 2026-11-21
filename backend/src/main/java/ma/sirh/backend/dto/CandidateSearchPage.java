package ma.sirh.backend.dto;

import java.util.List;

public record CandidateSearchPage(List<CandidateSearchResult> content, int page, int size, long totalElements, int totalPages) {}
