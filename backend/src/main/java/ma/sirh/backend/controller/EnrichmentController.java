package ma.sirh.backend.controller;

import java.security.Principal;
import java.util.List;
import java.util.Map;
import ma.sirh.backend.config.EnrichmentException;
import ma.sirh.backend.dto.EnrichmentRequest;
import ma.sirh.backend.dto.EnrichmentRunResponse;
import ma.sirh.backend.service.EnrichmentService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Recruiter-initiated enrichment from a LinkedIn data provider. */
@RestController
@RequestMapping("/api/enrichment")
public class EnrichmentController {
    private final EnrichmentService service;

    public EnrichmentController(EnrichmentService service) {
        this.service = service;
    }

    @PostMapping("/runs")
    public ResponseEntity<?> start(@RequestBody EnrichmentRequest request, Principal principal) {
        try {
            long id = service.start(request, principal == null ? "conseiller" : principal.getName());
            return ResponseEntity.accepted().body(Map.of("runId", id));
        } catch (IllegalArgumentException invalid) {
            return ResponseEntity.badRequest().body(Map.of("error", invalid.getMessage()));
        } catch (EnrichmentException refused) {
            return ResponseEntity.status(HttpStatus.BAD_GATEWAY).body(Map.of("error", refused.getMessage()));
        } catch (IllegalStateException busy) {
            return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS).body(Map.of("error", busy.getMessage()));
        }
    }

    public record ReplayRequest(String apifyRunId) {}

    @PostMapping("/runs/{id}/replay")
    public ResponseEntity<?> replayRun(@PathVariable long id, Principal principal) {
        try {
            long replayId = service.replayRun(id, principal == null ? "conseiller" : principal.getName());
            return ResponseEntity.accepted().body(Map.of("runId", replayId));
        } catch (IllegalArgumentException invalid) {
            return ResponseEntity.badRequest().body(Map.of("error", invalid.getMessage()));
        } catch (IllegalStateException busy) {
            return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS).body(Map.of("error", busy.getMessage()));
        }
    }

    @PostMapping("/runs/replay")
    public ResponseEntity<?> replayApifyRun(@RequestBody ReplayRequest request, Principal principal) {
        try {
            String apifyRunId = request == null ? null : request.apifyRunId();
            long replayId = service.replayApifyRun(apifyRunId, principal == null ? "conseiller" : principal.getName());
            return ResponseEntity.accepted().body(Map.of("runId", replayId));
        } catch (IllegalArgumentException invalid) {
            return ResponseEntity.badRequest().body(Map.of("error", invalid.getMessage()));
        } catch (IllegalStateException busy) {
            return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS).body(Map.of("error", busy.getMessage()));
        }
    }

    @GetMapping("/runs")
    public List<EnrichmentRunResponse> recent() {
        return service.recent();
    }

    @GetMapping("/runs/{id}")
    public ResponseEntity<?> get(@PathVariable long id) {
        EnrichmentRunResponse run = service.get(id);
        return run == null ? ResponseEntity.notFound().build() : ResponseEntity.ok(run);
    }
}
