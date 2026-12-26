package ma.sirh.backend.candidate;

import java.util.List;

public record CandidatePage(List<CandidateSummary> content, int page, int size, long totalElements, int totalPages) {}
