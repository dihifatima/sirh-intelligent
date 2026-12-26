package ma.sirh.backend.search;

import java.util.List;
import java.util.Map;
import ma.sirh.backend.search.v2.retrieval.HybridRetrievalRequest;
import ma.sirh.backend.search.v2.verification.VerificationV2Request;
import ma.sirh.backend.search.v2.verification.VerifiedSearchV2Coordinator;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/candidates")
public class SearchController {
    private final CandidateSearchService structuredSearch;
    private final VerifiedSearchV2Coordinator verifiedSearch;

    public SearchController(
            CandidateSearchService structuredSearch,
            VerifiedSearchV2Coordinator verifiedSearch) {
        this.structuredSearch = structuredSearch;
        this.verifiedSearch = verifiedSearch;
    }

    @PostMapping({"/search/v2", "/search/verified"})
    public ResponseEntity<?> searchV2(@RequestBody SearchV2Request request) {
        try {
            if (request == null || request.query() == null || request.query().isBlank()
                    || request.query().length() > 1500) {
                throw new IllegalArgumentException("Question requise (1 à 1500 caractères)");
            }
            HybridRetrievalRequest retrieval = request.retrievalRequest();
            VerificationV2Request verification = request.verificationRequest();
            List<SearchV2Request.ClarificationAnswer> clarifications = request.clarificationAnswers();
            boolean forceReady = Boolean.TRUE.equals(request.forceReady());
            return ResponseEntity.ok(
                    clarifications.isEmpty() && !forceReady
                            ? verifiedSearch.searchAndVerify(request.query().strip(), retrieval, verification)
                            : verifiedSearch.searchAndVerify(
                                    request.query().strip(), clarifications, forceReady, retrieval, verification));
        } catch (IllegalArgumentException exception) {
            return ResponseEntity.badRequest().body(Map.of("error", exception.getMessage()));
        } catch (SemanticSearchException exception) {
            return ResponseEntity.status(exception.status()).body(Map.of("error", exception.getMessage()));
        }
    }

    @PostMapping({"/match", "/search/semantic"})
    public ResponseEntity<?> deprecatedSearch() {
        return ResponseEntity.status(410).body(Map.of("error", "Utilisez /api/candidates/search/verified"));
    }

    @PostMapping("/search")
    public ResponseEntity<?> search(@RequestBody CandidateSearchRequest request) {
        try {
            return ResponseEntity.ok(structuredSearch.search(request));
        } catch (IllegalArgumentException exception) {
            return ResponseEntity.badRequest().body(Map.of("error", exception.getMessage()));
        }
    }
}
