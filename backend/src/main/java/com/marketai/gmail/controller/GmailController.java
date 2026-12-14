package com.marketai.gmail.controller;

import com.google.api.client.googleapis.auth.oauth2.GoogleTokenResponse;
import com.marketai.auth.entity.User;
import com.marketai.gmail.dto.GmailStatusResponse;
import com.marketai.gmail.dto.GmailSyncResult;
import com.marketai.gmail.dto.ReconciliationReportDto;
import com.marketai.gmail.entity.ExcludedSender;
import com.marketai.gmail.entity.GmailToken;
import com.marketai.gmail.dto.SavedPasswordResponse;
import com.marketai.gmail.entity.PendingPdf;
import com.marketai.gmail.entity.ProcessedEmail;
import com.marketai.gmail.repository.ExcludedSenderRepository;
import com.marketai.gmail.repository.GmailTokenRepository;
import com.marketai.gmail.repository.ProcessedEmailRepository;
import com.marketai.gmail.service.GmailClientService;
import com.marketai.gmail.service.GmailSyncService;
import com.marketai.gmail.service.PdfImportService;
import com.marketai.gmail.service.ReconciliationReportService;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.LocalDateTime;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

@RestController
@RequestMapping("/api/gmail")
@RequiredArgsConstructor
public class GmailController {

    private final GmailClientService gmailClientService;
    private final GmailSyncService gmailSyncService;
    private final GmailTokenRepository tokenRepo;
    private final ProcessedEmailRepository processedRepo;
    private final PdfImportService pdfImportService;
    private final ExcludedSenderRepository excludedSenderRepo;
    private final ReconciliationReportService reconciliationReportService;
    private final com.marketai.gmail.service.GmailResyncResetService resyncResetService;
    private final com.marketai.gmail.ledger.EmailManifestService manifestService;
    private final com.marketai.gmail.ledger.FinancialEventLedger eventLedger;
    private final com.marketai.gmail.service.FinancialSenderService financialSenderService;
    private final com.marketai.gmail.service.LearnedTemplateService learnedTemplateService;

    @Value("${gmail.frontend-url:http://localhost:5174}")
    private String frontendUrl;

    @GetMapping("/auth-url")
    public ResponseEntity<Map<String, String>> getAuthUrl(@AuthenticationPrincipal User user) {
        if (!gmailClientService.isConfigured()) {
            Map<String, String> err = new HashMap<>();
            err.put("error", "Gmail credentials not configured. Set GMAIL_CLIENT_ID and GMAIL_CLIENT_SECRET environment variables.");
            return ResponseEntity.badRequest().body(err);
        }
        try {
            String url = gmailClientService.getAuthorizationUrl(user.getId());
            Map<String, String> resp = new HashMap<>();
            resp.put("url", url);
            return ResponseEntity.ok(resp);
        } catch (Exception e) {
            Map<String, String> err = new HashMap<>();
            err.put("error", e.getMessage());
            return ResponseEntity.internalServerError().body(err);
        }
    }

