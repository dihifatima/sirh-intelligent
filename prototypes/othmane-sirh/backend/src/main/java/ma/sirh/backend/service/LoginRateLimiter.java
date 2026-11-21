package ma.sirh.backend.service;

import java.time.Clock;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/** Bounded, process-local failed-login limiter. Never uses client-supplied forwarding headers. */
public final class LoginRateLimiter {
    private final int maxAttempts;
    private final long windowMillis;
    private final int maxEntries;
    private final Clock clock;
    private final Map<String, Bucket> attempts = new HashMap<>();

    public LoginRateLimiter(int maxAttempts, long windowSeconds, int maxEntries, Clock clock) {
        if (maxAttempts < 1 || maxAttempts > 100 || windowSeconds < 1 || windowSeconds > 86400 || maxEntries < 2)
            throw new IllegalArgumentException("Configuration de limitation des connexions invalide");
        this.maxAttempts = maxAttempts;
        this.windowMillis = windowSeconds * 1000;
        this.maxEntries = maxEntries;
        this.clock = clock;
    }
    public synchronized long retryAfter(String peerIp, String username) {
        long now = clock.millis();
        prune(now);
        long ip = remaining(attempts.get(ipKey(peerIp)), now);
        long user = remaining(attempts.get(userKey(username)), now);
        if (ip > 0 || user > 0) return Math.max(ip, user);
        if (attempts.size() + missingKeys(peerIp, username) > maxEntries) return windowMillis / 1000;
        return 0;
    }
    public synchronized long recordFailure(String peerIp, String username) {
        long now = clock.millis();
        prune(now);
        if (attempts.size() + missingKeys(peerIp, username) > maxEntries)
            return windowMillis / 1000;
        increment(ipKey(peerIp), now);
        increment(userKey(username), now);
        return Math.max(remaining(attempts.get(ipKey(peerIp)), now), remaining(attempts.get(userKey(username)), now));
    }
    public synchronized void recordSuccess(String username) { attempts.remove(userKey(username)); }
    private int missingKeys(String peerIp, String username) {
        return (attempts.containsKey(ipKey(peerIp)) ? 0 : 1) + (attempts.containsKey(userKey(username)) ? 0 : 1);
    }
    private void increment(String key, long now) {
        Bucket bucket = attempts.get(key);
        if (bucket == null) attempts.put(key, new Bucket(now, 1));
        else bucket.count++;
    }
    private long remaining(Bucket bucket, long now) {
        if (bucket == null || bucket.count < maxAttempts) return 0;
        return Math.max(1, (bucket.startedAt + windowMillis - now + 999) / 1000);
    }
    private void prune(long now) { attempts.values().removeIf(bucket -> now - bucket.startedAt >= windowMillis); }
    private static String ipKey(String ip) { return "ip:" + (ip == null ? "unknown" : ip); }
    private static String userKey(String username) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(
                    (username == null ? "" : username.strip().toLowerCase(Locale.ROOT)).getBytes(StandardCharsets.UTF_8));
            return "user:" + HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException error) { throw new IllegalStateException("SHA-256 indisponible", error); }
    }
    private static final class Bucket {
        final long startedAt;
        int count;
        Bucket(long startedAt, int count) { this.startedAt = startedAt; this.count = count; }
    }
}
