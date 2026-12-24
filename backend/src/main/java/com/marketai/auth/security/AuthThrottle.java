package com.marketai.auth.security;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Brute-force brakes on the unauthenticated auth endpoints: a sliding-window cap per client address
 * for each action, and a temporary lock on an account after repeated wrong passwords.
 *
 * <p>In process memory, so the limits are per backend instance and reset on restart. That is enough
 * for the single-instance deployment; a second instance needs a shared store (Bucket4j/Redis).
 */
@Component
public class AuthThrottle {

    public enum Action {
        LOGIN(10, Duration.ofMinutes(1)),
        OTP_REQUEST(5, Duration.ofMinutes(10)),
        OTP_VERIFY(20, Duration.ofMinutes(10)),
        REGISTER(5, Duration.ofHours(1)),
        REFRESH(60, Duration.ofMinutes(1));

        final int limit;
        final Duration window;

        Action(int limit, Duration window) { this.limit = limit; this.window = window; }
    }

    static final int MAX_KEYS = 20_000;

    private final Clock clock;
    private final boolean enabled;
    private final int failuresBeforeLock;
    private final Duration lockFor;
    private final Map<String, Deque<Instant>> hits = new ConcurrentHashMap<>();
    private final Map<String, Deque<Instant>> failures = new ConcurrentHashMap<>();

    @org.springframework.beans.factory.annotation.Autowired
    public AuthThrottle(@Value("${app.auth.throttle.enabled:true}") boolean enabled,
                        @Value("${app.auth.throttle.login-failures-before-lock:5}") int failuresBeforeLock,
                        @Value("${app.auth.throttle.lock-minutes:15}") int lockMinutes) {
        this(Clock.systemUTC(), enabled, failuresBeforeLock, Duration.ofMinutes(lockMinutes));
    }

    AuthThrottle(Clock clock, boolean enabled, int failuresBeforeLock, Duration lockFor) {
        this.clock = clock;
        this.enabled = enabled;
        this.failuresBeforeLock = failuresBeforeLock;
        this.lockFor = lockFor;
    }

    /** Counts one attempt of {@code action} from {@code clientIp}; 429 once the window is full. */
    public void checkAddress(Action action, String clientIp) {
        if (!enabled) return;
        String key = action.name() + '|' + (clientIp == null || clientIp.isBlank() ? "unknown" : clientIp);
        Instant now = clock.instant();
        Deque<Instant> q = hits.computeIfAbsent(key, k -> new ArrayDeque<>());
        long retryAfter;
        synchronized (q) {
            prune(q, now.minus(action.window));
            if (q.size() < action.limit) {
                q.addLast(now);
                evictIfLarge(hits, now);
                return;
            }
            retryAfter = Math.max(1, Duration.between(now, q.peekFirst().plus(action.window)).toSeconds());
        }
        throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS,
                "Too many attempts from this address. Try again in " + humanSeconds(retryAfter) + ".");
    }

    /** 429 while {@code email} is locked after repeated wrong passwords. Checked before the password. */
    public void checkAccount(String email) {
        if (!enabled || email == null) return;
        Deque<Instant> q = failures.get(normalise(email));
        if (q == null) return;
        Instant now = clock.instant();
        long retryAfter;
        synchronized (q) {
            prune(q, now.minus(lockFor));
            if (q.size() < failuresBeforeLock) return;
            retryAfter = Math.max(1, Duration.between(now, q.peekLast().plus(lockFor)).toSeconds());
        }
        throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS,
                "Sign-in for this account is paused after repeated wrong passwords. Try again in " + humanSeconds(retryAfter) + ".");
    }

    public void recordLoginFailure(String email) {
        if (!enabled || email == null) return;
        Instant now = clock.instant();
        Deque<Instant> q = failures.computeIfAbsent(normalise(email), k -> new ArrayDeque<>());
        synchronized (q) {
            prune(q, now.minus(lockFor));
            q.addLast(now);
        }
        evictIfLarge(failures, now);
    }

    public void recordLoginSuccess(String email) {
        if (email != null) failures.remove(normalise(email));
    }

    private static void prune(Deque<Instant> q, Instant cutoff) {
        while (!q.isEmpty() && !q.peekFirst().isAfter(cutoff)) q.pollFirst();
    }

    private void evictIfLarge(Map<String, Deque<Instant>> map, Instant now) {
        if (map.size() <= MAX_KEYS) return;
        Instant cutoff = now.minus(Duration.ofHours(1));
        map.entrySet().removeIf(e -> {
            synchronized (e.getValue()) {
                return e.getValue().isEmpty() || !e.getValue().peekLast().isAfter(cutoff);
            }
        });
    }

    private static String normalise(String email) {
        return email.trim().toLowerCase(Locale.ROOT);
    }

    private static String humanSeconds(long s) {
        if (s < 60) return s + " second" + (s == 1 ? "" : "s");
        long m = (s + 59) / 60;
        return m + " minute" + (m == 1 ? "" : "s");
    }
}