    @GetMapping("/callback")
    public void callback(@RequestParam String code,
                         @RequestParam(required = false) String state,
                         HttpServletResponse response) throws IOException {
        try {
            Long userId = gmailClientService.verifyAndExtractUserId(state);
            if (userId == null) { response.sendRedirect(frontendUrl + "/#gmail-error"); return; }

            User user = new User();
            user.setId(userId);

            GoogleTokenResponse tokens = gmailClientService.exchangeCode(code);

            // Build Gmail service to get connected email
            String email = null;
            try {
                com.google.api.services.gmail.Gmail gmail = gmailClientService.buildGmailService(tokens.getAccessToken(), tokens.getRefreshToken());
                email = gmailClientService.getUserEmail(gmail);
            } catch (Exception ignored) {}

            GmailToken existing = tokenRepo.findByUserId(userId).orElse(null);
            if (existing != null) {
                existing.setAccessToken(tokens.getAccessToken());
                existing.setRefreshToken(tokens.getRefreshToken() != null ? tokens.getRefreshToken() : existing.getRefreshToken());
                existing.setExpiresAt(LocalDateTime.now().plusSeconds(tokens.getExpiresInSeconds() != null ? tokens.getExpiresInSeconds() : 3600));
                if (email != null) existing.setConnectedEmail(email);
                tokenRepo.save(existing);
            } else {
                GmailToken token = GmailToken.builder()
                        .user(user)
                        .accessToken(tokens.getAccessToken())
                        .refreshToken(tokens.getRefreshToken())
                        .expiresAt(LocalDateTime.now().plusSeconds(tokens.getExpiresInSeconds() != null ? tokens.getExpiresInSeconds() : 3600))
                        .connectedEmail(email)
                        .build();
                tokenRepo.save(token);
            }

            response.sendRedirect(frontendUrl + "/#gmail-connected");
        } catch (Exception e) {
            String msg = e.getMessage() != null ? e.getMessage() : "OAuth callback failed";
            String encoded = java.net.URLEncoder.encode(msg, java.nio.charset.StandardCharsets.UTF_8);
            response.sendRedirect(frontendUrl + "/#gmail-error?msg=" + encoded);
        }
    }

    @GetMapping("/status")
    public ResponseEntity<GmailStatusResponse> status(@AuthenticationPrincipal User user) {
        GmailToken token = tokenRepo.findByUserId(user.getId()).orElse(null);
        if (token == null) {
            return ResponseEntity.ok(GmailStatusResponse.builder().connected(false).build());
        }
        long imported = token.getImportedCount() != null ? token.getImportedCount() : 0;
        return ResponseEntity.ok(GmailStatusResponse.builder()
                .connected(true)
                .connectedEmail(token.getConnectedEmail())
                .lastSyncAt(token.getLastSyncAt())
                .importedCount(imported)
                .needsReconnect(gmailClientService.isRefreshTokenDead(token.getRefreshToken()))
                .build());
    }

    @PostMapping("/sync")
    public ResponseEntity<GmailSyncResult> triggerSync(@AuthenticationPrincipal User user) {
        if (!gmailClientService.isConfigured()) {
            return ResponseEntity.ok(GmailSyncResult.builder().imported(0).skipped(0).failed(0)
                    .summaries(Collections.singletonList("Gmail not configured"))
                    .logEntries(Collections.emptyList()).build());
        }
        GmailSyncResult result = gmailSyncService.syncForUser(user.getId());
        return ResponseEntity.ok(result);
    }

    // Lets a user self-diagnose sync issues: which parser matched each email (if any),
    // whether it imported/skipped/failed, and why — instead of transactions just silently
    // not appearing with no way to tell whether Gmail returned the email at all.
    @GetMapping("/history")
    public ResponseEntity<List<ProcessedEmail>> history(
            @AuthenticationPrincipal User user,
            @RequestParam(defaultValue = "100") int limit) {
        return ResponseEntity.ok(processedRepo.findByUserIdOrderByProcessedAtDesc(user.getId(), PageRequest.of(0, Math.min(limit, 500))));
    }

    // "Locked statements" — financial emails whose PDF attachment couldn't be read
    // automatically and where no saved password (see /saved-passwords) unlocked it yet.
    // On a successful manual unlock the password is encrypted and saved per sender domain,
    // so future statements from the same institution unlock automatically.
    @GetMapping("/pending-pdfs")
    public ResponseEntity<List<PendingPdf>> pendingPdfs(@AuthenticationPrincipal User user) {
        return ResponseEntity.ok(pdfImportService.list(user.getId()));
    }

    // Family members' statements found in the user's inbox: listed apart, never unlocked or imported.
    @GetMapping("/pending-pdfs/family")
    public ResponseEntity<List<PendingPdf>> familyPdfs(@AuthenticationPrincipal User user) {
        return ResponseEntity.ok(pdfImportService.listFamily(user.getId()));
    }

