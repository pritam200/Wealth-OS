package com.marketai.statement.service;

import com.marketai.statement.domain.StatementFile;
import com.marketai.statement.domain.StatementFileData;
import com.marketai.statement.repo.StatementFileDataRepository;
import com.marketai.statement.repo.StatementFileRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.Optional;

/**
 * Where original bytes live: the database, one row per distinct (user, SHA-256). Bytes are written
 * exactly as received and never rewritten, so a locked PDF stays locked and the hash stays true.
 *
 * <p>Why the database and not a directory: the documents and the records extracted from them share
 * one backup and one restore, there is no file path to drift from its row, and per-user ownership is
 * enforced by the same queries as everything else. The cost is database size; the 16 MB upload cap
 * keeps any single row bounded. Moving to object storage later only means replacing this class.
 */
@Service
@RequiredArgsConstructor
public class StatementStore {

    private final StatementFileRepository files;
    private final StatementFileDataRepository data;

    /** An original read back from storage. */
    public record Stored(StatementFile file, byte[] bytes) {}

    /** Stores the bytes if this user does not already hold them; returns the existing file otherwise. */
    public StatementFile store(Long userId, byte[] bytes, String contentType) {
        String sha = StatementHasher.sha256(bytes);
        Optional<StatementFile> existing = files.findByUserIdAndSha256(userId, sha);
        if (existing.isPresent()) return existing.get();
        StatementFile file = files.saveAndFlush(StatementFile.builder()
            .userId(userId).sha256(sha).sizeBytes(bytes.length)
            .contentType(contentType == null || contentType.isBlank() ? "application/octet-stream" : contentType)
            .build());
        data.save(StatementFileData.builder().fileId(file.getId()).data(bytes).build());
        return file;
    }

    /** The user's own file, or empty — a file belonging to anyone else is indistinguishable from a missing one. */
    public Optional<Stored> read(Long userId, Long fileId) {
        return files.findByIdAndUserId(fileId, userId)
            .flatMap(f -> data.findById(f.getId()).map(d -> new Stored(f, d.getData())));
    }
}
