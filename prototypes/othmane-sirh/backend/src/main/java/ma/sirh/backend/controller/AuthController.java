package ma.sirh.backend.controller;

import java.util.Map;
import ma.sirh.backend.service.ConseillerAuthService;
import org.springframework.http.ResponseEntity;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import jakarta.servlet.http.HttpServletRequest;
import ma.sirh.backend.service.LoginRateLimiter;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/auth")
public class AuthController {
    private final ConseillerAuthService auth;
    private final LoginRateLimiter limiter;
    public AuthController(ConseillerAuthService auth, LoginRateLimiter limiter) { this.auth = auth; this.limiter = limiter; }
    public record LoginRequest(String username, String password) {}
    @PostMapping("/login")
    public ResponseEntity<?> login(@RequestBody LoginRequest request, HttpServletRequest servletRequest) {
        String peerIp = servletRequest.getRemoteAddr();
        String username = request == null ? null : request.username();
        String password = request == null ? null : request.password();
        long wait = limiter.retryAfter(peerIp, username);
        if (wait > 0) return limited(wait);
        String token = auth.login(username, password);
        if (token == null) {
            wait = limiter.recordFailure(peerIp, username);
            return wait > 0 ? limited(wait) : ResponseEntity.status(401).cacheControl(CacheControl.noStore()).body(Map.of("error", "Identifiants invalides"));
        }
        limiter.recordSuccess(username);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(Map.of("accessToken", token, "tokenType", "Bearer", "expiresIn", auth.expiration()));
    }
    private static ResponseEntity<?> limited(long seconds) {
        return ResponseEntity.status(429).header(HttpHeaders.RETRY_AFTER, Long.toString(seconds))
                .cacheControl(CacheControl.noStore()).body(Map.of("error", "Trop de tentatives. Réessayez plus tard."));
    }
}
