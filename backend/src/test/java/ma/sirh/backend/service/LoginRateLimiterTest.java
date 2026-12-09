package ma.sirh.backend.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class LoginRateLimiterTest {

    private static final class MutableClock extends Clock {
        private Instant now = Instant.parse("2026-12-08T10:00:00Z");
        void advance(Duration duration) { now = now.plus(duration); }
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return this; }
        @Override public Instant instant() { return now; }
    }

    private MutableClock clock;
    private LoginRateLimiter limiter;

    @BeforeEach
    void setUp() {
        clock = new MutableClock();
        limiter = new LoginRateLimiter(3, 60, 100, clock);
    }

    @ParameterizedTest
    @CsvSource({"0,60,10", "101,60,10", "3,0,10", "3,86401,10", "3,60,1"})
    void constructor_rejectsInvalidConfiguration(int attempts, long window, int entries) {
        assertThatThrownBy(() -> new LoginRateLimiter(attempts, window, entries, clock))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("limitation des connexions");
    }

    @Test
    void retryAfter_isZeroWithoutFailures() {
        assertThat(limiter.retryAfter("1.1.1.1", "salma")).isZero();
    }

    @Test
    void recordFailure_locksAfterMaxAttempts_andReportsRemainingSeconds() {
        assertThat(limiter.recordFailure("1.1.1.1", "salma")).isZero();
        assertThat(limiter.recordFailure("1.1.1.1", "salma")).isZero();
        assertThat(limiter.recordFailure("1.1.1.1", "salma")).isEqualTo(60);
        assertThat(limiter.retryAfter("1.1.1.1", "salma")).isEqualTo(60);

        clock.advance(Duration.ofSeconds(10));
        assertThat(limiter.retryAfter("1.1.1.1", "salma")).isEqualTo(50);
    }

    @Test
    void lock_expiresAfterWindow() {
        for (int i = 0; i < 3; i++) limiter.recordFailure("1.1.1.1", "salma");

        clock.advance(Duration.ofSeconds(60));

        assertThat(limiter.retryAfter("1.1.1.1", "salma")).isZero();
    }

    @Test
    void lockByUsername_appliesFromAnyIp() {
        limiter.recordFailure("ip1", "salma");
        limiter.recordFailure("ip2", "salma");
        assertThat(limiter.recordFailure("ip3", "salma")).isEqualTo(60);

        assertThat(limiter.retryAfter("ip4", "salma")).isEqualTo(60);
        assertThat(limiter.retryAfter("ip4", "autre")).isZero();
    }

    @Test
    void lockByIp_appliesToAnyUsername() {
        limiter.recordFailure("ip1", "u1");
        limiter.recordFailure("ip1", "u2");
        limiter.recordFailure("ip1", "u3");

        assertThat(limiter.retryAfter("ip1", "nouvel-utilisateur")).isEqualTo(60);
    }

    @Test
    void recordSuccess_clearsUserLockButNotIpLock() {
        for (int i = 0; i < 3; i++) limiter.recordFailure("ip1", "salma");

        limiter.recordSuccess("salma");

        assertThat(limiter.retryAfter("ip2", "salma")).isZero();
        assertThat(limiter.retryAfter("ip1", "autre")).isEqualTo(60);
    }

    @Test
    void username_isNormalized() {
        limiter.recordFailure("ip1", " SALMA ");
        limiter.recordFailure("ip2", "salma");

        assertThat(limiter.recordFailure("ip3", "Salma")).isEqualTo(60);
    }

    @Test
    void nullIpAndUsername_areSupported() {
        for (int i = 0; i < 3; i++) limiter.recordFailure(null, null);

        assertThat(limiter.retryAfter(null, null)).isEqualTo(60);
    }

    @Test
    void singleAttemptLimit_locksImmediately() {
        LoginRateLimiter strict = new LoginRateLimiter(1, 60, 100, clock);

        assertThat(strict.recordFailure("ip1", "salma")).isEqualTo(60);
    }

    @Test
    void fullStore_refusesNewKeys_untilEntriesExpire() {
        LoginRateLimiter small = new LoginRateLimiter(3, 60, 2, clock);

        assertThat(small.recordFailure("ip1", "u1")).isZero();
        assertThat(small.recordFailure("ip2", "u2")).isEqualTo(60);
        assertThat(small.retryAfter("ip2", "u2")).isEqualTo(60);
        assertThat(small.retryAfter("ip1", "u1")).isZero();

        clock.advance(Duration.ofSeconds(60));

        assertThat(small.retryAfter("ip2", "u2")).isZero();
    }
}