    @PostMapping("/pending-pdfs/{id}/unlock")
    public ResponseEntity<Map<String, Object>> unlockPdf(
            @AuthenticationPrincipal User user, @PathVariable Long id, @RequestBody Map<String, String> body) {
        // "savePassword" is the user's answer to "save this securely for future statements from
        // this provider?" — absent means the legacy save-on-success behaviour.
        Boolean savePassword = null;
        Object saveFlag = body.get("savePassword");
        if (saveFlag != null) savePassword = Boolean.parseBoolean(String.valueOf(saveFlag));

        PdfImportService.PdfUnlockResult result =
            pdfImportService.unlock(user.getId(), id, body.get("password"), savePassword);
        Map<String, Object> resp = new HashMap<>();
        resp.put("unlocked", result.unlocked);
        resp.put("message", result.message);
        return ResponseEntity.ok(resp);
    }

    @DeleteMapping("/pending-pdfs/{id}")
    public ResponseEntity<Void> dismissPdf(@AuthenticationPrincipal User user, @PathVariable Long id) {
        pdfImportService.dismiss(user.getId(), id);
        return ResponseEntity.noContent().build();
    }

    // Persistent, queryable reconciliation report — unlike GmailSyncResult.ReconciliationReport
    // (a one-shot snapshot only returned from the sync endpoints), this reads the full
    // ProcessedEmail + PendingPdf history for the user so it survives across page loads and
    // syncs, and every Imported/Failed/Unparsed row is traceable back to its source email or
    // attachment. See ReconciliationReportService for exactly how each bucket is computed and
    // why "Updated", "Duplicate" and "Reconciled" are reported as not-determinable rather than
    // guessed.
    @GetMapping("/reconciliation-report")
    public ResponseEntity<ReconciliationReportDto> reconciliationReport(@AuthenticationPrincipal User user) {
        return ResponseEntity.ok(reconciliationReportService.build(user.getId()));
    }

    /** Every financial event from email not yet accounted for, each with its reason. */
    @GetMapping("/events/unresolved")
    public ResponseEntity<com.marketai.gmail.ledger.EmailManifestService.UnresolvedView> unresolvedEvents(
            @AuthenticationPrincipal User user, @RequestParam(defaultValue = "300") int limit) {
        return ResponseEntity.ok(manifestService.unresolved(user.getId(), limit));
    }

    /** The import manifest of one email: its body and attachments, every event and where it ended up. */
    @GetMapping("/emails/{gmailMessageId}/manifest")
    public ResponseEntity<com.marketai.gmail.ledger.EmailManifestService.Manifest> emailManifest(
            @AuthenticationPrincipal User user, @PathVariable String gmailMessageId) {
        return ResponseEntity.ok(manifestService.get(user.getId(), gmailMessageId));
    }

    /** Marks an email-level problem (totals mismatch, conflict, unreadable attachment) as checked. */
    @PostMapping("/events/{id}/resolve")
    public ResponseEntity<com.marketai.gmail.ledger.EmailFinancialEvent> resolveEvent(
            @AuthenticationPrincipal User user, @PathVariable Long id, @RequestBody(required = false) Map<String, String> body) {
        var row = eventLedger.acknowledge(user.getId(), id, body != null ? body.get("note") : null);
        manifestService.get(user.getId(), row.getGmailMessageId());
        return ResponseEntity.ok(row);
    }

    @GetMapping("/contract-note-debug")
    public ResponseEntity<List<PendingPdf>> contractNoteDebug(@AuthenticationPrincipal User user) {
        return ResponseEntity.ok(pdfImportService.listAll(user.getId()));
    }

    @PostMapping("/reprocess-failed")
    public ResponseEntity<Map<String, Object>> reprocessFailed(@AuthenticationPrincipal User user) {
        pdfImportService.resetFailedPdfs(user.getId());
        int unlocked = pdfImportService.bulkAutoUnlock(user.getId());
        List<PendingPdf> all = pdfImportService.listAll(user.getId());
        Map<String, Object> result = new HashMap<>();
        result.put("totalPdfs", all.size());
        result.put("autoUnlocked", unlocked);
        result.put("pdfs", all);
        return ResponseEntity.ok(result);
    }

