package ma.sirh.backend.health;

import org.springframework.stereotype.Service;

@Service
public class HealthService {
    public HealthResponse status() { return new HealthResponse("UP"); }
}
