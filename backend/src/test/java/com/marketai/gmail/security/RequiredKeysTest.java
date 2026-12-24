package com.marketai.gmail.security;

import com.marketai.auth.security.JwtService;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Base64;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class RequiredKeysTest {

    private static PasswordCipher requiredCipher(String key) {
        PasswordCipher c = new PasswordCipher();
        ReflectionTestUtils.setField(c, "requireConfiguredKey", true);
        ReflectionTestUtils.setField(c, "configuredKeyB64", key);
        ReflectionTestUtils.invokeMethod(c, "init");
        return c;
    }

    private static JwtService requiredJwt(String secret) {
        JwtService s = new JwtService();
        ReflectionTestUtils.setField(s, "requireConfiguredSecret", true);
        ReflectionTestUtils.setField(s, "secret", secret);
        ReflectionTestUtils.invokeMethod(s, "initSecret");
        return s;
    }

    @Test
    void missingOrBlankPdfKeyStopsStartupWhenRequired() {
        assertThatThrownBy(() -> requiredCipher(null)).isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("PDF_PASSWORD_ENC_KEY is required");
        assertThatThrownBy(() -> requiredCipher("   ")).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void malformedOrShortPdfKeyStopsStartupWhenRequired() {
        assertThatThrownBy(() -> requiredCipher("not*base64")).isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("base64");
        String sixteen = Base64.getEncoder().encodeToString(new byte[16]);
        assertThatThrownBy(() -> requiredCipher(sixteen)).isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("32 bytes");
    }

    @Test
    void validPdfKeyIsUsedAndNeverEphemeral() {
        PasswordCipher c = requiredCipher(Base64.getEncoder().encodeToString(new byte[32]));
        assertThat(c.isEphemeral()).isFalse();
        assertThat(c.decrypt(c.encrypt("secret"))).isEqualTo("secret");
    }

    @Test
    void missingOrShortJwtSecretStopsStartupWhenRequired() {
        assertThatThrownBy(() -> requiredJwt("")).isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("JWT_SECRET is required");
        assertThatThrownBy(() -> requiredJwt("short-secret")).isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("at least 32 bytes");
    }

    @Test
    void strongJwtSecretIsAccepted() {
        JwtService s = requiredJwt("x".repeat(48));
        assertThat(ReflectionTestUtils.getField(s, "secret")).isEqualTo("x".repeat(48));
    }
}
