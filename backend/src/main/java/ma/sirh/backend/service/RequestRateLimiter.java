package ma.sirh.backend.service;

import java.time.Clock;
import java.util.HashMap;
import java.util.Map;

/**
 * Bounded fixed-window limiter for authenticated API routes.
 *
 * <p>Process-local by design: this deployment runs one Spring instance. A
 * multi-instance deployment must replace it with a shared store (for example
 * Redis) so limits are not multiplied by the number of replicas.</p>
 */
public final class RequestRateLimiter {
    private final int maxEntries;
    private final Clock clock;
    private final Map<String, Window> windows = new HashMap<>();

    public RequestRateLimiter(int maxEntries, Clock clock) {
        if (maxEntries < 2) throw new IllegalArgumentException("Configuration du limiteur invalide");
        this.maxEntries = maxEntries;
        this.clock = clock;
    }

    /** Returns 0 when the request is allowed, otherwise the Retry-After delay in seconds. */
    public synchronized long acquire(String key, int max, long windowSeconds) {
        long now = clock.millis();
        long windowMillis = windowSeconds * 1000;
        prune(now, windowMillis);
        Window window = windows.get(key);
        if (window == null) {
            if (windows.size() >= maxEntries) return Math.max(1, windowSeconds);
            windows.put(key, new Window(now));
            return 0;
        }
        if (window.count >= max) {
            return Math.max(1, (window.startedAt + windowMillis - now + 999) / 1000);
        }
        window.count++;
        return 0;
    }

    private void prune(long now, long windowMillis) {
        windows.values().removeIf(window -> now - window.startedAt >= windowMillis);
    }

    private static final class Window {
        final long startedAt;
        int count = 1;
        Window(long startedAt) { this.startedAt = startedAt; }
    }
}
