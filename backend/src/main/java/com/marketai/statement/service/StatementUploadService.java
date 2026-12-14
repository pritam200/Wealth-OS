package com.marketai.statement.service;

import com.marketai.statement.api.StatementDtos.*;
import com.marketai.statement.domain.*;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.Locale;

/**
 * Manual upload: store the original first (always — even a file nothing can read is worth keeping),
 * then read it with whatever the app can read it with. Uploading a file the user already holds adds
 * an arrival to the existing statement and says so; it is never silently ignored.
 */
@Service
@RequiredArgsConstructor
public class StatementUploadService {

    private final StatementRecorder recorder;
    private final StatementProcessor processor;
    private final StatementQueryService query;

    public UploadResult upload(Long userId, byte[] bytes, String filename, StatementType typeHint,
                               String institution, String accountLast4, String password) {
        if (bytes == null || bytes.length == 0) throw bad("The file is empty.");
        if (bytes.length > StatementRecorder.MAX_BYTES) throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE, "The file is too large (limit 16 MB).");
        StatementFormat format = StatementFormat.sniff(bytes, StatementFormat.fromFilename(filename));
        if (format == StatementFormat.OTHER) throw bad("Upload a PDF, CSV, XLS or XLSX file.");
        String name = filename == null ? null : filename.replaceAll("[\\r\\n\\\\/]", "_").trim();
        if (name != null && name.toLowerCase(Locale.ROOT).matches(".*\\.(exe|js|html?|svg|bat|sh)$")) throw bad("That file type is not accepted.");

        StatementRecorder.Request req = new StatementRecorder.Request(userId, bytes, name, StatementSourceKind.MANUAL_UPLOAD,
            null, null, null, Instant.now(), null, typeHint, institution == null || institution.isBlank() ? null : institution.trim(),
            accountLast4 == null || accountLast4.isBlank() ? null : accountLast4.trim(), null);
        StatementRecorder.Recorded rec = recorder.record(req);
        Statement st = rec.statement();

        boolean needsReading = rec.newStatement() || st.getProcessingStatus() == ProcessingStatus.RECEIVED
            || st.getProcessingStatus() == ProcessingStatus.LOCKED || st.getProcessingStatus() == ProcessingStatus.FAILED
            || (password != null && !password.isBlank());
        ReprocessResult processing = null;
        if (needsReading) {
            var r = processor.process(userId, st.getId(), password, institution);
            processing = new ReprocessResult(r.statementId(), r.status().name(), r.reconciliation().name(),
                r.extracted(), r.imported(), r.duplicates(), r.failed(), r.message());
        }
        query.refreshReconciliation(userId, st.getId());
        String message = rec.exactDuplicate()
            ? "This exact file is already stored (statement #" + st.getId() + "). It was recorded as another arrival, not stored twice."
            : "Statement stored.";
        return new UploadResult(query.detail(userId, st.getId()), rec.newStatement(), rec.exactDuplicate(), message, processing);
    }

    private static ResponseStatusException bad(String m) { return new ResponseStatusException(HttpStatus.BAD_REQUEST, m); }
}
