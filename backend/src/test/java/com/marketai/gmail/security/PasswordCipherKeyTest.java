package com.marketai.gmail.security;

import com.marketai.gmail.service.PdfLockFailure;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Base64;

import static org.assertj.core.api.Assertions.assertThat;

class PasswordCipherKeyTest {

    private static PasswordCipher cipherWithKey(byte fill) {
        byte[] raw = new byte[32];
        java.util.Arrays.fill(raw, fill);
        PasswordCipher c = new PasswordCipher();
        ReflectionTestUtils.setField(c, "configuredKeyB64", Base64.getEncoder().encodeToString(raw));
        ReflectionTestUtils.invokeMethod(c, "init");
        return c;
    }

    @Test
    void aValueEncryptedWithAnotherKeyIsReportedUnreadableNotThrown() {
        PasswordCipher old = cipherWithKey((byte) 1);
        PasswordCipher current = cipherWithKey((byte) 2);
        String saved = old.encrypt("ABCDE1234F");

        assertThat(old.canDecrypt(saved)).isTrue();
        assertThat(current.canDecrypt(saved)).isFalse();
        assertThat(current.canDecrypt("not base64 at all")).isFalse();
        assertThat(current.canDecrypt(null)).isFalse();
        assertThat(current.isEphemeral()).isFalse();
    }

    @Test
    void lockFailureCodesNameTheCause() {
        assertThat(PdfLockFailure.codeOf("NEEDS_PASSWORD", "x")).isNull();
        assertThat(PdfLockFailure.codeOf("PASSWORD_FAILED", PdfLockFailure.KEY_CHANGED_MESSAGE)).isEqualTo("ENCRYPTION_KEY_CHANGED");
        assertThat(PdfLockFailure.codeOf("PASSWORD_FAILED", PdfLockFailure.KEY_TEMPORARY_MESSAGE)).isEqualTo("ENCRYPTION_KEY_TEMPORARY");
        assertThat(PdfLockFailure.codeOf("PASSWORD_FAILED", PdfLockFailure.WRONG_PASSWORD_MESSAGE)).isEqualTo("WRONG_PASSWORD");
        assertThat(PdfLockFailure.codeOf("PASSWORD_FAILED", null)).isEqualTo("WRONG_PASSWORD");
        assertThat(PdfLockFailure.isKeyProblem("PASSWORD_FAILED", PdfLockFailure.KEY_CHANGED_MESSAGE)).isTrue();
        assertThat(PdfLockFailure.isKeyProblem("PASSWORD_FAILED", PdfLockFailure.WRONG_PASSWORD_MESSAGE)).isFalse();
    }
}
