package ma.sirh.backend.controller;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PublicUploadLimitTest {
    @Test void admitsFiveAttemptsPerWindowAndResetsOnExpiry() {
        var clock = new AdjustableClock();
        var limit = new PublicUploadLimit(clock);
        for (int attempt = 0; attempt < 5; attempt++) {
            assertTrue(limit.allow("192.0.2.1"), "attempt " + (attempt + 1) + " should be admitted");
        }
        assertFalse(limit.allow("192.0.2.1"));
        clock.advanceMillis(59_999);
        assertFalse(limit.allow("192.0.2.1"));
        clock.advanceMillis(1);
        assertTrue(limit.allow("192.0.2.1"));
        for (int attempt = 1; attempt < 5; attempt++) {
            assertTrue(limit.allow("192.0.2.1"), "new-window attempt " + (attempt + 1) + " should be admitted");
        }
        assertFalse(limit.allow("192.0.2.1"));
    }

    @Test void tracksPeersIndependently() {
        var clock = new AdjustableClock();
        var limit = new PublicUploadLimit(clock);
        for (int attempt = 0; attempt < 5; attempt++) {
            assertTrue(limit.allow("192.0.2.1"));
        }
        assertFalse(limit.allow("192.0.2.1"));
        for (int attempt = 0; attempt < 5; attempt++) {
            assertTrue(limit.allow("192.0.2.2"), "peer 2 attempt " + (attempt + 1) + " should be admitted");
        }
        assertFalse(limit.allow("192.0.2.2"));
        assertFalse(limit.allow("192.0.2.1"));
        clock.advanceMillis(60_000);
        assertTrue(limit.allow("192.0.2.2"));
        assertTrue(limit.allow("192.0.2.1"));
    }

    @Test void boundsTrackedPeersAndFreesSlotsAfterWindow() {
        var clock = new AdjustableClock();
        var limit = new PublicUploadLimit(clock);
        int maxPeers = 4096;
        for (int peer = 0; peer < maxPeers; peer++) {
            assertTrue(limit.allow("peer-" + peer), "peer " + peer + " should be admitted before the map is full");
        }
        assertFalse(limit.allow("overflow"), "a new peer must be rejected while the map is full");
        assertTrue(limit.allow("peer-0"), "an already tracked peer keeps its remaining window");
        clock.advanceMillis(60_000);
        assertTrue(limit.allow("overflow"), "a new peer is admitted once expired buckets are cleaned up");
    }

    private static final class AdjustableClock extends Clock {
        private long millis = 1_000_000;
        void advanceMillis(long amount) { millis += amount; }
        @Override public ZoneId getZone() { return ZoneId.of("UTC"); }
        @Override public Clock withZone(ZoneId zone) { return this; }
        @Override public Instant instant() { return Instant.ofEpochMilli(millis); }
        @Override public long millis() { return millis; }
    }
}
