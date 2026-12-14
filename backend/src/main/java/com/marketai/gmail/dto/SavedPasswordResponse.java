package com.marketai.gmail.dto;

import com.marketai.gmail.entity.SavedPdfPassword;
import lombok.Builder;
import lombok.Data;

import java.time.LocalDateTime;

// Never includes the password itself, encrypted or otherwise — this is what the
// "Manage Saved Passwords" screen renders.
@Data
@Builder
public class SavedPasswordResponse {
    private Long id;
    private String providerKey;
    private String passwordHint;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
    private LocalDateTime lastUsedAt;
    /** False when the stored value cannot be decrypted with the key in use now (the key changed); it must be re-entered. */
    private Boolean readable;

    public static SavedPasswordResponse from(SavedPdfPassword p) {
        return from(p, null);
    }

    public static SavedPasswordResponse from(SavedPdfPassword p, Boolean readable) {
        return SavedPasswordResponse.builder()
                .readable(readable)
                .id(p.getId())
                .providerKey(p.getProviderKey())
                .passwordHint(p.getPasswordHint())
                .createdAt(p.getCreatedAt())
                .updatedAt(p.getUpdatedAt())
                .lastUsedAt(p.getLastUsedAt())
                .build();
    }
}
