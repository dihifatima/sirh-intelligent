package ma.sirh.backend.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

class RequestRateLimiterTest {

    private static final class MutableClock extends Clock {
        private final AtomicLong millis = new AtomicLong(1_000_000);

        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return this; }
        @Override public Instant instant() { return Instant.ofEpochMilli(millis.get()); }
        void advance(Duration duration) { millis.addAndGet(duration.toMillis()); }
    }

    @Test
    void allowsRequestsUpToTheLimitThenReturnsRetryAfter() {
        MutableClock clock = new MutableClock();
        RequestRateLimiter limiter = new RequestRateLimiter(100, clock);

        for (int i = 0; i < 3; i++) assertEquals(0, limiter.acquire("user:a", 3, 60));
        assertTrue(limiter.acquire("user:a", 3, 60) > 0);
    }

    @Test
    void separateKeysHaveIndependentWindows() {
        RequestRateLimiter limiter = new RequestRateLimiter(100, new MutableClock());

        for (int i = 0; i < 3; i++) assertEquals(0, limiter.acquire("user:a", 3, 60));
        assertEquals(0, limiter.acquire("user:b", 3, 60));
    }

    @Test
    void windowExpiresAndAllowsRequestsAgain() {
        MutableClock clock = new MutableClock();
        RequestRateLimiter limiter = new RequestRateLimiter(100, clock);
        for (int i = 0; i < 3; i++) limiter.acquire("user:a", 3, 60);

        clock.advance(Duration.ofSeconds(61));

        assertEquals(0, limiter.acquire("user:a", 3, 60));
    }

    @Test
    void refusesNewKeysWhenTheTableIsFull() {
        RequestRateLimiter limiter = new RequestRateLimiter(2, new MutableClock());
        assertEquals(0, limiter.acquire("user:a", 3, 60));
        assertEquals(0, limiter.acquire("user:b", 3, 60));

        assertTrue(limiter.acquire("user:c", 3, 60) > 0);
    }
}
