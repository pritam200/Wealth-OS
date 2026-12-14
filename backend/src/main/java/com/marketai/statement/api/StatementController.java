package com.marketai.statement.api;

import com.marketai.auth.entity.User;
import com.marketai.statement.api.StatementDtos.*;
import com.marketai.statement.domain.ProcessingStatus;
import com.marketai.statement.domain.StatementType;
import com.marketai.statement.service.StatementBackfillService;
import com.marketai.statement.service.StatementProcessor;
import com.marketai.statement.service.StatementQueryService;
import com.marketai.statement.service.StatementUploadService;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;

/** Statement storage, viewing and document management. Every route is scoped to the signed-in user. */
@RestController
@RequestMapping("/api/statements")
@RequiredArgsConstructor
public class StatementController {

    private final StatementQueryService query;
    private final StatementProcessor processor;
    private final StatementUploadService uploads;
    private final StatementBackfillService backfill;

    @GetMapping
    public PageResponse<StatementSummary> list(@AuthenticationPrincipal User user,
            @RequestParam(required = false) String q,
            @RequestParam(required = false) StatementType type,
            @RequestParam(required = false) Integer year,
            @RequestParam(required = false) String institution,
            @RequestParam(required = false) String account,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(required = false) ProcessingStatus status,
            @RequestParam(required = false) String sort,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        return query.list(user.getId(), new StatementQueryService.Filter(q, type, year, institution, account, from, to, status, sort), page, size);
    }

    @GetMapping("/institutions")
    public Institutions institutions(@AuthenticationPrincipal User user) {
        return new Institutions(query.institutions(user.getId()));
    }

    @GetMapping("/{id}")
    public StatementDetail detail(@AuthenticationPrincipal User user, @PathVariable Long id) {
        query.refreshReconciliation(user.getId(), id);
        return query.detail(user.getId(), id);
    }

    /** The original, for inline preview in the browser. */
    @GetMapping("/{id}/file")
    public ResponseEntity<byte[]> file(@AuthenticationPrincipal User user, @PathVariable Long id) {
        return original(user, id, "inline");
    }

    /** The original, as a download. */
    @GetMapping("/{id}/download")
    public ResponseEntity<byte[]> download(@AuthenticationPrincipal User user, @PathVariable Long id) {
        return original(user, id, "attachment");
    }

    private ResponseEntity<byte[]> original(User user, Long id, String disposition) {
        StatementQueryService.Original o = query.original(user.getId(), id);
        return ResponseEntity.ok()
            .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.builder(disposition)
                .filename(o.filename(), StandardCharsets.UTF_8).build().toString())
            .header("X-Content-Type-Options", "nosniff")
            .contentType(MediaType.parseMediaType(o.contentType()))
            .contentLength(o.bytes().length)
            .cacheControl(CacheControl.noStore().cachePrivate())
            .body(o.bytes());
    }

    @GetMapping("/{id}/preview")
    public TablePreview preview(@AuthenticationPrincipal User user, @PathVariable Long id) {
        return query.preview(user.getId(), id);
    }

    @GetMapping("/{id}/transactions")
    public TransactionsPage transactions(@AuthenticationPrincipal User user, @PathVariable Long id,
                                         @RequestParam(defaultValue = "500") int limit) {
        return query.transactions(user.getId(), id, Math.max(1, Math.min(limit, 1000)));
    }

    @GetMapping("/{id}/failed-rows")
    public List<FailedRowDto> failedRows(@AuthenticationPrincipal User user, @PathVariable Long id) {
        return query.failedRows(user.getId(), id);
    }

    /** Re-runs the existing parser on the stored original. Rows already booked are counted, not booked again. */
    @PostMapping("/{id}/reprocess")
    public ReprocessResult reprocess(@AuthenticationPrincipal User user, @PathVariable Long id,
                                     @RequestBody(required = false) ReprocessRequest body) {
        var r = processor.process(user.getId(), id, body == null ? null : body.password(), body == null ? null : body.institution());
        query.refreshReconciliation(user.getId(), id);
        return new ReprocessResult(r.statementId(), r.status().name(), r.reconciliation().name(), r.extracted(), r.imported(),
            r.duplicates(), r.failed(), r.message());
    }

    @PostMapping(value = "/upload", consumes = "multipart/form-data")
    public UploadResult upload(@AuthenticationPrincipal User user,
                               @RequestParam("file") MultipartFile file,
                               @RequestParam(required = false) StatementType type,
                               @RequestParam(required = false) String institution,
                               @RequestParam(required = false) String accountLast4,
                               @RequestParam(required = false) String password) {
        try {
            return uploads.upload(user.getId(), file.getBytes(), file.getOriginalFilename(), type, institution, accountLast4, password);
        } catch (IOException e) {
            throw new ResponseStatusException(org.springframework.http.HttpStatus.BAD_REQUEST, "The file could not be read.");
        }
    }

    /** Stores the originals the app still has, and (optionally) re-fetches Gmail attachments. Idempotent. */
    @PostMapping("/backfill")
    public BackfillResult backfill(@AuthenticationPrincipal User user, @RequestParam(defaultValue = "false") boolean fromGmail) {
        return backfill.backfill(user.getId(), fromGmail);
    }
}
