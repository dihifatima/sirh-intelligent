package ma.sirh.backend.controller;

import java.time.Clock;
import java.util.HashMap;
import java.util.Map;

/** Per-peer admission before PDF buffering. The extraction queue separately bounds global work. */
final class PublicUploadLimit {
    private static final long WINDOW_MILLIS = 60_000;
    private static final int MAX_PEERS = 4096;
    private final Map<String, Bucket> peers = new HashMap<>();
    private final Clock clock;
    private long nextCleanup;

    PublicUploadLimit(Clock clock) {
        this.clock = clock;
    }

    synchronized boolean allow(String peer) {
        long now = clock.millis();
        if (now >= nextCleanup) {
            peers.values().removeIf(bucket -> bucket.until <= now);
            nextCleanup = now + WINDOW_MILLIS;
        }
        Bucket bucket = peers.get(peer);
        if (bucket == null || bucket.until <= now) {
            if (bucket == null && peers.size() >= MAX_PEERS) return false;
            bucket = new Bucket(now + WINDOW_MILLIS);
            peers.put(peer, bucket);
        }
        if (bucket.count >= 5) return false;
        bucket.count++;
        return true;
    }

    private static final class Bucket {
        final long until;
        int count;
        Bucket(long until) { this.until = until; }
    }
}