    @GetMapping("/debug-pdf/{id}")
    public ResponseEntity<Map<String, Object>> debugPdf(@AuthenticationPrincipal User user, @PathVariable Long id) {
        return ResponseEntity.ok(pdfImportService.debugPdf(user.getId(), id));
    }

    // Lets a user exclude emails that belong to someone else sharing the same inbox/broker
    // (e.g. a parent's account) from ever being auto-imported. Pattern is matched against
    // sender + subject + body, since one broker address often serves multiple accounts.
    // The senders a sync reads: the built-in banks, brokers and fund houses, plus the ones the
    // user added. Mail from anyone else is not fetched.
    @GetMapping("/financial-senders")
    public ResponseEntity<Map<String, Object>> listFinancialSenders(@AuthenticationPrincipal User user) {
        Map<String, Object> body = new HashMap<>();
        body.put("builtIn", com.marketai.document.classify.IssuerDomainRegistry.domains());
        body.put("added", financialSenderService.added(user.getId()));
        return ResponseEntity.ok(body);
    }

    @PostMapping("/financial-senders")
    public ResponseEntity<?> addFinancialSender(@AuthenticationPrincipal User user, @RequestBody Map<String, String> body) {
        try {
            return ResponseEntity.ok(financialSenderService.add(user.getId(), body.get("domain")));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("message", e.getMessage()));
        }
    }

    /** The alert wordings learned from the extractor's reads; each one saves a model call per alert. */
    @GetMapping("/learned-templates")
    public ResponseEntity<List<Map<String, Object>>> learnedTemplates(@AuthenticationPrincipal User user) {
        List<Map<String, Object>> out = new java.util.ArrayList<>();
        for (var t : learnedTemplateService.list(user.getId())) {
            Map<String, Object> m = new HashMap<>();
            m.put("id", t.getId());
            m.put("senderDomain", t.getSenderDomain());
            m.put("subjectShape", t.getSubjectShape());
            m.put("sample", t.getSample());
            m.put("timesUsed", t.getTimesUsed());
            m.put("lastUsedAt", t.getLastUsedAt());
            m.put("createdAt", t.getCreatedAt());
            out.add(m);
        }
        return ResponseEntity.ok(out);
    }

    @DeleteMapping("/learned-templates/{id}")
    public ResponseEntity<Void> forgetLearnedTemplate(@AuthenticationPrincipal User user, @PathVariable Long id) {
        return learnedTemplateService.forget(user.getId(), id)
            ? ResponseEntity.noContent().build() : ResponseEntity.notFound().build();
    }

    @DeleteMapping("/financial-senders/{id}")
    public ResponseEntity<Void> removeFinancialSender(@AuthenticationPrincipal User user, @PathVariable Long id) {
        return financialSenderService.remove(user.getId(), id)
            ? ResponseEntity.noContent().build() : ResponseEntity.notFound().build();
    }

    @GetMapping("/excluded-senders")
    public ResponseEntity<List<ExcludedSender>> listExcludedSenders(@AuthenticationPrincipal User user) {
        return ResponseEntity.ok(excludedSenderRepo.findByUserIdOrderByCreatedAtDesc(user.getId()));
    }

    @PostMapping("/excluded-senders")
    public ResponseEntity<ExcludedSender> addExcludedSender(
            @AuthenticationPrincipal User user, @RequestBody Map<String, String> body) {
        String pattern = body.get("pattern");
        if (pattern == null || pattern.trim().isEmpty()) {
            return ResponseEntity.badRequest().build();
        }
        ExcludedSender saved = excludedSenderRepo.save(ExcludedSender.builder()
                .userId(user.getId())
                .pattern(pattern.trim())
                .label(body.get("label"))
                .build());
        return ResponseEntity.ok(saved);
    }

    @DeleteMapping("/excluded-senders/{id}")
    public ResponseEntity<Void> removeExcludedSender(@AuthenticationPrincipal User user, @PathVariable Long id) {
        if (!excludedSenderRepo.existsByIdAndUserId(id, user.getId())) {
            return ResponseEntity.notFound().build();
        }
        excludedSenderRepo.deleteById(id);
        return ResponseEntity.noContent().build();
    }

    // "Manage Saved Passwords" — statement-unlock passwords saved (encrypted) after a
    // successful manual unlock, reused automatically for future statements from the same
    // sender domain. The password itself is never returned here.
    @GetMapping("/saved-passwords")
    public ResponseEntity<List<SavedPasswordResponse>> listSavedPasswords(@AuthenticationPrincipal User user) {
        return ResponseEntity.ok(pdfImportService.listSavedPasswords(user.getId()).stream()
                .map(sp -> SavedPasswordResponse.from(sp, pdfImportService.isSavedPasswordReadable(sp))).collect(Collectors.toList()));
    }

    @PutMapping("/saved-passwords/{id}")
    public ResponseEntity<Void> updateSavedPassword(
            @AuthenticationPrincipal User user, @PathVariable Long id, @RequestBody Map<String, String> body) {
        String password = body.get("password");
        if (password == null || password.trim().isEmpty()) return ResponseEntity.badRequest().build();
        pdfImportService.updateSavedPassword(user.getId(), id, password);
        pdfImportService.retryLockedInBackground(user.getId());
        return ResponseEntity.noContent().build();
    }

    @DeleteMapping("/saved-passwords/{id}")
    public ResponseEntity<Void> deleteSavedPassword(@AuthenticationPrincipal User user, @PathVariable Long id) {
        pdfImportService.deleteSavedPassword(user.getId(), id);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/resync")
    public ResponseEntity<GmailSyncResult> fullResync(@AuthenticationPrincipal User user) {
        if (!gmailClientService.isConfigured()) {
            return ResponseEntity.ok(GmailSyncResult.builder().imported(0).skipped(0).failed(0)
                    .summaries(Collections.singletonList("Gmail not configured"))
                    .logEntries(Collections.emptyList()).build());
        }
        // Re-reads every email from the last year. The reset runs only once the sync lock is
        // held, and keeps transaction fingerprints, so nothing already booked is booked again.
        Long userId = user.getId();
        return ResponseEntity.ok(gmailSyncService.syncForUser(userId, "365d",
            () -> resyncResetService.resetForFullResync(userId)));
    }

    /** Reads the credit card statements of the last ~2½ months, which the 14-day sync never reached. */
    @PostMapping("/backfill-card-statements")
    public ResponseEntity<GmailSyncResult> backfillCardStatements(@AuthenticationPrincipal User user) {
        if (!gmailClientService.isConfigured()) {
            return ResponseEntity.ok(GmailSyncResult.builder().imported(0).skipped(0).failed(0)
                    .summaries(Collections.singletonList("Gmail not configured"))
                    .logEntries(Collections.emptyList()).build());
        }
        return ResponseEntity.ok(gmailSyncService.backfillCardStatements(user.getId(), GmailSyncService.CARD_STATEMENT_WINDOW));
    }

    @PostMapping("/retry-failed")
    public ResponseEntity<GmailSyncResult> retryFailed(@AuthenticationPrincipal User user) {
        if (!gmailClientService.isConfigured()) {
            return ResponseEntity.ok(GmailSyncResult.builder().imported(0).skipped(0).failed(0)
                    .summaries(Collections.singletonList("Gmail not configured"))
                    .logEntries(Collections.emptyList()).build());
        }
        Long userId = user.getId();
        return ResponseEntity.ok(gmailSyncService.syncForUser(userId, "30d",
            () -> resyncResetService.resetForRetry(userId)));
    }

    @DeleteMapping("/disconnect")
    public ResponseEntity<Void> disconnect(@AuthenticationPrincipal User user) {
        tokenRepo.findByUserId(user.getId()).ifPresent(tokenRepo::delete);
        return ResponseEntity.noContent().build();
    }
}
