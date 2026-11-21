package ma.sirh.backend.controller;

import ma.sirh.backend.dto.AiHealthResponse;
import ma.sirh.backend.service.AiHealthService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/ai")
public class AiHealthController {
    private final AiHealthService service;

    public AiHealthController(AiHealthService service) {
        this.service = service;
    }

    @GetMapping("/health")
    public ResponseEntity<AiHealthResponse> health() {
        AiHealthResponse result = service.check();
        return ResponseEntity.status("UP".equals(result.status()) ? HttpStatus.OK : HttpStatus.SERVICE_UNAVAILABLE)
                .body(result);
    }
}
