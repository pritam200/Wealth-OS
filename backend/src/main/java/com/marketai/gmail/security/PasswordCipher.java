package com.marketai.gmail.security;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import jakarta.annotation.PostConstruct;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Base64;

/**
 * AES-256/GCM encryption for statement-unlock passwords saved by {@code PdfImportService}.
 * The key comes from PDF_PASSWORD_ENC_KEY (base64, 32 bytes) — set it in gmail.env alongside
 * the Gmail OAuth secrets. If unset, a random key is generated at startup instead of failing
 * to boot: convenient for local dev, but it means anything saved before a restart becomes
 * undecryptable after one — acceptable there, but PDF_PASSWORD_ENC_KEY must be set and stable
 * in any environment where saved passwords need to survive a restart.
 */
@Component
public class PasswordCipher {
    private static final Logger log = LoggerFactory.getLogger(PasswordCipher.class);
    private static final String TRANSFORM = "AES/GCM/NoPadding";
    private static final int IV_LEN = 12;
    private static final int TAG_LEN_BITS = 128;

    @Value("${app.security.pdf-password-key:}")
    private String configuredKeyB64;

    /**
     * Set in the prod profile: the key must come from configuration, be 32 bytes, and never be
     * generated or read from a file on the host. A hosted copy that would otherwise make up a key
     * refuses to start instead of saving credentials nobody can read after the next restart.
     */
    @Value("${app.security.require-configured-keys:false}")
    private boolean requireConfiguredKey;

    private SecretKey key;
    /** True when no key was configured or found and this process made up its own. */
    private boolean ephemeral;

    @PostConstruct
    void init() {
        if (requireConfiguredKey) {
            key = new SecretKeySpec(requiredKey(configuredKeyB64), "AES");
            return;
        }
        // Spring @Value only reads env vars / application.yml — the key may live
        // in the gitignored gmail.env instead, so check there too.
        if (configuredKeyB64 == null || configuredKeyB64.trim().isEmpty()) {
            configuredKeyB64 = loadFromEnvFile("PDF_PASSWORD_ENC_KEY");
        }
        if (configuredKeyB64 != null && !configuredKeyB64.trim().isEmpty()) {
            byte[] raw = Base64.getDecoder().decode(configuredKeyB64.trim());
            if (raw.length != 32) {
                log.warn("PDF_PASSWORD_ENC_KEY decodes to {} bytes; AES-256 expects 32. The prod profile refuses this key.", raw.length);
            }
            key = new SecretKeySpec(raw, "AES");
            return;
        }
        // No key configured — generate one and persist it to gmail.env so saved
        // passwords survive backend restarts without the user having to manually
        // create and set PDF_PASSWORD_ENC_KEY.
        try {
            KeyGenerator kg = KeyGenerator.getInstance("AES");
            kg.init(256);
            key = kg.generateKey();
            String b64 = Base64.getEncoder().encodeToString(key.getEncoded());
            ephemeral = !persistKeyToEnvFile(b64);
            if (ephemeral) {
                log.error("PDF_PASSWORD_ENC_KEY is not set and no gmail.env was found (looked in {}). This process is using a "
                    + "TEMPORARY key: everything encrypted with it (saved statement passwords, PAN, date of birth) becomes "
                    + "unreadable after a restart. Set PDF_PASSWORD_ENC_KEY or start the backend from the backend directory.",
                    envFileCandidates());
            } else {
                log.info("Generated and saved PDF_PASSWORD_ENC_KEY to gmail.env — passwords will survive restarts.");
            }
        } catch (Exception e) {
            throw new IllegalStateException("Failed to generate AES key", e);
        }
    }

    static byte[] requiredKey(String configuredB64) {
        if (configuredB64 == null || configuredB64.isBlank()) {
            throw new IllegalStateException("PDF_PASSWORD_ENC_KEY is required in this environment and is not set. "
                + "Generate one with `openssl rand -base64 32`.");
        }
        byte[] raw;
        try {
            raw = Base64.getDecoder().decode(configuredB64.trim());
        } catch (IllegalArgumentException e) {
            throw new IllegalStateException("PDF_PASSWORD_ENC_KEY is not valid base64.");
        }
        if (raw.length != 32) {
            throw new IllegalStateException("PDF_PASSWORD_ENC_KEY must decode to 32 bytes (AES-256); it decodes to " + raw.length + ".");
        }
        return raw;
    }

