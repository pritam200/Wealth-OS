package com.marketai.auth.security;

import com.marketai.auth.security.AuthThrottle.Action;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AuthThrottleTest {

    /** A clock the test can move forward. */
    static final class MutableClock extends Clock {
        Instant now = Instant.parse("2026-12-23T10:00:00Z");
        @Override public ZoneOffset getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(java.time.ZoneId zone) { return this; }
        @Override public Instant instant() { return now; }
        void advance(Duration d) { now = now.plus(d); }
    }

    private final MutableClock clock = new MutableClock();
    private final AuthThrottle throttle = new AuthThrottle(clock, true, 5, Duration.ofMinutes(15));

    @Test
    void addressIsRefusedWithTooManyRequestsOnceTheWindowIsFullThenRecovers() {
        for (int i = 0; i < 10; i++) throttle.checkAddress(Action.LOGIN, "10.0.0.1");

        assertThatThrownBy(() -> throttle.checkAddress(Action.LOGIN, "10.0.0.1"))
            .isInstanceOf(ResponseStatusException.class)
            .satisfies(e -> assertThat(((ResponseStatusException) e).getStatusCode().value()).isEqualTo(429))
            .hasMessageContaining("Try again in");
        assertThatCode(() -> throttle.checkAddress(Action.LOGIN, "10.0.0.2")).doesNotThrowAnyException();
        assertThatCode(() -> throttle.checkAddress(Action.OTP_VERIFY, "10.0.0.1")).doesNotThrowAnyException();

        clock.advance(Duration.ofSeconds(61));
        assertThatCode(() -> throttle.checkAddress(Action.LOGIN, "10.0.0.1")).doesNotThrowAnyException();
    }

    @Test
    void otpRequestsAreCappedPerAddress() {
        for (int i = 0; i < 5; i++) throttle.checkAddress(Action.OTP_REQUEST, "10.0.0.1");
        assertThatThrownBy(() -> throttle.checkAddress(Action.OTP_REQUEST, "10.0.0.1"))
            .isInstanceOf(ResponseStatusException.class);
    }

    @Test
    void accountLocksAfterRepeatedWrongPasswordsAndUnlocksAfterTheLockPeriod() {
        for (int i = 0; i < 4; i++) throttle.recordLoginFailure("User@Example.com");
        assertThatCode(() -> throttle.checkAccount("user@example.com")).doesNotThrowAnyException();

        throttle.recordLoginFailure("user@example.com ");
        assertThatThrownBy(() -> throttle.checkAccount("USER@example.com"))
            .isInstanceOf(ResponseStatusException.class)
            .hasMessageContaining("15 minutes");

        clock.advance(Duration.ofMinutes(15).plusSeconds(1));
        assertThatCode(() -> throttle.checkAccount("user@example.com")).doesNotThrowAnyException();
    }

    @Test
    void successfulLoginClearsFailures() {
        for (int i = 0; i < 4; i++) throttle.recordLoginFailure("a@b.c");
        throttle.recordLoginSuccess("a@b.c");
        throttle.recordLoginFailure("a@b.c");
        assertThatCode(() -> throttle.checkAccount("a@b.c")).doesNotThrowAnyException();
    }

    @Test
    void disabledThrottleNeverRefuses() {
        AuthThrottle off = new AuthThrottle(clock, false, 1, Duration.ofMinutes(15));
        for (int i = 0; i < 100; i++) off.checkAddress(Action.LOGIN, "10.0.0.1");
        off.recordLoginFailure("a@b.c");
        off.recordLoginFailure("a@b.c");
        assertThatCode(() -> off.checkAccount("a@b.c")).doesNotThrowAnyException();
    }
}
