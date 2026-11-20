package ma.sirh.backend.service;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class LoginRateLimiterTest {
    @Test void separatesIpAndUsernameAndExpiresWithoutPermanentLock() {
        var clock = new AdjustableClock();
        var limiter = new LoginRateLimiter(2, 60, 8, clock);
        assertEquals(0, limiter.retryAfter("192.0.2.1", "conseiller"));
        assertEquals(0, limiter.recordFailure("192.0.2.1", "conseiller"));
        assertEquals(60, limiter.recordFailure("192.0.2.1", "conseiller"));
        assertEquals(60, limiter.retryAfter("192.0.2.1", "autre"));
        assertEquals(60, limiter.retryAfter("192.0.2.2", "CONSEILLER"));
        clock.advanceSeconds(61);
        assertEquals(0, limiter.retryAfter("192.0.2.1", "conseiller"));
        assertEquals(0, limiter.recordFailure("192.0.2.1", "conseiller"));
        limiter.recordSuccess("conseiller");
        assertEquals(0, limiter.retryAfter("192.0.2.2", "conseiller"));
    }
    @Test void boundedStoreFailsClosedUntilWindowExpires() {
        var clock = new AdjustableClock();
        var limiter = new LoginRateLimiter(3, 30, 2, clock);
        assertEquals(0, limiter.recordFailure("192.0.2.1", "one"));
        assertEquals(30, limiter.retryAfter("192.0.2.2", "two"));
        clock.advanceSeconds(31);
        assertEquals(0, limiter.retryAfter("192.0.2.2", "two"));
    }
    private static final class AdjustableClock extends Clock {
        private long millis = 1_000_000;
        void advanceSeconds(long seconds) { millis += seconds * 1000; }
        @Override public ZoneId getZone() { return ZoneId.of("UTC"); }
        @Override public Clock withZone(ZoneId zone) { return this; }
        @Override public Instant instant() { return Instant.ofEpochMilli(millis); }
        @Override public long millis() { return millis; }
    }
}
