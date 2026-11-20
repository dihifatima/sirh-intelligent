package ma.sirh.backend.controller;

import ma.sirh.backend.service.CandidateQueryService;
import ma.sirh.backend.service.CandidateSearchService;
import ma.sirh.backend.service.CandidateSemanticSearchService;
import ma.sirh.backend.service.CandidateMatchService;
import ma.sirh.backend.service.SemanticSearchException;
import ma.sirh.backend.dto.CandidateMatchRequest;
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
    private final CandidateSemanticSearchService semanticSearchService;
    private final CandidateMatchService matchService;
    public CandidateController(CandidateQueryService service, CandidateSearchService searchService,
            CandidateSemanticSearchService semanticSearchService, CandidateMatchService matchService) {
        this.service = service;
        this.searchService = searchService;
        this.semanticSearchService = semanticSearchService;
        this.matchService = matchService;
    }

    @PostMapping("/match")
    public ResponseEntity<?> match(@RequestBody CandidateMatchRequest request) {
        try { return ResponseEntity.ok(matchService.match(request)); }
        catch (IllegalArgumentException exception) {
            return ResponseEntity.badRequest().body(java.util.Map.of("error", exception.getMessage()));
        } catch (SemanticSearchException exception) {
            return ResponseEntity.status(exception.status()).body(java.util.Map.of("error", exception.getMessage()));
        }
    }

    @PostMapping("/search/semantic")
    public ResponseEntity<?> semanticSearch(@RequestBody CandidateSearchRequest request) {
        try { return ResponseEntity.ok(semanticSearchService.search(request)); }
        catch (IllegalArgumentException exception) {
            return ResponseEntity.badRequest().body(java.util.Map.of("error", exception.getMessage()));
        } catch (SemanticSearchException exception) {
            return ResponseEntity.status(exception.status()).body(java.util.Map.of("error", exception.getMessage()));
        }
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
