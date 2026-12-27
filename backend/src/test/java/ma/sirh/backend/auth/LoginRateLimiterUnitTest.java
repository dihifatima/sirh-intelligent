package ma.sirh.backend.auth;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import java.time.Clock;

@ExtendWith(MockitoExtension.class)
class LoginRateLimiterUnitTest {
    @Mock Clock clock;

    @Test void blocksAfterMaxFailuresThenExpires() {
        when(clock.millis()).thenReturn(0L, 0L, 1_000L, 60_000L);
        LoginRateLimiter limiter = new LoginRateLimiter(2, 60, 10, clock);
        assertEquals(0, limiter.recordFailure("ip", "alice"));
        assertEquals(60, limiter.recordFailure("ip", "alice"));
        assertEquals(59, limiter.retryAfter("ip", "alice"));
        assertEquals(0, limiter.retryAfter("ip", "alice"));
    }

    @Test void refusesNewKeysWhenFull() {
        when(clock.millis()).thenReturn(0L);
        LoginRateLimiter limiter = new LoginRateLimiter(5, 60, 2, clock);
        limiter.recordFailure("ip1", "alice");
        assertEquals(60, limiter.retryAfter("ip2", "bob"));
        assertEquals(60, limiter.recordFailure("ip2", "bob"));
    }

    @Test void rejectsInvalidConfiguration() {
        assertThrows(IllegalArgumentException.class, () -> new LoginRateLimiter(0, 60, 10, clock));
        assertThrows(IllegalArgumentException.class, () -> new LoginRateLimiter(1, 0, 10, clock));
        assertThrows(IllegalArgumentException.class, () -> new LoginRateLimiter(1, 60, 1, clock));
    }
}