    /**
     * Where gmail.env may be. The working directory alone was not enough: start.sh runs the jar
     * from wherever it was invoked, and from any other directory the file was not found, so the
     * backend quietly made up a new key and every saved password stopped opening.
     */
    static java.util.List<java.io.File> envFileCandidates() {
        java.util.List<java.io.File> out = new java.util.ArrayList<>();
        out.add(new java.io.File("gmail.env"));
        out.add(new java.io.File("backend/gmail.env"));
        try {
            var source = PasswordCipher.class.getProtectionDomain().getCodeSource();
            if (source != null && source.getLocation() != null) {
                String path = source.getLocation().getPath();
                int bang = path.indexOf(".jar");
                java.io.File location = new java.io.File(bang >= 0 ? path.substring(0, bang + 4) : path);
                // backend/.run/app.jar and backend/target/app.jar -> backend/gmail.env; target/classes -> backend/gmail.env
                java.io.File dir = location.getParentFile();
                for (int i = 0; i < 3 && dir != null; i++, dir = dir.getParentFile()) {
                    out.add(new java.io.File(dir, "gmail.env"));
                }
            }
        } catch (RuntimeException ignored) {
            // the working-directory candidates above still apply
        }
        return out;
    }

    private static java.io.File findEnvFile() {
        for (java.io.File f : envFileCandidates()) if (f.isFile()) return f;
        return null;
    }

    private String loadFromEnvFile(String key) {
        java.io.File envFile = findEnvFile();
        if (envFile == null) return null;
        try {
            for (String line : java.nio.file.Files.readAllLines(envFile.toPath(), StandardCharsets.UTF_8)) {
                String trimmed = line.trim();
                if (trimmed.startsWith(key + "=")) {
                    String val = trimmed.substring(key.length() + 1).trim();
                    return val.isEmpty() ? null : val;
                }
            }
        } catch (Exception e) { log.debug("Could not read gmail.env: {}", e.getMessage()); }
        return null;
    }

    private boolean persistKeyToEnvFile(String keyB64) {
        java.io.File envFile = findEnvFile();
        if (envFile == null) {
            log.warn("No gmail.env found — PDF_PASSWORD_ENC_KEY generated but not persisted. " +
                     "Saved passwords will not survive a restart.");
            return false;
        }
        try {
            java.util.List<String> lines = java.nio.file.Files.readAllLines(envFile.toPath(), StandardCharsets.UTF_8);
            boolean found = false;
            for (int i = 0; i < lines.size(); i++) {
                if (lines.get(i).trim().startsWith("PDF_PASSWORD_ENC_KEY=")) {
                    lines.set(i, "PDF_PASSWORD_ENC_KEY=" + keyB64);
                    found = true;
                    break;
                }
            }
            if (!found) lines.add("PDF_PASSWORD_ENC_KEY=" + keyB64);
            com.marketai.common.util.SecretFile.writeLines(envFile.toPath(), lines);
            return true;
        } catch (Exception e) {
            log.warn("Could not write PDF_PASSWORD_ENC_KEY to {}: {}", envFile.getPath(), e.getMessage());
            return false;
        }
    }

    /** True when this process is running on a key it made up and could not save. */
    public boolean isEphemeral() {
        return ephemeral;
    }

    /** Whether {@code encoded} was encrypted with the key in use now. Never throws. */
    public boolean canDecrypt(String encoded) {
        if (encoded == null || encoded.isBlank()) return false;
        try {
            decrypt(encoded);
            return true;
        } catch (RuntimeException e) {
            return false;
        }
    }

    public String encrypt(String plaintext) {
        try {
            byte[] iv = new byte[IV_LEN];
            new SecureRandom().nextBytes(iv);
            Cipher cipher = Cipher.getInstance(TRANSFORM);
            cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(TAG_LEN_BITS, iv));
            byte[] ciphertext = cipher.doFinal(plaintext.getBytes(StandardCharsets.UTF_8));
            byte[] combined = new byte[iv.length + ciphertext.length];
            System.arraycopy(iv, 0, combined, 0, iv.length);
            System.arraycopy(ciphertext, 0, combined, iv.length, ciphertext.length);
            return Base64.getEncoder().encodeToString(combined);
        } catch (Exception e) {
            throw new IllegalStateException("Password encryption failed", e);
        }
    }

    public String decrypt(String encoded) {
        try {
            byte[] combined = Base64.getDecoder().decode(encoded);
            byte[] iv = new byte[IV_LEN];
            byte[] ciphertext = new byte[combined.length - IV_LEN];
            System.arraycopy(combined, 0, iv, 0, IV_LEN);
            System.arraycopy(combined, IV_LEN, ciphertext, 0, ciphertext.length);
            Cipher cipher = Cipher.getInstance(TRANSFORM);
            cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(TAG_LEN_BITS, iv));
            return new String(cipher.doFinal(ciphertext), StandardCharsets.UTF_8);
        } catch (Exception e) {
            throw new IllegalStateException("Password decryption failed — the encryption key may have changed", e);
        }
    }
}
