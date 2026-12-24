package com.marketai.gmail.security;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.Base64;
import java.util.List;
import java.util.Map;

/**
 * Encrypts Gmail OAuth tokens that were stored in plaintext before {@link EncryptedStringConverter}
 * existed. Runs after every singleton is built (so after Flyway) and before the context publishes
 * its refresh event that starts the schedulers, so no sync reads a token before it is migrated.
 *
 * <p>A value is treated as plaintext only when it is not base64 of at least an IV and a GCM tag;
 * anything that looks like ciphertext under a different key is left untouched (it reads as absent
 * and the mailbox must be reconnected) rather than being wrapped in a second layer.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class LegacyTokenEncryption implements SmartInitializingSingleton {

    static final String[] COLUMNS = {"access_token", "refresh_token"};
    private static final int MIN_CIPHERTEXT_BYTES = 12 + 16;

    private final ObjectProvider<JdbcTemplate> jdbcProvider;
    private final PasswordCipher cipher;

    @Override
    public void afterSingletonsInstantiated() {
        JdbcTemplate jdbc = jdbcProvider.getIfAvailable();
        if (jdbc == null) return;
        if (cipher.isEphemeral()) {
            log.warn("Skipping legacy Gmail token encryption: the encryption key is temporary and would be lost on restart");
            return;
        }
        try {
            Result r = migrate(jdbc, cipher);
            if (r.encrypted() > 0) log.info("Encrypted {} legacy plaintext Gmail token value(s) at rest", r.encrypted());
            if (r.unreadable() > 0) {
                log.warn("{} Gmail token value(s) were encrypted with a different key and cannot be read; "
                    + "the affected mailbox(es) must be reconnected", r.unreadable());
            }
        } catch (RuntimeException e) {
            log.warn("Legacy Gmail token encryption did not run: {}", e.getMessage());
        }
    }

    record Result(int encrypted, int unreadable) {}

    static Result migrate(JdbcTemplate jdbc, PasswordCipher cipher) {
        int encrypted = 0;
        int unreadable = 0;
        List<Map<String, Object>> rows = jdbc.queryForList("select id, access_token, refresh_token from gmail_tokens");
        for (Map<String, Object> row : rows) {
            Object id = row.get("id");
            for (String column : COLUMNS) {
                Object raw = row.get(column);
                if (!(raw instanceof String value) || value.isBlank() || cipher.canDecrypt(value)) continue;
                if (looksLikeCiphertext(value)) {
                    unreadable++;
                    continue;
                }
                jdbc.update("update gmail_tokens set " + column + " = ? where id = ?", cipher.encrypt(value), id);
                encrypted++;
            }
        }
        return new Result(encrypted, unreadable);
    }

    static boolean looksLikeCiphertext(String value) {
        try {
            return Base64.getDecoder().decode(value.trim()).length >= MIN_CIPHERTEXT_BYTES;
        } catch (IllegalArgumentException e) {
            return false;
        }
    }
}
