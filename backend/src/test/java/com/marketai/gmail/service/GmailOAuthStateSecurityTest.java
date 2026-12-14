package com.marketai.gmail.service;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

class GmailOAuthStateSecurityTest {

    private GmailClientService service;

    @BeforeEach
    void setUp() {
        service = new GmailClientService();
        ReflectionTestUtils.setField(service, "clientId", "test-client-id");
        ReflectionTestUtils.setField(service, "clientSecret", "super-secret-oauth-hmac-key");
    }

    @Test
    void signedStateVerifiesOnceAndRejectsReplayAndTampering() throws Exception {
        String state = service.signState(42L);
        assertThat(state).contains(":").contains(".");

        assertThat(service.verifyAndExtractUserId(state)).isEqualTo(42L);
        // Replay of the exact same nonce/state must be refused.
        assertThat(service.verifyAndExtractUserId(state)).isNull();

        // Tampering with user id or signature fails.
        String tampered = "99" + state.substring(state.indexOf(':'));
        assertThat(service.verifyAndExtractUserId(tampered)).isNull();
        assertThat(service.verifyAndExtractUserId("42")).isNull();
        assertThat(service.verifyAndExtractUserId(null)).isNull();
    }

    @Test
    void rejectsExpiredState() throws Exception {
        long staleEpoch = Instant.now().getEpochSecond() - 1000L;
        String payload = "42:" + staleEpoch + ":abcdefghijklmnop";
        String sig = ReflectionTestUtils.invokeMethod(service, "hmacSha256", payload);
        assertThat(service.verifyAndExtractUserId(payload + "." + sig)).isNull();
    }
}
