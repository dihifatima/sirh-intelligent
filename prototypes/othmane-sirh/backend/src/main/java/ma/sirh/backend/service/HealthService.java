package ma.sirh.backend.service;

import ma.sirh.backend.dto.HealthResponse;
import org.springframework.stereotype.Service;

@Service
public class HealthService {
    public HealthResponse status() { return new HealthResponse("UP"); }
}
