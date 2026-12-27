package ma.sirh.backend.auth;

import static org.assertj.core.api.Assertions.*;
import org.junit.jupiter.api.Test;

class SecurityConfigTest {
    SecurityConfig config = new SecurityConfig();

    @Test void clesJwt() {
        assertThat(config.jwtKey("", "")).hasSize(32);
        assertThat(config.jwtKey("a".repeat(32), "admin")).hasSize(32);
        assertThatIllegalArgumentException().isThrownBy(() -> config.jwtKey("", "admin"));
        assertThatIllegalArgumentException().isThrownBy(() -> config.jwtKey("court", ""));
    }

    @Test void beans() {
        byte[] key = config.jwtKey("", "");
        assertThat(config.passwordEncoder()).isNotNull();
        assertThat(config.loginRateLimiter(5, 300, 100)).isNotNull();
        assertThat(config.jwtEncoder(key)).isNotNull();
        assertThat(config.jwtDecoder(key)).isNotNull();
    }
}
