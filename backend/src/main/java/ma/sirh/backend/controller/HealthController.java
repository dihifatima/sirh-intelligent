package ma.sirh.backend.controller;

import ma.sirh.backend.dto.HealthResponse;
import ma.sirh.backend.service.HealthService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api")
public class HealthController {
    private final HealthService service;
    public HealthController(HealthService service) { this.service = service; }
    @GetMapping("/health")
    public HealthResponse health() { return service.status(); }
}
