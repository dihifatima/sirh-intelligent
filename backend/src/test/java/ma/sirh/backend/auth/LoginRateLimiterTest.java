package ma.sirh.backend.auth;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import java.time.Clock;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class LoginRateLimiterTest {
    Clock clock = mock(Clock.class);
    LoginRateLimiter limiter;

    @BeforeEach void setUp() {
        when(clock.millis()).thenReturn(0L);
        limiter = new LoginRateLimiter(3, 60, 10, clock);
    }

    @ParameterizedTest
    @CsvSource({"0,60,10", "101,60,10", "3,0,10", "3,86401,10", "3,60,1"})
    void configurationInvalide(int attempts, long window, int entries) {
        assertThatIllegalArgumentException().isThrownBy(() -> new LoginRateLimiter(attempts, window, entries, clock));
    }

    @Test void bloqueApresLeMaximum() {
        assertThat(limiter.recordFailure("ip", "bob")).isZero();
        assertThat(limiter.recordFailure("ip", "bob")).isZero();
        assertThat(limiter.recordFailure("ip", "bob")).isEqualTo(60);
        assertThat(limiter.retryAfter("ip", "bob")).isEqualTo(60);
    }

    @Test void expirationDeLaFenetre() {
        for (int i = 0; i < 3; i++) limiter.recordFailure("ip", "bob");
        when(clock.millis()).thenReturn(60_000L);
        assertThat(limiter.retryAfter("ip", "bob")).isZero();
    }

    @Test void utilisateurNormaliseEtSuccesNeLiberePasLIp() {
        for (int i = 0; i < 3; i++) limiter.recordFailure("ip", " Bob ");
        assertThat(limiter.retryAfter("autre", "bob")).isEqualTo(60);
        limiter.recordSuccess("BOB");
        assertThat(limiter.retryAfter("autre", "bob")).isZero();
        assertThat(limiter.retryAfter("ip", "bob")).isEqualTo(60);
    }

    @Test void capaciteMaximale() {
        var petit = new LoginRateLimiter(3, 60, 2, clock);
        petit.recordFailure("a", "u1");
        assertThat(petit.recordFailure("b", "u2")).isEqualTo(60);
        assertThat(petit.retryAfter("b", "u2")).isEqualTo(60);
    }

    @Test void valeursNulles() {
        assertThat(limiter.recordFailure(null, null)).isZero();
        assertThat(limiter.retryAfter(null, null)).isZero();
    }
}
