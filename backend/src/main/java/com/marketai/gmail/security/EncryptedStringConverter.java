package com.marketai.gmail.security;

import jakarta.persistence.AttributeConverter;
import jakarta.persistence.Converter;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * AES-GCM at-rest encryption for sensitive string columns (Gmail OAuth tokens).
 *
 * <p>A stored value that does not decrypt with the current key reads as {@code null} (the mailbox
 * shows as needing to be reconnected); it is never handed to the application as if it were the
 * secret. Plaintext rows written before this converter existed are encrypted in place at startup
 * by {@link LegacyTokenEncryption}, before anything reads them.
 */
@Slf4j
@Component
@Converter
public class EncryptedStringConverter implements AttributeConverter<String, String> {

    private static PasswordCipher cipher;

    @Autowired
    void setCipher(PasswordCipher passwordCipher) {
        EncryptedStringConverter.cipher = passwordCipher;
    }

    @Override
    public String convertToDatabaseColumn(String attribute) {
        if (attribute == null || attribute.isBlank()) return attribute;
        if (cipher == null) throw new IllegalStateException("Encryption is not initialised; refusing to store a secret in plaintext");
        // Already encrypted blobs start with a base64 IV+ciphertext that decrypts cleanly;
        // re-encrypting them would nest ciphertexts. Detect by attempting decrypt.
        if (cipher.canDecrypt(attribute)) return attribute;
        return cipher.encrypt(attribute);
    }

    @Override
    public String convertToEntityAttribute(String dbData) {
        if (dbData == null || dbData.isBlank()) return dbData;
        if (cipher == null) return null;
        try {
            return cipher.decrypt(dbData);
        } catch (RuntimeException e) {
            log.warn("A stored token could not be decrypted with the current key; treating it as absent (reconnect required)");
            return null;
        }
    }
}
