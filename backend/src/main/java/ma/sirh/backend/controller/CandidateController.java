package ma.sirh.backend.controller;

import java.time.LocalDate;
import ma.sirh.backend.dto.CandidateSearchRequest;
import ma.sirh.backend.dto.SearchV2Request;
import ma.sirh.backend.dto.VerifiedSearchRequest;
import ma.sirh.backend.searchv2.HybridRetrievalRequest;
import ma.sirh.backend.searchv2.VerificationV2Request;
import ma.sirh.backend.searchv2.VerifiedSearchV2Coordinator;
import ma.sirh.backend.service.CandidateQueryService;
import ma.sirh.backend.service.CandidateSearchService;
import ma.sirh.backend.service.SemanticSearchException;
import ma.sirh.backend.service.VerifiedSearchService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/candidates")
public class CandidateController {
    private final CandidateQueryService service;
    private final CandidateSearchService searchService;
    private final VerifiedSearchService verifiedSearchService;
    private final VerifiedSearchV2Coordinator verifiedSearchV2Coordinator;

    public CandidateController(
            CandidateQueryService service,
            CandidateSearchService searchService,
            VerifiedSearchService verifiedSearchService,
            VerifiedSearchV2Coordinator verifiedSearchV2Coordinator) {
        this.service = service;
        this.searchService = searchService;
        this.verifiedSearchService = verifiedSearchService;
        this.verifiedSearchV2Coordinator = verifiedSearchV2Coordinator;
    }

    @PostMapping("/search/v2")
    public ResponseEntity<?> searchV2(@RequestBody SearchV2Request request) {
        try {
            if (request == null || request.query() == null || request.query().isBlank()
                    || request.query().length() > 1500) {
                throw new IllegalArgumentException("Question requise (1 à 1500 caractères)");
            }
            LocalDate asOf = request.asOf() != null ? request.asOf() : LocalDate.now();
            int page = request.page() != null ? request.page() : 0;
            int size = request.size() != null ? request.size() : VerificationV2Request.DEFAULT_PAGE_SIZE;
            int sqlWindow = request.sqlWindow() != null ? request.sqlWindow() : HybridRetrievalRequest.DEFAULT_SOURCE_WINDOW;
            int semanticWindow = request.semanticWindow() != null ? request.semanticWindow() : HybridRetrievalRequest.DEFAULT_SOURCE_WINDOW;
            int rrfK = request.rrfK() != null ? request.rrfK() : HybridRetrievalRequest.DEFAULT_RRF_K;
            int maxCandidates = request.maxCandidatesToVerify() != null
                    ? request.maxCandidatesToVerify() : VerificationV2Request.DEFAULT_MAX_CANDIDATES;
            int maxPaidCalls = request.maxPaidModelCalls() != null
                    ? request.maxPaidModelCalls() : VerificationV2Request.DEFAULT_MAX_PAID_CALLS;
            int maxConcurrency = request.maxConcurrency() != null
                    ? request.maxConcurrency() : VerificationV2Request.DEFAULT_MAX_CONCURRENCY;
            boolean allowRetry = request.allowCorrectionRetry() != null ? request.allowCorrectionRetry() : true;
            int maxEvidenceChars = request.maxEvidenceChars() != null
                    ? request.maxEvidenceChars() : VerificationV2Request.DEFAULT_MAX_EVIDENCE_CHARS;

            HybridRetrievalRequest retrievalReq = new HybridRetrievalRequest(
                    asOf, rrfK, sqlWindow, semanticWindow,
                    0, HybridRetrievalRequest.DEFAULT_PAGE_SIZE,
                    0, HybridRetrievalRequest.DEFAULT_PAGE_SIZE,
                    null);
            VerificationV2Request verifyReq = new VerificationV2Request(
                    maxCandidates, maxPaidCalls, maxConcurrency, allowRetry,
                    maxEvidenceChars, VerificationV2Request.DEFAULT_DEADLINE_MS,
                    page, size, null, java.util.Map.of());

            var clarifications = request.clarifications() != null
                    ? request.clarifications() : java.util.List.<SearchV2Request.ClarificationAnswer>of();
            boolean forceReady = Boolean.TRUE.equals(request.forceReady());

            return ResponseEntity.ok(
                    clarifications.isEmpty() && !forceReady
                            ? verifiedSearchV2Coordinator.searchAndVerify(request.query().strip(), retrievalReq, verifyReq)
                            : verifiedSearchV2Coordinator.searchAndVerify(
                                    request.query().strip(), clarifications, forceReady, retrievalReq, verifyReq));
        } catch (IllegalArgumentException exception) {
            return ResponseEntity.badRequest().body(java.util.Map.of("error", exception.getMessage()));
        } catch (SemanticSearchException exception) {
            return ResponseEntity.status(exception.status()).body(java.util.Map.of("error", exception.getMessage()));
        }
    }

    @PostMapping("/search/verified")
    public ResponseEntity<?> verifiedSearch(@RequestBody SearchV2Request request) {
        return searchV2(request);
    }

    @PostMapping("/match")
    public ResponseEntity<?> oldMatch() {
        return ResponseEntity.status(410).body(java.util.Map.of("error", "Utilisez /api/candidates/search/verified"));
    }

    @PostMapping("/search/semantic")
    public ResponseEntity<?> oldSemanticSearch() {
        return ResponseEntity.status(410).body(java.util.Map.of("error", "Utilisez /api/candidates/search/verified"));
    }

    @PostMapping("/search")
    public ResponseEntity<?> search(@RequestBody CandidateSearchRequest request) {
        try { return ResponseEntity.ok(searchService.search(request)); }
        catch (IllegalArgumentException exception) {
            return ResponseEntity.badRequest().body(java.util.Map.of("error", exception.getMessage()));
        }
    }

    @GetMapping
    public ResponseEntity<?> list(@RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size) {
        if (page < 0 || size < 1 || size > 100) return ResponseEntity.badRequest().body(java.util.Map.of("error", "Pagination invalide"));
        return ResponseEntity.ok(service.list(page, size));
    }

    @GetMapping("/{id}")
    public ResponseEntity<?> get(@PathVariable long id) {
        var profile = service.get(id);
        return profile == null ? ResponseEntity.notFound().build() : ResponseEntity.ok(profile);
    }
}
