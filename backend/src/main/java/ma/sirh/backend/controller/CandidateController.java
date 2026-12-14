package ma.sirh.backend.controller;

import java.util.UUID;

import ma.sirh.backend.service.CandidateQueryService;
import ma.sirh.backend.service.CandidateSearchService;
import ma.sirh.backend.service.VerifiedSearchService;
import ma.sirh.backend.service.SemanticSearchException;
import ma.sirh.backend.dto.VerifiedSearchRequest;
import ma.sirh.backend.dto.CandidateSearchRequest;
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
    public CandidateController(CandidateQueryService service, CandidateSearchService searchService,
            VerifiedSearchService verifiedSearchService) {
        this.service = service;
        this.searchService = searchService;
        this.verifiedSearchService = verifiedSearchService;
    }

    @PostMapping("/search/verified")
    public ResponseEntity<?> verifiedSearch(@RequestBody VerifiedSearchRequest request) {
        try { return ResponseEntity.ok(verifiedSearchService.search(request)); }
        catch (IllegalArgumentException exception) {
            return ResponseEntity.badRequest().body(java.util.Map.of("error", exception.getMessage()));
        } catch (SemanticSearchException exception) {
            return ResponseEntity.status(exception.status()).body(java.util.Map.of("error", exception.getMessage()));
        }
    }

    @PostMapping("/search/verified/legacy")
    public ResponseEntity<?> legacyVerifiedSearch(@RequestBody VerifiedSearchRequest request) {
        try { return ResponseEntity.ok(verifiedSearchService.searchLegacy(request)); }
        catch (IllegalArgumentException exception) {
            return ResponseEntity.badRequest().body(java.util.Map.of("error", exception.getMessage()));
        } catch (SemanticSearchException exception) {
            return ResponseEntity.status(exception.status()).body(java.util.Map.of("error", exception.getMessage()));
        }
    }

    public record RecruiterAction(long candidateId, String action, String reasonCode) {}

    @PostMapping("/search/verified/{searchId}/actions")
    public ResponseEntity<?> recruiterAction(@PathVariable UUID searchId, @RequestBody RecruiterAction action) {
        try {
            return verifiedSearchService.recordAction(searchId, action.candidateId(), action.action(), action.reasonCode())
                    ? ResponseEntity.noContent().build() : ResponseEntity.notFound().build();
        } catch (IllegalArgumentException exception) {
            return ResponseEntity.badRequest().body(java.util.Map.of("error", exception.getMessage()));
        }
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
