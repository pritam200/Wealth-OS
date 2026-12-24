package com.marketai.gmail.security;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Base64;

import static org.assertj.core.api.Assertions.assertThat;

class LegacyTokenEncryptionTest {

    private PasswordCipher cipher;
    private PasswordCipher otherKey;
    private JdbcTemplate jdbc;

    private static PasswordCipher cipherWithKey(byte fill) {
        byte[] raw = new byte[32];
        java.util.Arrays.fill(raw, fill);
        PasswordCipher c = new PasswordCipher();
        ReflectionTestUtils.setField(c, "configuredKeyB64", Base64.getEncoder().encodeToString(raw));
        ReflectionTestUtils.invokeMethod(c, "init");
        return c;
    }

    @BeforeEach
    void setUp() {
        cipher = cipherWithKey((byte) 7);
        otherKey = cipherWithKey((byte) 9);
        jdbc = new JdbcTemplate(new DriverManagerDataSource(
            "jdbc:h2:mem:legacy_tokens_" + System.nanoTime() + ";MODE=PostgreSQL;DB_CLOSE_DELAY=-1", "sa", ""));
        jdbc.execute("create table gmail_tokens (id bigint primary key, access_token varchar(4000), refresh_token varchar(4000))");
    }

    @Test
    void plaintextTokensAreEncryptedOnceAndCiphertextIsLeftAlone() {
        String alreadyEncrypted = cipher.encrypt("1//refresh-current");
        String foreign = otherKey.encrypt("1//refresh-foreign");
        jdbc.update("insert into gmail_tokens values (1, 'ya29.plain-access', '1//0g-plain_refresh')");
        jdbc.update("insert into gmail_tokens values (2, null, ?)", alreadyEncrypted);
        jdbc.update("insert into gmail_tokens values (3, '', ?)", foreign);

        LegacyTokenEncryption.Result first = LegacyTokenEncryption.migrate(jdbc, cipher);

        assertThat(first.encrypted()).isEqualTo(2);
        assertThat(first.unreadable()).isEqualTo(1);
        String access = jdbc.queryForObject("select access_token from gmail_tokens where id = 1", String.class);
        String refresh = jdbc.queryForObject("select refresh_token from gmail_tokens where id = 1", String.class);
        assertThat(cipher.decrypt(access)).isEqualTo("ya29.plain-access");
        assertThat(cipher.decrypt(refresh)).isEqualTo("1//0g-plain_refresh");
        assertThat(jdbc.queryForObject("select refresh_token from gmail_tokens where id = 2", String.class)).isEqualTo(alreadyEncrypted);
        assertThat(jdbc.queryForObject("select refresh_token from gmail_tokens where id = 3", String.class)).isEqualTo(foreign);

        LegacyTokenEncryption.Result second = LegacyTokenEncryption.migrate(jdbc, cipher);
        assertThat(second.encrypted()).isZero();
        assertThat(jdbc.queryForObject("select access_token from gmail_tokens where id = 1", String.class)).isEqualTo(access);
    }

    @Test
    void converterNeverReturnsUndecryptableDataAsTheSecret() {
        Object previous = ReflectionTestUtils.getField(EncryptedStringConverter.class, "cipher");
        try {
            EncryptedStringConverter converter = new EncryptedStringConverter();
            converter.setCipher(cipher);

            String stored = converter.convertToDatabaseColumn("ya29.token");
            assertThat(stored).isNotEqualTo("ya29.token");
            assertThat(converter.convertToEntityAttribute(stored)).isEqualTo("ya29.token");
            assertThat(converter.convertToDatabaseColumn(stored)).isEqualTo(stored);

            assertThat(converter.convertToEntityAttribute("ya29.legacy-plaintext")).isNull();
            assertThat(converter.convertToEntityAttribute(otherKey.encrypt("x"))).isNull();
        } finally {
            ReflectionTestUtils.setField(EncryptedStringConverter.class, "cipher", previous);
        }
    }
}
