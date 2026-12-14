package com.marketai.gmail.service;

import com.google.api.services.gmail.Gmail;
import com.google.api.services.gmail.model.Message;
import com.marketai.auth.entity.User;
import com.marketai.auth.repository.UserRepository;
import com.marketai.gmail.entity.GmailToken;
import com.marketai.gmail.entity.PendingPdf;
import com.marketai.gmail.entity.SavedPdfPassword;
import com.marketai.gmail.repository.GmailTokenRepository;
import com.marketai.gmail.repository.PendingPdfRepository;
import com.marketai.gmail.repository.SavedPdfPasswordRepository;
import com.marketai.gmail.security.PasswordCipher;
import com.marketai.identity.service.FinancialIdentityService;
import com.marketai.identity.service.PasswordStrategy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Decrypts a password-protected PDF (broker contract note, margin/account statement) and
 * runs its extracted text through the same {@link EmailLLMParserService} extraction path that
 * normal email bodies go through.
 *
 * On a successful manual unlock, the password is encrypted (AES-GCM, see PasswordCipher)
 * and saved per sender-domain (providerKey) — future statements from the same institution
 * are unlocked automatically via {@link #tryAutoUnlock}, called right after a new PendingPdf
 * is queued in GmailSyncService. A saved password is only ever decrypted in-memory for a
 * single PDFBox.load() call; the plaintext is never logged or exposed via any endpoint.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class PdfImportService {

    /** A document read in full that has nothing to book; not retried. */
    public static final String NO_TRANSACTION = "NO_TRANSACTION";

    private static final List<String> PENDING_STATUSES = Arrays.asList("NEEDS_PASSWORD", "PASSWORD_FAILED");
    private static final List<String> RETRYABLE_STATUSES = Arrays.asList("NEEDS_PASSWORD", "PASSWORD_FAILED", "FAILED");
    /** States an exchange's trade alert can be left in by reads from before it was recognised. */
    private static final List<String> EXCHANGE_ALERT_SWEEP_STATUSES =
        Arrays.asList("NEEDS_PASSWORD", "PASSWORD_FAILED", "FAILED", "IN_REVIEW", "IMPORTED", "DUPLICATE_DOCUMENT");
    /** Of those, the ones still waiting to be read, which become read-with-nothing-to-book. */
    private static final List<String> EXCHANGE_ALERT_OPEN_STATUSES =
        Arrays.asList("NEEDS_PASSWORD", "PASSWORD_FAILED", "FAILED", "IN_REVIEW");

    /** Below this much text a PDF has no usable text layer (a scan). */
    static final int MIN_TEXT_CHARS = 40;

    // Brokers, exchanges, and RTAs in India that all use PAN (uppercase) as the standard
    // statement password. When a PAN password is saved for any one of these, it's reused
    // across all of them — the user only needs to enter their PAN once.
    private static final Set<String> PAN_PASSWORD_DOMAINS = new HashSet<>(Arrays.asList(
        "camsonline.com", "mstock.com", "nse.co.in", "kfintech.com",
        "nsdl.co.in", "nsdl.com", "cdslindia.com", "bseindia.com",
        "zerodha.com", "upstox.com", "angelbroking.com", "angelone.in", "groww.in",
        "icicidirect.com", "hdfcsec.com", "kotaksecurities.com", "sbisecurities.in",
        "indiainfoline.com", "5paisa.com", "sharekhan.com",
        "axisdirect.in", "motilaloswal.com", "sbimf.com", "hdfcfund.com",
        "iciciprumf.com", "utimf.com", "nipponindiamf.com", "dfrankfurt.com",
        "franklintempletonindia.com", "dspmf.com", "tatamf.com",
        "motilaloswal.com", "aboretummf.com", "bfranklintempletonind.com",
        // The domains these senders actually write from, per IssuerDomainRegistry.
        "camsonline.co.in", "cdslindia.co.in", "icicipruamc.com", "nipponindiaim.com", "axismf.com", "mfcentral.com"
    ));

    /** Whether statements from this sender (or a subdomain of one, "alerts.x.com") open with the PAN. */
    static boolean usesPanPassword(String providerKey) {
        if (providerKey == null) return false;
        String k = providerKey.toLowerCase(java.util.Locale.ROOT);
        for (String d : PAN_PASSWORD_DOMAINS) if (k.equals(d) || k.endsWith("." + d)) return true;
        return false;
    }

    private final PendingPdfRepository pendingPdfRepo;
    private final FinancialIdentityService financialIdentityService;
    private final SavedPdfPasswordRepository savedPasswordRepo;
    private final GmailTokenRepository tokenRepo;
    private final UserRepository userRepo;
    private final GmailClientService gmailClient;
    private final PasswordCipher passwordCipher;
    private final EmailLLMParserService emailLlmParserService;
    // Optional like the other late additions, so tests built on the constructor keep working.
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.marketai.cas.CasImportService casImport;
    private final com.marketai.document.ocr.ScanTranscriber scanTranscriber;
    private final com.marketai.gmail.ledger.EmailManifestService manifestService;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.marketai.sync.service.SyncLockService syncLockService;
    /** Keeps the original of every attachment this service downloads (see the statement package). */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.marketai.statement.service.StatementIntake statementIntake;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private ReviewReevaluationService reviewReevaluation;

    private void keepOriginal(Long userId, PendingPdf pdf, byte[] bytes) {
        if (statementIntake == null) return;
        statementIntake.keepGmailOriginal(userId, bytes, pdf.getFilename(), pdf.getGmailMessageId(),
            pdf.getSender(), pdf.getSubject(), pdf.getCreatedAt());
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.marketai.gmail.holder.LockedStatementHolderService holders;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.marketai.gmail.holder.FamilyTrackingPolicy familyTracking;

    /** A family member's statement the user has not chosen to track: never tried with a password, never imported. */
    boolean heldForFamily(Long userId, PendingPdf pdf) {
        boolean family = com.marketai.gmail.holder.LockedStatementHolderService.FAMILY_HELD.equals(pdf.getStatus())
            || com.marketai.gmail.holder.HolderRole.FAMILY.name().equals(pdf.getHolderRole());
        return family && (familyTracking == null || !familyTracking.isTracked(userId, pdf.getHolderKey()));
    }

    /** Family members' locked statements, listed apart from the user's own and never counted as locked. */
    public List<PendingPdf> listFamily(Long userId) {
        if (holders != null) holders.annotateLocked(userId, false);
        return pendingPdfRepo.findByUserIdAndStatusInOrderByCreatedAtDesc(userId,
            List.of(com.marketai.gmail.holder.LockedStatementHolderService.FAMILY_HELD));
    }

    public List<PendingPdf> list(Long userId) {
        // Whose each statement is and the rule its email states come from data already held (no Gmail
        // or model call); a family member's moves out of this list.
        if (holders != null) {
            try { holders.annotateLocked(userId, false); }
            catch (Exception e) { log.warn("Could not work out the holders of locked statements for user {}: {}", userId, e.getMessage()); }
        }
        List<PendingPdf> items = pendingPdfRepo.findByUserIdAndStatusInOrderByCreatedAtDesc(userId, PENDING_STATUSES);
        // Cheap fill-ins only. Re-reading each email from Gmail and asking the model for its
        // password format used to happen here, on every page load: ~150 statements meant minutes
        // per request on the local model, holding web threads and starving the sync of the model.
        // That now runs in bulkAutoUnlock, in the background.
        backfillHints(userId, items, false);
        // Auto-unlock is NOT done here — it's too slow for a synchronous GET (downloads
        // PDFs from Gmail, attempts decryption). It runs during sync and bulkAutoUnlock instead.
        return items;
    }

    private void retryAutoUnlock(Long userId, List<PendingPdf> items) {
        for (PendingPdf pdf : items) {
            if (!"NEEDS_PASSWORD".equals(pdf.getStatus()) && !"PASSWORD_FAILED".equals(pdf.getStatus())) continue;
            if (pdf.getProviderKey() == null) continue;
            try {
                tryAutoUnlock(userId, pdf);
            } catch (Exception e) {
                log.warn("Retry auto-unlock failed for pending {}: {}", pdf.getId(), e.getMessage());
            }
        }
    }

    /**
     * A read that did not finish — nearly always the model out of its daily quota — waits this
     * long before it is tried again. Retried on every 30-minute sync, a few dozen such PDFs used
     * the whole free quota themselves, so nothing else could be read.
     */
    static final java.time.Duration FAILED_RETRY_WAIT = java.time.Duration.ofHours(6);

    /** Whether a queued PDF should be tried again now. */
    public static boolean dueRetry(PendingPdf pdf) {
        if (!"FAILED".equals(pdf.getStatus()) || pdf.getUnlockedAt() == null) return true;
        return pdf.getUnlockedAt().isBefore(LocalDateTime.now().minus(FAILED_RETRY_WAIT));
    }

    public int bulkAutoUnlock(Long userId) {
        if (holders != null) {
            try { holders.annotateLocked(userId, true); }
            catch (Exception e) { log.warn("Could not work out the holders of locked statements for user {}: {}", userId, e.getMessage()); }
        }
        for (PendingPdf pdf : pendingPdfRepo.findByUserIdAndStatusInOrderByCreatedAtDesc(userId, EXCHANGE_ALERT_SWEEP_STATUSES)) {
            try {
                settleIfExchangeAlert(userId, pdf);
            } catch (Exception e) {
                log.warn("Could not settle exchange alert pending {}: {}", pdf.getId(), e.getMessage());
            }
        }
        List<PendingPdf> locked = new ArrayList<>(pendingPdfRepo.findByUserIdAndStatusInOrderByCreatedAtDesc(userId, RETRYABLE_STATUSES));
        locked.removeIf(p -> !dueRetry(p));
        // Scans set aside because no vision model was configured are read once one is. Scans the
        // model itself couldn't read are not re-sent on every sync.
        if (scanTranscriber.available()) {
            for (PendingPdf pdf : pendingPdfRepo.findByUserIdAndStatusInOrderByCreatedAtDesc(userId, List.of("NEEDS_OCR"))) {
                if (pdf.getResultSummary() != null && pdf.getResultSummary().contains("image-capable model")) locked.add(pdf);
            }
        }
        // A contract note the model read is read once more by its fixed parser. That used to happen
        // only when its email was fetched again, which never happens once the email is closed.
        // So is a statement whose lines a since-corrected sender check set aside unread.
        for (PendingPdf pdf : pendingPdfRepo.findByUserIdAndStatusInOrderByCreatedAtDesc(userId, List.of("IMPORTED", "IN_REVIEW"))) {
            if (dueRereadByRules(pdf) || ("IN_REVIEW".equals(pdf.getStatus())
                && emailLlmParserService.heldOnlyByStaleSenderCheck(userId, pdf.getGmailMessageId(), pdf.getFilename(), pdf.getSender()))
                || waitingOnAReaderFix(userId, pdf)) {
                locked.add(pdf);
            }
        }
        // Unlock oldest first so an earlier purchase contract note is booked before a later sale note.
        locked.sort(java.util.Comparator
            .comparing(PendingPdf::getCreatedAt, java.util.Comparator.nullsLast(java.util.Comparator.naturalOrder()))
            .thenComparing(PendingPdf::getId, java.util.Comparator.nullsLast(java.util.Comparator.naturalOrder())));
        // Statements with no known password format get one model read of their email, here in the
        // background rather than in the page request.
        // A statement whose email body already gave its rule needs no model read.
        backfillHints(userId, locked.stream().filter(p -> p.getPasswordRule() == null)
            .filter(p -> p.getPasswordHint() == null || "PASSWORD_FAILED".equals(p.getStatus())).toList(), true);
        int unlocked = 0;
        boolean keyStillBroken = locked.stream().anyMatch(p -> PdfLockFailure.isKeyProblem(p.getStatus(), p.getResultSummary()))
            && credentialsStillUnreadable(userId);
        for (PendingPdf pdf : locked) {
            if (pdf.getProviderKey() == null && !"NEEDS_OCR".equals(pdf.getStatus())) continue;
            // Nothing changed since the key problem was recorded, so downloading the PDF again would
            // only fail the same way. Once a password or PAN is saved under the key in use, it is retried.
            if (keyStillBroken && PdfLockFailure.isKeyProblem(pdf.getStatus(), pdf.getResultSummary())) continue;
            // A statement queued without a password format (the model missed it, or was down)
            // never had a derived password tried. Borrow the format another statement from the
            // same sender already established, so a full sync can open it.
            if (pdf.getPasswordHint() == null && pdf.getProviderKey() != null) {
                String hint = findKnownHint(userId, pdf.getProviderKey());
                if (hint != null) {
                    pdf.setPasswordHint(hint);
                    pendingPdfRepo.save(pdf);
                }
            }
            try {
                tryAutoUnlock(userId, pdf);
                PendingPdf refreshed = pendingPdfRepo.findById(pdf.getId()).orElse(pdf);
                if ("IMPORTED".equals(refreshed.getStatus())) unlocked++;
            } catch (Exception e) {
                log.warn("Bulk auto-unlock failed for pending {}: {}", pdf.getId(), e.getMessage());
            }
        }
        if (unlocked > 0) {
            log.info("Bulk auto-unlock: unlocked {} of {} locked statements for user {}", unlocked, locked.size(), userId);
            if (reviewReevaluation != null) {
                try {
                    userRepo.findById(userId).ifPresent(reviewReevaluation::retryHeld);
                } catch (Exception e) {
                    log.warn("Could not retry held review items after bulk unlock for user {}: {}", userId, e.getMessage());
                }
            }
        }
        return unlocked;
    }

    /** Locked documents given the wider password sweep by this process, so a sync does not repeat it. */
    private final java.util.Set<Long> sweptThisRun = java.util.concurrent.ConcurrentHashMap.newKeySet();
    static final int MAX_SWEEPS_PER_RUN = 12;

    /** Set by configuration (on by default in the running app); a document no targeted rule opens gets the wider sweep. */
    @org.springframework.beans.factory.annotation.Value("${app.pdf.wide-password-sweep:true}")
    private boolean wideSweep = false;

    /** Documents re-read this run because a question about them was waiting: each is read again once per start. */
    private final java.util.Set<Long> reviewRereadThisRun = java.util.concurrent.ConcurrentHashMap.newKeySet();
    static final int MAX_REVIEW_REREADS_PER_RUN = 20;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.marketai.ai.review.repository.EmailReviewItemRepository reviewItems;

    /**
     * A document (a contract note, a registrar's allotment advice, a statement) some of whose lines
     * wait in the review queue for something the reader could not settle at the time — a stock it
     * could not name, a fund it could not match, a figure it could not find. The reader has been
     * improved since, and an attachment is not fetched again with its email once that is closed, so
     * it is read again here, once per start. Items waiting on a person's decision (a possible
     * duplicate, a sale with no recorded purchase) are not a reason to read it again.
     */
    private boolean waitingOnAReaderFix(Long userId, PendingPdf pdf) {
        if (reviewItems == null || pdf.getGmailMessageId() == null || pdf.getId() == null) return false;
        if (reviewRereadThisRun.contains(pdf.getId()) || reviewRereadThisRun.size() >= MAX_REVIEW_REREADS_PER_RUN) return false;
        boolean waiting = reviewItems.findByUserIdAndGmailMessageIdAndStatus(userId, pdf.getGmailMessageId(),
                com.marketai.ai.review.entity.ReviewStatus.PENDING).stream()
            .anyMatch(i -> {
                var group = com.marketai.ai.review.entity.ReviewGroup.of(i.getReviewReason());
                return group == com.marketai.ai.review.entity.ReviewGroup.NEEDS_DETAILS
                    && i.getItemIndex() >= EmailLLMParserService.attachmentItemIndexBase(pdf.getFilename())
                    && i.getItemIndex() < EmailLLMParserService.attachmentItemIndexBase(pdf.getFilename()) + 1000;
            });
        if (waiting) reviewRereadThisRun.add(pdf.getId());
        return waiting;
    }

    // Once any statement from a provider has a known password-format hint (either from a
    // saved password's hint, or from another PendingPdf we already extracted it for), reuse
    // it instead of re-guessing from scratch for every new statement from that same sender.
    public String findKnownHint(Long userId, String providerKey) {
        if (providerKey == null) return null;
        String fromSaved = savedPasswordRepo.findByUserIdAndProviderKey(userId, providerKey)
            .map(SavedPdfPassword::getPasswordHint)
            .filter(h -> h != null)
            .orElse(null);
        if (fromSaved != null) return fromSaved;
        return pendingPdfRepo.findFirstByUserIdAndProviderKeyAndPasswordHintIsNotNull(userId, providerKey)
            .map(PendingPdf::getPasswordHint)
            .orElse(null);
    }

    // Rows queued before the password-hint/auto-reuse feature existed have no providerKey
    // or passwordHint (that email body text was never persisted). Recompute them lazily on
    // read instead of leaving old statements permanently stuck showing "format unknown" —
    // providerKey is free (derived from the stored sender), passwordHint needs one Gmail
    // API call per legacy row to re-read the body text.
    // Hints that were stored by earlier buggy extraction logic (e.g. "Folio number" or
    // "Customer ID" when the email actually says PAN). Instead of maintaining an ever-growing
    // list, the background pass re-extracts from the email body of statements that still have no
    // hint. Page loads (readEmails=false) only fill in what needs no Gmail or model call.

    private void backfillHints(Long userId, List<PendingPdf> items, boolean readEmails) {
        if (items.isEmpty()) return;
        GmailToken token = readEmails ? tokenRepo.findByUserId(userId).orElse(null) : null;
        Gmail gmail = null;
        if (token != null) {
            try { gmail = gmailClient.buildGmailService(token.getAccessToken(), token.getRefreshToken()); }
            catch (Exception e) { log.warn("Could not build Gmail client for hint backfill: {}", e.getMessage()); }
        }
        for (PendingPdf pdf : items) {
            boolean changed = false;
            if (pdf.getProviderKey() == null && pdf.getSender() != null) {
                pdf.setProviderKey(providerKeyOf(pdf.getSender()));
                changed = true;
            }
            // Always re-classify from the email body so an improved model/prompt automatically
            // corrects previously-wrong hints. The hint stored here is a PasswordStrategy enum
            // name (e.g. "PAN_UPPERCASE_PLUS_DOB_DDMMYYYY") — the model only ever names the
            // strategy, never a password.
            if (gmail != null) {
                try {
                    Message message = gmailClient.getMessage(gmail, pdf.getGmailMessageId());
                    String body = gmailClient.getBodyText(message);
                    EmailLLMParserService.Classification cls =
                        emailLlmParserService.classify(userId, pdf.getGmailMessageId(), pdf.getSender(), pdf.getSubject(), body);
                    String fresh = cls.passwordHintType() != null ? cls.passwordHintType().name() : null;
                    if (fresh != null && !fresh.equals(pdf.getPasswordHint())) {
                        pdf.setPasswordHint(fresh);
                        changed = true;
                        // Also fix the SavedPdfPassword hint if it was wrong
                        if (pdf.getProviderKey() != null) {
                            savedPasswordRepo.findByUserIdAndProviderKey(userId, pdf.getProviderKey())
                                .filter(sp -> sp.getPasswordHint() == null || !fresh.equals(sp.getPasswordHint()))
                                .ifPresent(sp -> { sp.setPasswordHint(fresh); savedPasswordRepo.save(sp); });
                        }
                    }
                } catch (Exception e) {
                    log.debug("Hint backfill failed for pending {}: {}", pdf.getId(), e.getMessage());
                }
            }
            // Fallback: if we couldn't reach Gmail, at least try known defaults
            if (pdf.getPasswordHint() == null && pdf.getProviderKey() != null) {
                String known = findKnownHint(userId, pdf.getProviderKey());
                if (known != null) { pdf.setPasswordHint(known); changed = true; }
            }
            if (changed) pendingPdfRepo.save(pdf);
        }
    }

    private static String providerKeyOf(String from) {
        if (from == null) return null;
        int at = from.lastIndexOf('@');
        if (at < 0) return null;
        String domain = from.substring(at + 1).replaceAll("[>\\s]", "").toLowerCase();
        return domain.isEmpty() ? null : domain;
    }

    @Transactional
    public void dismiss(Long userId, Long pendingId) {
        PendingPdf pdf = pendingPdfRepo.findByIdAndUserId(pendingId, userId)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Not found"));
        pdf.setStatus("DISMISSED");
        pendingPdfRepo.save(pdf);
        refreshManifest(userId, pdf.getGmailMessageId());
    }

    /** An exchange's "trades executed" alert, recognised from its sender and subject without opening it. */
    static boolean isExchangeAlert(PendingPdf pdf) {
        return EmailLLMParserService.isExchangeTradeAlert(senderDomainOf(pdf.getSender()), pdf.getSubject());
    }

    /**
     * An exchange's trade alert repeats the contract note and is never booked, so it is not
     * unlocked: one still waiting is recorded as read with nothing to book, and the questions an
     * earlier read of it left are cleared. One already booked or a duplicate keeps its state.
     */
    boolean settleIfExchangeAlert(Long userId, PendingPdf pdf) {
        if (!isExchangeAlert(pdf)) return false;
        int cleared = emailLlmParserService.settleExchangeAlertAttachment(userId, pdf.getGmailMessageId(), pdf.getFilename());
        if (EXCHANGE_ALERT_OPEN_STATUSES.contains(pdf.getStatus())) {
            pdf.setStatus(NO_TRANSACTION);
            pdf.setReadBy("rules");
            pdf.setResultSummary(truncate(EmailLLMParserService.EXCHANGE_ALERT_REASON));
            pendingPdfRepo.save(pdf);
        }
        if (cleared > 0) refreshManifest(userId, pdf.getGmailMessageId());
        return true;
    }

    // Not @Transactional: downloads, calls the LLM and imports; a transaction held open across that
    // can lose its connection and roll back booked work. Each repository call commits itself.
    public void tryAutoUnlock(Long userId, PendingPdf pdf) {
        // Before anything is downloaded: an unencrypted family statement would otherwise be read and booked.
        if (heldForFamily(userId, pdf)) return;
        if (settleIfExchangeAlert(userId, pdf)) return;
        // 0. Many statements and contract notes are not encrypted at all. They used to sit in
        // PASSWORD_FAILED whenever no saved password or hint existed, because opening without
        // a password was never tried.
        if (tryWithoutPassword(userId, pdf)) return;
        if (pdf.getProviderKey() == null) {
            pdf.setStatus("PASSWORD_FAILED");
            pdf.setResultSummary("This PDF is password-protected and its sender couldn't be identified, "
                + "so no saved password applies — enter the password to unlock it.");
            pendingPdfRepo.save(pdf);
            return;
        }

        // The email stated its rule: only what that rule allows is tried.
        com.marketai.identity.service.StatementPasswordRule rule =
            com.marketai.identity.service.StatementPasswordRule.parse(pdf.getPasswordRule());
        if (rule != null) {
            tryRuleUnlock(userId, pdf, rule);
            return;
        }

        // 1. Try exact-match: saved password for this specific sender domain AND document
        // type — a password learned from a card statement must not be assumed to work on a
        // bank statement from the same institution, and vice versa.
        SavedPdfPassword saved = savedFor(userId, pdf.getProviderKey(), pdf.getDocumentType(), pdf.getHolderKey())
            .or(() -> pdf.getHolderKey() == null ? java.util.Optional.empty()
                : savedPasswordRepo.findByUserIdAndProviderKeyAndDocumentType(userId, pdf.getProviderKey(), pdf.getDocumentType()))
            .orElse(null);

        // 2. Cross-provider PAN sharing: try ALL saved PAN-domain passwords (multi-PAN households)
        List<SavedPdfPassword> panCandidates = new ArrayList<>();
        if (saved == null && usesPanPassword(pdf.getProviderKey())) {
            List<SavedPdfPassword> allPasswords = savedPasswordRepo.findByUserIdOrderByUpdatedAtDescCreatedAtDesc(userId);
            for (SavedPdfPassword sp : allPasswords) {
                if (usesPanPassword(sp.getProviderKey()) && appliesToHolder(sp, pdf)) {
                    panCandidates.add(sp);
                }
            }
            if (!panCandidates.isEmpty()) {
                saved = panCandidates.get(0);
                log.info("Cross-provider PAN password: trying {} candidate(s) for {}", panCandidates.size(), pdf.getProviderKey());
            }
        }

        // 3. Hint-based sharing: if the password hint for this PDF matches a saved password's hint
        if (saved == null && pdf.getPasswordHint() != null && pdf.getPasswordHint().toLowerCase().contains("pan")) {
            List<SavedPdfPassword> allPasswords = savedPasswordRepo.findByUserIdOrderByUpdatedAtDescCreatedAtDesc(userId);
            for (SavedPdfPassword sp : allPasswords) {
                // Only the SAME format may be borrowed. A bare "contains pan" test lent a plain-PAN
                // password to statements that use PAN-first-4 + date of birth, or name + DDMM,
                // so every one of them failed once per sweep for nothing.
                if (sp.getPasswordHint() != null && sp.getPasswordHint().trim().equalsIgnoreCase(pdf.getPasswordHint().trim())
                        && appliesToHolder(sp, pdf)) {
                    saved = sp;
                    log.info("Hint-based password sharing: using {} password (hint: {}) for {}", sp.getProviderKey(), sp.getPasswordHint(), pdf.getProviderKey());
                    break;
                }
            }
        }

        GmailToken token = tokenRepo.findByUserId(userId).orElse(null);
        User user = userRepo.findById(userId).orElse(null);
        if (token == null || user == null) return;

        List<SavedPdfPassword> toTry = new ArrayList<>();
        if (saved != null) {
            toTry.add(saved);
            for (SavedPdfPassword pc : panCandidates) {
                if (!pc.getId().equals(saved.getId())) toTry.add(pc);
            }
        }
        // The same institution's other saved passwords. The exact (sender, kind) lookup above
        // missed whenever a statement's kind was read differently than when its password was saved
        // (a subject worded another way left it unclassified), or its sender moved to a new domain
        // (hdfcbank.net -> hdfcbank.bank.in): the saved password was then never even tried. These
        // are only credentials the user saved for this institution, tried after the exact match.
        for (SavedPdfPassword sibling : sameInstitutionPasswords(userId, pdf)) {
            if (toTry.stream().noneMatch(t -> java.util.Objects.equals(t.getId(), sibling.getId()))) toTry.add(sibling);
        }

        // A password derived from the user's own PAN/date of birth, using the ONE strategy the
        // LLM classification step identified for this email (see EmailLLMParserService#classify)
        // — never a guessed or brute-forced set. pdf.getPasswordHint() stores that strategy's
        // enum name, written when the PDF was queued (GmailSyncService) and refreshed by
        // backfillHints(). A hint that doesn't parse to a known strategy (legacy free-text hint,
        // or a hint the model couldn't map — see EmailLLMParserService#mapPasswordHint) yields no
        // derived candidate at all, which is the fail-safe behaviour: no password guess.
        //
        // This is what the method previously lacked entirely: it returned early whenever no
        // saved password existed, so a first-time user — who by definition has saved nothing —
        // could never auto-unlock a single statement, even though the email said in plain words
        // that the password was their PAN. Every locked document required manual entry once,
        // per provider, forever.
        PasswordStrategy strategy = parseStrategy(pdf.getPasswordHint());
        String derivedPassword = strategy == null ? null
            : financialIdentityService.derivePassword(userId, strategy).orElse(null);
        List<PasswordStrategy> derivedStrategies = new ArrayList<>(
            com.marketai.identity.service.BrokerPdfPasswordCandidates.forContractNote(
                pdf.getProviderKey(), pdf.getSubject(), pdf.getDocumentType()));
        if (strategy != null && !derivedStrategies.contains(strategy)) derivedStrategies.add(strategy);
        for (PasswordStrategy s : com.marketai.identity.service.IssuerPasswordRules.forDomain(pdf.getProviderKey())) {
            if (!derivedStrategies.contains(s)) derivedStrategies.add(s);
        }

        try {
            Gmail gmail = gmailClient.buildGmailService(token.getAccessToken(), token.getRefreshToken());
            int unreadable = 0;
            for (SavedPdfPassword candidate : toTry) {
                String password;
                try { password = passwordCipher.decrypt(candidate.getEncryptedPassword()); }
                catch (Exception e) {
                    // Never delete: a missing or changed PDF_PASSWORD_ENC_KEY would otherwise wipe every
                    // saved password. Skip it; it becomes readable again once the key is restored.
                    unreadable++;
                    log.warn("Cannot decrypt saved password for provider {} (encryption key changed?) — keeping it: {}", candidate.getProviderKey(), e.getMessage());
                    continue;
                }

                PdfUnlockResult result = attemptUnlock(userId, pdf, user, gmail, password, true);
                if (result.unlocked) {
                    candidate.setLastUsedAt(LocalDateTime.now());
                    savedPasswordRepo.save(candidate);
                    if (!candidate.getProviderKey().equals(pdf.getProviderKey())) {
                        SavedPdfPassword providerCopy = savedFor(userId, pdf.getProviderKey(), pdf.getDocumentType(), pdf.getHolderKey())
                            .orElse(null);
                        if (providerCopy == null) {
                            savedPasswordRepo.save(SavedPdfPassword.builder()
                                .userId(userId).providerKey(pdf.getProviderKey())
                                .documentType(pdf.getDocumentType()).holderKey(pdf.getHolderKey())
                                .encryptedPassword(candidate.getEncryptedPassword())
                                .passwordHint(pdf.getPasswordHint() != null ? pdf.getPasswordHint() : candidate.getPasswordHint())
                                .lastUsedAt(LocalDateTime.now())
                                .build());
                        }
                    }
                    String source = candidate.getProviderKey().equals(pdf.getProviderKey())
                        ? "saved password" : "PAN password (shared from " + candidate.getProviderKey() + ")";
                    pdf.setResultSummary(truncate("Auto-unlocked using " + source + " — " +
                        (pdf.getResultSummary() != null ? pdf.getResultSummary() : "")));
                    pendingPdfRepo.save(pdf);
                    return;
                }
            }
            // Saved credentials exhausted (or none existed) — try the derived candidates: the format
            // the email named, then the issuer's own published rule.
            java.util.Set<String> triedDerived = new java.util.HashSet<>();
            for (PasswordStrategy s : derivedStrategies) {
                String pw = s == strategy ? derivedPassword : financialIdentityService.derivePassword(userId, s).orElse(null);
                if (pw == null || !triedDerived.add(pw)) continue;
                PdfUnlockResult result = attemptUnlock(userId, pdf, user, gmail, pw, true);
                if (result.unlocked) {
                    financialIdentityService.recordSuccessfulUse(userId);

                    // Persist the working credential so the next statement from this provider
                    // opens without re-deriving; a stale saved one is replaced. Stored encrypted;
                    // the plaintext never leaves this method.
                    SavedPdfPassword existing = savedFor(userId, pdf.getProviderKey(), pdf.getDocumentType(), pdf.getHolderKey()).orElse(null);
                    if (existing == null) {
                        savedPasswordRepo.save(SavedPdfPassword.builder()
                            .userId(userId).providerKey(pdf.getProviderKey())
                            .documentType(pdf.getDocumentType()).holderKey(pdf.getHolderKey())
                            .encryptedPassword(passwordCipher.encrypt(pw))
                            .passwordHint(s.describe())
                            .lastUsedAt(LocalDateTime.now())
                            .build());
                    } else {
                        existing.setEncryptedPassword(passwordCipher.encrypt(pw));
                        existing.setPasswordHint(s.describe());
                        existing.setLastUsedAt(LocalDateTime.now());
                        savedPasswordRepo.save(existing);
                    }

                    // Records the strategy that worked, never the password itself.
                    pdf.setResultSummary(truncate("Auto-unlocked using " + s.describe()
                        + " — " + (pdf.getResultSummary() != null ? pdf.getResultSummary() : "")));
                    pendingPdfRepo.save(pdf);
                    log.info("Auto-unlocked pending PDF {} for user {} via strategy {}",
                        pdf.getId(), userId, s);
                    return;
                }
            }

            // Last resort, once per document per start: every password saved for any sender, then every format the
            // app can derive from the stored identity. A closed, finite set — no invented guesses.
            if (wideSweep && sweptThisRun.size() < MAX_SWEEPS_PER_RUN && sweptThisRun.add(pdf.getId())) {
                java.util.Set<String> tried = new java.util.HashSet<>(triedDerived);
                for (SavedPdfPassword candidate : toTry) {
                    try { tried.add(passwordCipher.decrypt(candidate.getEncryptedPassword())); } catch (Exception ignored) { /* unreadable */ }
                }
                List<String[]> sweep = new ArrayList<>();
                for (SavedPdfPassword sp : savedPasswordRepo.findByUserIdOrderByUpdatedAtDescCreatedAtDesc(userId)) {
                    if (!appliesToHolder(sp, pdf)) continue;
                    try {
                        String pw = passwordCipher.decrypt(sp.getEncryptedPassword());
                        if (tried.add(pw)) sweep.add(new String[]{pw, "a saved password from " + sp.getProviderKey()});
                    } catch (Exception ignored) { /* unreadable: kept, not tried */ }
                }
                for (PasswordStrategy s : PasswordStrategy.values()) {
                    if (s == PasswordStrategy.CUSTOM_SAVED) continue;
                    String pw = financialIdentityService.derivePassword(userId, s).orElse(null);
                    if (pw != null && tried.add(pw)) sweep.add(new String[]{pw, s.describe()});
                }
                for (String[] candidate : sweep) {
                    PdfUnlockResult result = attemptUnlock(userId, pdf, user, gmail, candidate[0], true);
                    if (!result.unlocked) continue;
                    SavedPdfPassword existing = savedFor(userId, pdf.getProviderKey(), pdf.getDocumentType(), pdf.getHolderKey()).orElse(null);
                    String encrypted = passwordCipher.encrypt(candidate[0]);
                    if (existing == null) {
                        savedPasswordRepo.save(SavedPdfPassword.builder().userId(userId).providerKey(pdf.getProviderKey())
                            .documentType(pdf.getDocumentType()).holderKey(pdf.getHolderKey()).encryptedPassword(encrypted).passwordHint(candidate[1])
                            .lastUsedAt(LocalDateTime.now()).build());
                    } else {
                        existing.setEncryptedPassword(encrypted);
                        existing.setPasswordHint(candidate[1]);
                        existing.setLastUsedAt(LocalDateTime.now());
                        savedPasswordRepo.save(existing);
                    }
                    pdf.setResultSummary(truncate("Auto-unlocked by the wider password sweep (" + candidate[1] + ") — "
                        + (pdf.getResultSummary() != null ? pdf.getResultSummary() : "")));
                    pendingPdfRepo.save(pdf);
                    log.info("Pending PDF {} for user {} unlocked by the wider password sweep", pdf.getId(), userId);
                    return;
                }
            }

            // Nothing worked. The message states what is missing and what would fix it, and
            // never mentions a value.
            pdf.setStatus("PASSWORD_FAILED");
            boolean savedUnreadable = !toTry.isEmpty() && unreadable == toTry.size();
            PasswordStrategy explained = strategy != null || derivedStrategies.isEmpty() ? strategy : derivedStrategies.get(0);
            boolean keyProblem = triedDerived.isEmpty()
                && (savedUnreadable || identityUnreadable(userId, explained));
            boolean triedReadable = unreadable < toTry.size();
            pdf.setResultSummary(truncate(explainFailure(userId, explained, keyProblem, triedReadable)));
            pendingPdfRepo.save(pdf);
        } catch (Exception e) {
            log.warn("Auto-unlock attempt failed for pending {}: {}", pdf.getId(), e.getMessage());
            // Kept on the statement, so the failure is visible where the statement is listed
            // rather than only in the server log. It stays retryable.
            try {
                pdf.setResultSummary(truncate("Automatic unlock failed: " + e.getMessage() + " — it will be retried."));
                pendingPdfRepo.save(pdf);
            } catch (Exception saveFailure) {
                log.warn("Could not record the unlock failure on pending {}: {}", pdf.getId(), saveFailure.getMessage());
            }
        }
    }

    /** The password saved for this holder's statements of this kind from this sender (the legacy sender-wide one when no holder is known). */
    private java.util.Optional<SavedPdfPassword> savedFor(Long userId, String providerKey, String documentType, String holderKey) {
        return holderKey == null
            ? savedPasswordRepo.findByUserIdAndProviderKeyAndDocumentType(userId, providerKey, documentType)
            : savedPasswordRepo.findForHolder(userId, providerKey, documentType, holderKey);
    }

    /** A password saved for one holder never applies to another's statement; one saved before holders were known applies to any. */
    static boolean appliesToHolder(SavedPdfPassword sp, PendingPdf pdf) {
        return sp.getHolderKey() == null || sp.getHolderKey().equals(pdf.getHolderKey());
    }

    /**
     * A statement whose email states its password rule. Tried, once per change of the data behind them:
     * passwords saved for this sender and this holder under the same rule, then — for the user's own
     * statement only — the password the rule gives from what the app holds exactly (the PAN, the name and
     * date of birth, an account number stored in full). Nothing wider: no other sender's passwords, no
     * sweep of formats. When nothing can be tried, the statement waits for the password with the rule
     * shown, worded for its holder.
     */
    private void tryRuleUnlock(Long userId, PendingPdf pdf, com.marketai.identity.service.StatementPasswordRule rule) {
        GmailToken token = tokenRepo.findByUserId(userId).orElse(null);
        User user = userRepo.findById(userId).orElse(null);
        if (token == null || user == null) return;
        com.marketai.identity.service.StatementPasswordRule alt =
            com.marketai.identity.service.StatementPasswordRule.parse(pdf.getPasswordRuleAlt());
        boolean self = com.marketai.gmail.holder.HolderRole.SELF.name().equals(pdf.getHolderRole());
        LocalDateTime since = pdf.getRuleAttemptedAt();

        List<SavedPdfPassword> saved = new ArrayList<>();
        for (SavedPdfPassword sp : sameInstitutionPasswords(userId, pdf)) {
            boolean sameRule = rule.sameRuleAs(sp.getPasswordHint()) || (alt != null && alt.sameRuleAs(sp.getPasswordHint()));
            boolean sameHolder = pdf.getHolderKey() != null && pdf.getHolderKey().equals(sp.getHolderKey());
            boolean usable = sameHolder ? (sp.getPasswordHint() == null || sameRule)
                : sp.getHolderKey() == null && sameRule && rule != com.marketai.identity.service.StatementPasswordRule.MAILBACK_CUSTOM;
            if (!usable) continue;
            LocalDateTime changed = sp.getUpdatedAt() != null ? sp.getUpdatedAt() : sp.getCreatedAt();
            if (since != null && changed != null && !changed.isAfter(since)) continue;
            saved.add(sp);
        }
        List<Object[]> derived = new ArrayList<>();
        boolean identityChanged = since == null || financialIdentityService.updatedAt(userId).map(u -> u.isAfter(since)).orElse(false);
        if (self && identityChanged) {
            for (var r : alt == null ? List.of(rule) : List.of(rule, alt)) {
                String pw = derivePassword(userId, pdf, r);
                if (pw != null && derived.stream().noneMatch(d -> d[0].equals(pw))) derived.add(new Object[]{pw, r});
            }
        }

        String hint = pdf.getPasswordRuleHint();
        if (saved.isEmpty() && derived.isEmpty()) {
            if (since == null) pdf.setStatus("NEEDS_PASSWORD");
            pdf.setResultSummary(truncate(explainRule(userId, pdf, rule, hint, self, since != null)));
            pendingPdfRepo.save(pdf);
            return;
        }
        try {
            Gmail gmail = gmailClient.buildGmailService(token.getAccessToken(), token.getRefreshToken());
            for (SavedPdfPassword candidate : saved) {
                String password;
                try { password = passwordCipher.decrypt(candidate.getEncryptedPassword()); }
                catch (Exception e) { continue; }
                if (attemptUnlock(userId, pdf, user, gmail, password, true).unlocked) {
                    candidate.setLastUsedAt(LocalDateTime.now());
                    savedPasswordRepo.save(candidate);
                    rememberForHolder(userId, pdf, candidate.getEncryptedPassword(), rule);
                    pdf.setResultSummary(truncate("Auto-unlocked using the password saved for this sender and holder — "
                        + (pdf.getResultSummary() != null ? pdf.getResultSummary() : "")));
                    pendingPdfRepo.save(pdf);
                    return;
                }
            }
            for (Object[] d : derived) {
                if (attemptUnlock(userId, pdf, user, gmail, (String) d[0], true).unlocked) {
                    financialIdentityService.recordSuccessfulUse(userId);
                    rememberForHolder(userId, pdf, passwordCipher.encrypt((String) d[0]), (com.marketai.identity.service.StatementPasswordRule) d[1]);
                    pdf.setResultSummary(truncate("Auto-unlocked using the rule its email states (" + hint + ") — "
                        + (pdf.getResultSummary() != null ? pdf.getResultSummary() : "")));
                    pendingPdfRepo.save(pdf);
                    log.info("Auto-unlocked pending PDF {} for user {} via its email's rule {}", pdf.getId(), userId, d[1]);
                    return;
                }
            }
            pdf.setStatus("PASSWORD_FAILED");
            pdf.setRuleAttemptedAt(LocalDateTime.now());
            pdf.setResultSummary(truncate("Statement locked — the password its email describes (" + hint + ") did not open it with "
                + "the details on file. Check them, or enter the password once to save it for this sender and holder."));
            pendingPdfRepo.save(pdf);
        } catch (Exception e) {
            log.warn("Auto-unlock attempt failed for pending {}: {}", pdf.getId(), e.getMessage());
        }
    }

    /** The password a rule gives for the user's own statement from what the app holds exactly; null when it holds nothing that gives it. */
    private String derivePassword(Long userId, PendingPdf pdf, com.marketai.identity.service.StatementPasswordRule rule) {
        PasswordStrategy s = rule.identityStrategy();
        if (s != null) return financialIdentityService.derivePassword(userId, s).orElse(null);
        if (holders == null) return null;
        return switch (rule) {
            case ACCOUNT_FIRST6 -> holders.fullNumberEnding(userId, pdf.getHolderAccountTail())
                .map(n -> n.length() > 6 ? n.substring(0, 6) : n).orElse(null);
            case FOLIO_NUMBER -> holders.fullNumberEnding(userId, pdf.getHolderAccountTail()).orElse(null);
            default -> null;
        };
    }

    private void rememberForHolder(Long userId, PendingPdf pdf, String encrypted, com.marketai.identity.service.StatementPasswordRule rule) {
        if (pdf.getProviderKey() == null) return;
        SavedPdfPassword row = savedFor(userId, pdf.getProviderKey(), pdf.getDocumentType(), pdf.getHolderKey())
            .orElseGet(() -> SavedPdfPassword.builder().userId(userId).providerKey(pdf.getProviderKey())
                .documentType(pdf.getDocumentType()).holderKey(pdf.getHolderKey()).build());
        row.setEncryptedPassword(encrypted);
        row.setPasswordHint(rule.name());
        row.setUpdatedAt(LocalDateTime.now());
        row.setLastUsedAt(LocalDateTime.now());
        savedPasswordRepo.save(row);
    }

    /** Why a statement with a stated rule is still locked — names the rule, never a value. */
    private String explainRule(Long userId, PendingPdf pdf, com.marketai.identity.service.StatementPasswordRule rule, String hint,
                               boolean self, boolean alreadyTried) {
        String lead = PdfLockFailure.RULE_PREFIX + hint + ". ";
        if (alreadyTried) return lead + "It was tried with the details on file and did not open; enter the password once.";
        if (!self) return lead + "Not tried automatically: the email does not show this is your statement. Enter the password once.";
        return lead + switch (rule) {
            case PAN_UPPER -> financialIdentityService.hasPan(userId) ? "Your PAN could not be read; enter it once."
                : "Your PAN is not saved yet — add it under Financial Identity, or enter the password once.";
            case NAME4_DDMM -> "Your name or date of birth is not saved — add them, or enter the password once.";
            case ACCOUNT_FIRST6 -> "Only the last digits of that account are stored, so the app cannot work it out — enter it once.";
            case FOLIO_NUMBER -> "The full folio number is not stored, so the app cannot work it out — enter it once.";
            case NAME4_CUSTOMERID9 -> "The customer ID is not stored, so the app cannot work it out — enter it once.";
            case MAILBACK_CUSTOM -> "Only you know it — enter it once.";
        } + " It is saved for this sender and holder only.";
    }

    /** True when neither a saved password nor the stored PAN/date of birth can be read with the key in use. */
    private boolean credentialsStillUnreadable(Long userId) {
        boolean savedReadable = savedPasswordRepo.findByUserIdOrderByUpdatedAtDescCreatedAtDesc(userId).stream()
            .anyMatch(sp -> passwordCipher.canDecrypt(sp.getEncryptedPassword()));
        boolean identityReadable = financialIdentityService.canDeriveAnyPassword(userId)
            && !financialIdentityService.hasUnreadableValue(userId);
        return !savedReadable && !identityReadable;
    }

    /** Whether the derived password could not be made because the stored PAN or date of birth cannot be decrypted. */
    private boolean identityUnreadable(Long userId, PasswordStrategy strategy) {
        return strategy != null && (strategy.needsPan() || strategy.needsDob())
            && financialIdentityService.hasUnreadableValue(userId);
    }

    /**
     * The user's other saved passwords for this statement's institution: same sender domain with
     * another document kind, or another domain of the same issuer (or a parent/sub domain of it).
     */
    List<SavedPdfPassword> sameInstitutionPasswords(Long userId, PendingPdf pdf) {
        String provider = pdf.getProviderKey();
        if (provider == null) return List.of();
        String issuer = com.marketai.document.classify.IssuerDomainRegistry.issuerFor(provider).orElse(null);
        List<SavedPdfPassword> out = new ArrayList<>();
        for (SavedPdfPassword sp : savedPasswordRepo.findByUserIdOrderByUpdatedAtDescCreatedAtDesc(userId)) {
            String k = sp.getProviderKey();
            if (k == null || !appliesToHolder(sp, pdf)) continue;
            boolean sameDomain = k.equalsIgnoreCase(provider) || k.endsWith("." + provider) || provider.endsWith("." + k);
            boolean sameIssuer = issuer != null
                && issuer.equals(com.marketai.document.classify.IssuerDomainRegistry.issuerFor(k).orElse(null));
            if (sameDomain || sameIssuer) out.add(sp);
        }
        return out;
    }

    /** Whether a scanned document can be read now (an image-capable model is configured). */
    public boolean canReadScans() {
        return scanTranscriber.available();
    }

    /**
     * Opens the PDF with no password. True when that settled the document (read, imported, a
     * duplicate, or a definite read failure); false when it is encrypted and needs a password.
     */
    private boolean tryWithoutPassword(Long userId, PendingPdf pdf) {
        GmailToken token = tokenRepo.findByUserId(userId).orElse(null);
        User user = userRepo.findById(userId).orElse(null);
        if (token == null || user == null) return false;
        byte[] bytes;
        Gmail gmail;
        try {
            gmail = gmailClient.buildGmailService(token.getAccessToken(), token.getRefreshToken());
            bytes = gmailClient.downloadAttachment(gmail, pdf.getGmailMessageId(), pdf.getAttachmentId());
        } catch (Exception e) {
            log.warn("Could not download pending PDF {} to check for encryption: {}", pdf.getId(), e.getMessage());
            return false;
        }
        keepOriginal(userId, pdf, bytes);
        if (!com.marketai.document.ocr.ScanTranscriber.isImageFile(pdf.getFilename()) && isEncrypted(bytes)) return false;
        attemptUnlock(userId, pdf, user, gmail, "", true);
        return true;
    }

    /** True for a PDF that needs a password to open (an owner-password-only PDF does not). */
    static boolean isEncrypted(byte[] bytes) {
        try (PDDocument ignored = Loader.loadPDF(bytes, "")) {
            return false;
        } catch (org.apache.pdfbox.pdmodel.encryption.InvalidPasswordException e) {
            return true;
        } catch (Exception e) {
            // Unreadable either way; let the normal path record why.
            return false;
        }
    }

    /** {@link PasswordStrategy#valueOf}, tolerant of a null/legacy/unrecognised hint string. */
    private static PasswordStrategy parseStrategy(String hint) {
        if (hint == null || hint.isBlank()) return null;
        try {
            return PasswordStrategy.valueOf(hint.trim());
        } catch (IllegalArgumentException e) {
            return null; // a free-text legacy hint, or one the classifier's mapping refused
        }
    }

    /** What to tell the user when nothing could be resolved — never mentions a value. */
    private String explainFailure(Long userId, PasswordStrategy strategy, boolean credentialsUnreadable, boolean savedPasswordWasTried) {
        if (credentialsUnreadable) return passwordCipher.isEphemeral() ? PdfLockFailure.KEY_TEMPORARY_MESSAGE : PdfLockFailure.KEY_CHANGED_MESSAGE;
        if (strategy == null && savedPasswordWasTried) return PdfLockFailure.WRONG_PASSWORD_MESSAGE;
        if (strategy == null) {
            return "Statement locked — the password format could not be determined from the "
                + "email, or it was identified as one the user chose when requesting the "
                + "statement (which cannot be derived). Enter it once to save it for future statements.";
        }
        boolean hasPan = financialIdentityService.hasPan(userId);
        boolean hasDob = financialIdentityService.hasDob(userId);
        if (strategy.needsPan() && !hasPan) {
            return "Statement locked — this statement's password format uses PAN, which is not saved yet. "
                + "Add it under Financial Identity, or enter the password once.";
        }
        if (strategy.needsDob() && !hasDob) {
            return "Statement locked — this statement's password format uses date of birth, which is not "
                + "saved yet. Add it under Financial Identity, or enter the password once.";
        }
        if (strategy.needsName() && userRepo.findById(userId).map(User::getName).filter(n -> !n.isBlank()).isEmpty()) {
            return "Statement locked — this statement's password format uses the name on your profile, which is "
                + "empty. Add it in Settings, or enter the password once.";
        }
        return "Statement locked — the saved PAN and date of birth did not open it. Check they are "
            + "correct, or enter the password once to save it for this provider.";
    }

    // Not @Transactional: downloads, calls the LLM and imports; a transaction held open across that
    // can lose its connection and roll back booked work. Each repository call commits itself.
    public PdfUnlockResult unlock(Long userId, Long pendingId, String password) {
        // Null preserves the historical behaviour of saving on success, so existing callers
        // are unaffected. A caller that passes FALSE is declining explicitly.
        return unlock(userId, pendingId, password, null);
    }

    /**
     * @param savePassword TRUE to store the working password for this provider, FALSE to use it
     *        once and discard it, null to keep the legacy save-on-success behaviour.
     *
     *        <p>This previously had no parameter at all: a password the user typed was encrypted
     *        and persisted unconditionally, without ever being asked. Encrypted-at-rest is not
     *        the same as consented-to, and a shared or one-off credential should be usable
     *        without being kept.
     */
    public PdfUnlockResult unlock(Long userId, Long pendingId, String password, Boolean savePassword) {
        PendingPdf pdf = pendingPdfRepo.findByIdAndUserId(pendingId, userId)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Not found"));
        if (heldForFamily(userId, pdf)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                "This is a family member's statement; it is not imported into your portfolio.");
        }
        GmailToken token = tokenRepo.findByUserId(userId)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST, "Gmail not connected"));
        User user = userRepo.findById(userId)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "User not found"));

        Gmail gmail;
        try { gmail = gmailClient.buildGmailService(token.getAccessToken(), token.getRefreshToken()); }
        catch (Exception e) { return new PdfUnlockResult(false, "Could not reach Gmail: " + e.getMessage()); }

        PdfUnlockResult result = attemptUnlock(userId, pdf, user, gmail, password, false);

        // Honour an explicit decline. The unlock itself still succeeded and the statement is
        // still imported — only the credential is not retained.
        boolean mayStore = !Boolean.FALSE.equals(savePassword);

        if (result.unlocked && pdf.getProviderKey() != null && mayStore) {
            String encrypted = passwordCipher.encrypt(password);
            SavedPdfPassword saved = savedFor(userId, pdf.getProviderKey(), pdf.getDocumentType(), pdf.getHolderKey())
                .orElse(SavedPdfPassword.builder().userId(userId).providerKey(pdf.getProviderKey())
                    .documentType(pdf.getDocumentType()).holderKey(pdf.getHolderKey()).build());
            saved.setEncryptedPassword(encrypted);
            saved.setPasswordHint(pdf.getPasswordRule() != null ? pdf.getPasswordRule() : pdf.getPasswordHint());
            saved.setUpdatedAt(LocalDateTime.now());
            saved.setLastUsedAt(LocalDateTime.now());
            savedPasswordRepo.save(saved);

            // Auto-unlock all other pending statements — same provider AND cross-provider PAN group
            int autoUnlocked = 0;
            List<PendingPdf> allPending = pendingPdfRepo.findByUserIdAndStatusInOrderByCreatedAtDesc(userId, PENDING_STATUSES);
            boolean isPanPassword = usesPanPassword(pdf.getProviderKey());
            for (PendingPdf sibling : allPending) {
                if (sibling.getId().equals(pdf.getId())) continue;
                // One holder's password is never tried on another holder's statement.
                if (heldForFamily(userId, sibling) || !java.util.Objects.equals(pdf.getHolderKey(), sibling.getHolderKey())) continue;
                // Same provider is no longer sufficient on its own: this institution may use a
                // different password convention for a different statement kind, so a sibling
                // only counts as "the same case" when its document type matches too. Two nulls
                // (both unclassified) are treated as matching, same as before this field existed.
                boolean sameProvider = pdf.getProviderKey().equals(sibling.getProviderKey())
                    && java.util.Objects.equals(pdf.getDocumentType(), sibling.getDocumentType());
                boolean panCrossProvider = isPanPassword && sibling.getProviderKey() != null
                    && usesPanPassword(sibling.getProviderKey());
                if (!sameProvider && !panCrossProvider) continue;
                try {
                    PdfUnlockResult sibResult = attemptUnlock(userId, sibling, user, gmail, password, true);
                    if (sibResult.unlocked) {
                        autoUnlocked++;
                        // Save password for the sibling's provider too
                        if (!sameProvider && sibling.getProviderKey() != null) {
                            SavedPdfPassword sibSaved = savedFor(userId, sibling.getProviderKey(), sibling.getDocumentType(), sibling.getHolderKey())
                                .orElse(null);
                            if (sibSaved == null) {
                                savedPasswordRepo.save(SavedPdfPassword.builder()
                                    .userId(userId).providerKey(sibling.getProviderKey())
                                    .documentType(sibling.getDocumentType()).holderKey(sibling.getHolderKey())
                                    .encryptedPassword(encrypted)
                                    .passwordHint(sibling.getPasswordHint() != null ? sibling.getPasswordHint() : pdf.getPasswordHint())
                                    .lastUsedAt(LocalDateTime.now())
                                    .build());
                            }
                        }
                    }
                } catch (Exception e) {
                    log.debug("Sibling auto-unlock failed for {}: {}", sibling.getId(), e.getMessage());
                }
            }
            String msg = result.message + " Password saved for future statements.";
            if (autoUnlocked > 0) msg += " Also unlocked " + autoUnlocked + " other statement(s)" + (isPanPassword ? " across providers (shared PAN)" : " from the same sender") + ".";
            return new PdfUnlockResult(true, msg);
        }
        return result;
    }

    // Core decrypt-extract-parse-import flow, shared by the manual (unlock) and automatic
    // (tryAutoUnlock) paths. isAutoAttempt controls what happens on a wrong password: the
    // manual path leaves the item as-is for the user to retry; the automatic path marks it
    // PASSWORD_FAILED so the "Locked statements" list surfaces that the saved password broke.
    /** SHA-256 of the raw document bytes — the attachment's content identity. */
    static String sha256(byte[] bytes) {
        try {
            byte[] digest = java.security.MessageDigest.getInstance("SHA-256").digest(bytes);
            StringBuilder hex = new StringBuilder(64);
            for (byte b : digest) {
                String h = Integer.toHexString(0xff & b);
                if (h.length() == 1) hex.append('0');
                hex.append(h);
            }
            return hex.toString();
        } catch (java.security.NoSuchAlgorithmException e) {
            // Mandated on every JVM by the JCA spec — unreachable in practice.
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    /** Every read of an attachment also brings its email's import manifest up to date. */
    /** Marks a model read of a contract note its fixed parser was given a second chance at and missed. */
    static final String REREAD_SUFFIX = "-reread";

    /** A contract note the model read, in a layout a fixed parser now covers, not yet given to that parser. */
    static boolean dueRereadByRules(PendingPdf pdf) {
        return ("IMPORTED".equals(pdf.getStatus()) || "IN_REVIEW".equals(pdf.getStatus()))
            // null: read before the reader was recorded, which was always the model.
            && !"rules".equals(pdf.getReadBy()) && (pdf.getReadBy() == null || !pdf.getReadBy().endsWith(REREAD_SUFFIX))
            && com.marketai.gmail.parser.ContractNoteParsers.covers(pdf.getProviderKey(), pdf.getSubject());
    }

    private PdfUnlockResult attemptUnlock(Long userId, PendingPdf pdf, User user, Gmail gmail, String password, boolean isAutoAttempt) {
        if (heldForFamily(userId, pdf)) {
            return new PdfUnlockResult(false, "A family member's statement — not imported into your portfolio.");
        }
        try {
            return readAttachment(userId, pdf, user, gmail, password, isAutoAttempt);
        } finally {
            refreshManifest(userId, pdf.getGmailMessageId());
            if (statementIntake != null) statementIntake.settleGmailOriginal(userId, pdf);
        }
    }

    private void refreshManifest(Long userId, String gmailMessageId) {
        if (manifestService == null || gmailMessageId == null) return;
        try {
            manifestService.get(userId, gmailMessageId);
        } catch (Exception e) {
            log.warn("Could not refresh the import manifest for message {}: {}", gmailMessageId, e.getMessage());
        }
    }

    private PdfUnlockResult readAttachment(Long userId, PendingPdf pdf, User user, Gmail gmail, String password, boolean isAutoAttempt) {
        boolean rereadForRules = dueRereadByRules(pdf);
        List<String> steps = new ArrayList<>();
        steps.add(step("email_detected", "OK", "Email: " + truncate(pdf.getSubject(), 80)));
        steps.add(step("attachment_detected", "OK", "File: " + pdf.getFilename()));

        // Step: password
        steps.add(step("password_found", "OK", isAutoAttempt ? "Using saved password" : "User-provided password"));

        // Step: download + decrypt
        String text;
        boolean scanned = false;
        String scanFailure = null;
        try {
            byte[] bytes = gmailClient.downloadAttachment(gmail, pdf.getGmailMessageId(), pdf.getAttachmentId());
            steps.add(step("pdf_downloaded", "OK", bytes.length + " bytes"));
            keepOriginal(userId, pdf, bytes);

            if (com.marketai.document.ocr.ScanTranscriber.isImageFile(pdf.getFilename())) {
                // A photographed or scanned page sent as an image: read by the vision model.
                try {
                    text = scanTranscriber.transcribeImage(bytes, pdf.getFilename());
                    scanned = true;
                } catch (com.marketai.document.ocr.ScanTranscriber.ScanUnreadableException e) {
                    text = "";
                    scanFailure = e.getMessage();
                }
                steps.add(step("image_read", scanFailure == null ? "OK" : "FAIL",
                    scanFailure == null ? text.length() + " chars transcribed" : scanFailure));
            } else {
                try (PDDocument doc = Loader.loadPDF(bytes, password)) {
                    text = new PDFTextStripper().getText(doc);
                    // No text layer: a scanned statement. Its pages are transcribed by the vision
                    // model, and the transcription is read like any other statement text.
                    if (text.strip().length() < MIN_TEXT_CHARS) {
                        try {
                            text = scanTranscriber.transcribePdf(doc);
                            scanned = true;
                            steps.add(step("scan_transcribed", "OK", text.length() + " chars transcribed from the scanned pages"));
                        } catch (com.marketai.document.ocr.ScanTranscriber.ScanUnreadableException e) {
                            scanFailure = e.getMessage();
                        }
                    }
                }
                steps.add(step("pdf_unlocked", "OK", text.length() + " chars extracted"));
            }

            // Content identity, computed from the DECRYPTED text, not the encrypted bytes.
            // Hashing the ciphertext meant the same statement encrypted twice by the provider —
            // most PDF encryption embeds a random salt/ID per file — produced two different
            // hashes, defeating the exact case this check exists for: a statement re-sent as a
            // forward or on a second thread. The table's unique constraint only covers (user,
            // message id, attachment id), which also misses that case, and Gmail can return a
            // different attachment id for the same physical file across fetches — so this is the
            // only identifier that actually survives all three.
            // A transcription can differ by a character between two readings of the same scan, so
            // a scan is identified by its bytes instead.
            String contentHash = scanned || scanFailure != null ? sha256(bytes)
                : sha256(text.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            pdf.setContentHash(contentHash);

            PendingPdf alreadyImported = pendingPdfRepo
                .findFirstByUserIdAndContentHashAndStatus(userId, contentHash, "IMPORTED")
                .filter(other -> !other.getId().equals(pdf.getId()))
                .orElse(null);

            if (alreadyImported != null) {
                // Same content, already parsed and imported. Re-parsing would push identical
                // transactions back through the importer; they would be caught by the
                // transaction fingerprint, but marking it here keeps the reason visible and
                // saves the work.
                steps.add(step("duplicate_document", "OK",
                    "Identical to already-imported document #" + alreadyImported.getId()));
                pdf.setPipelineSteps(toJson(steps));
                pdf.setStatus("DUPLICATE_DOCUMENT");
                pdf.setResultSummary(truncate("Duplicate of a statement already imported ("
                    + (alreadyImported.getFilename() != null ? alreadyImported.getFilename() : "earlier document")
                    + ") — not imported again."));
                pendingPdfRepo.save(pdf);
                return new PdfUnlockResult(false, "This statement has already been imported.");
            }
        } catch (org.apache.pdfbox.pdmodel.encryption.InvalidPasswordException e) {
            steps.add(step("pdf_unlocked", "FAIL", "Incorrect password"));
            pdf.setPipelineSteps(toJson(steps));
            if (isAutoAttempt) {
                pdf.setStatus("PASSWORD_FAILED");
                pdf.setResultSummary(PdfLockFailure.WRONG_PASSWORD_MESSAGE);
                pendingPdfRepo.save(pdf);
            }
            return new PdfUnlockResult(false, "Incorrect password — the statement stays queued, try again.");
        } catch (Exception e) {
            steps.add(step("pdf_unlocked", "FAIL", "Error: " + e.getMessage()));
            pdf.setPipelineSteps(toJson(steps));
            log.warn("PDF unlock/extract failed for pending {}: {}", pdf.getId(), e.getMessage());
            pdf.setStatus("FAILED");
            pdf.setResultSummary(truncate("Could not read PDF: " + e.getMessage()));
            pendingPdfRepo.save(pdf);
            return new PdfUnlockResult(false, "Could not read this PDF: " + e.getMessage());
        }

        // The decrypted text is not stored or logged: a statement carries PAN, account numbers
        // and address. The debug view re-reads the document on demand instead.
        pdf.setTextSnippet(null);
        pdf.setUnlockedAt(LocalDateTime.now());

        // A scanned statement has no text layer. Sending it to the extractor finds nothing, and
        // as FAILED it was downloaded and re-sent on every sync, forever.
        if (text.strip().length() < MIN_TEXT_CHARS) {
            steps.add(step("text_extracted", "FAIL", "No text layer — scanned image"));
            pdf.setPipelineSteps(toJson(steps));
            pdf.setStatus("NEEDS_OCR");
            pdf.setResultSummary(truncate("This document is a scanned image and could not be read"
                + (scanFailure != null ? " (" + scanFailure + ")" : "")
                + ". Add its transactions by hand, or import a text version of the statement."));
            pendingPdfRepo.save(pdf);
            return new PdfUnlockResult(true, "Unlocked, but this document is a scanned image that could not be read"
                + (scanFailure != null ? ": " + scanFailure : "."));
        }

        // Step: extract + import — the single LLM-based path now handles everything the 18
        // regex parsers, the direct ContractNoteHelper fallback and the AI extractor fallback
        // used to split across three cascaded attempts: extraction, span verification,
        // instrument resolution, confidence gating, persistence, and review-queue routing.
        log.info("PDF extract start — pending {}, {} chars", pdf.getId(), text.length());

        // A registrar's or depository's consolidated statement is read by the CAS parser, as an
        // uploaded one is: every scheme's folio and name stay with its rows, and the closing units
        // are checked against them. Sent to the extractor in 8,000-character pieces, rows in later
        // pieces lost their scheme and went to review.
        if (casImport != null && isStatementIssuer(pdf.getSender())) {
            var cas = casImport.importEmailedText(userId, text,
                com.marketai.document.classify.IssuerDomainRegistry.issuerFor(senderDomainOf(pdf.getSender())).orElse("CAS"));
            if (cas.isPresent()) {
                var s = cas.get();
                steps.add(step("cas_parsed", "OK", s.schemes() + " holding(s), " + s.rows() + " transaction row(s) read by the CAS parser"));
                steps.add(step("holdings_updated", "OK", s.created() + " new, " + s.duplicated() + " already recorded"));
                pdf.setPipelineSteps(toJson(steps));
                pdf.setReadBy("rules");
                pdf.setTradesExtracted(s.rows());
                pdf.setTradesImported(s.created());
                pdf.setStatus("IMPORTED");
                pdf.setResultSummary(truncate("Consolidated statement" + (s.periodTo() != null ? " to " + s.periodTo() : "") + ": "
                    + s.schemes() + " holding(s), " + s.created() + " new record(s), " + s.duplicated() + " already recorded"
                    + (s.warnings().isEmpty() ? "" : ". " + String.join(" ", s.warnings()))));
                pendingPdfRepo.save(pdf);
                return new PdfUnlockResult(true, "Read " + pdf.getFilename() + " as a consolidated statement: "
                    + s.schemes() + " holding(s), " + s.created() + " new record(s)");
            }
        }

        EmailLLMParserService.Result result = emailLlmParserService.process(
            userId, user, pdf.getSender(), pdf.getSubject(), text, pdf.getGmailMessageId(), null,
            EmailLLMParserService.attachmentItemIndexBase(pdf.getFilename()),
            new EmailLLMParserService.SourceDoc(pdf.getAttachmentId(), pdf.getFilename(), pdf.getContentHash(),
                scanned ? com.marketai.common.ledger.Provenance.OCR_LLM : com.marketai.common.ledger.Provenance.PDF_LLM,
                () -> receivedDateOf(pdf)));

        pdf.setTradesExtracted(result.getExtracted());
        String readBy = result.getReadBy() != null ? result.getReadBy() : result.getOutcome() == EmailLLMParserService.Outcome.NOT_FINANCIAL ? "rules" : null;
        // A contract note re-read for its fixed parser that the parser still couldn't read (the
        // model read it again) is marked, so it isn't sent to the model again on every sync.
        if (rereadForRules && readBy != null && !"rules".equals(readBy)) readBy = readBy + REREAD_SUFFIX;
        pdf.setReadBy(readBy);
        pdf.setCounts(EmailLLMParserService.countsOf(result));
        pdf.setTradesImported(result.getImported());
        int accounted = result.getImported() + result.getDuplicates() + result.getResolved();

        if (accounted == 0 && result.getQueuedForReview() == 0) {
            steps.add(step("holdings_updated", "SKIP", "No transactions found"));
            pdf.setPipelineSteps(toJson(steps));
            // Read in full with nothing to book (a margin statement, a holdings register) is done.
            // As FAILED it was sent to the extractor again on every sync; only a read that did not
            // finish is retried.
            boolean finished = !result.isIncomplete();
            pdf.setStatus(finished ? NO_TRANSACTION : "FAILED");
            pdf.setResultSummary(finished && result.getDetail() != null ? truncate(result.getDetail())
                : "Unlocked successfully but no transactions were found in the statement text.");
            pendingPdfRepo.save(pdf);
            return new PdfUnlockResult(true, finished && result.getDetail() != null ? result.getDetail()
                : "Unlocked, but no transactions could be identified in this statement.");
        }

        if (accounted > 0) {
            steps.add(step("trades_extracted", "OK", result.getImported() + " transaction(s) extracted and imported"
                + (result.getDuplicates() > 0 ? ", " + result.getDuplicates() + " already recorded" : "")));
            steps.add(step("holdings_updated", "OK", result.getImported() + " transaction(s) imported"
                + (result.getQueuedForReview() > 0 ? ", " + result.getQueuedForReview() + " queued for review" : "")));
            steps.add(step("dashboard_updated", "OK", "Portfolio recalculated"));
        } else {
            steps.add(step("trades_extracted", "OK", result.getQueuedForReview() + " transaction(s) queued for review"));
            steps.add(step("holdings_updated", "SKIP", "Nothing auto-imported — see review queue"));
        }

        pdf.setPipelineSteps(toJson(steps));
        // A statement only partly read (the extractor failed on some of its pages) stays FAILED so
        // it is retried; the lines already booked are recognised on retry and not booked twice.
        // One read in full whose lines all went to review is done: as FAILED it was sent to the
        // extractor again on every sync, spending quota without ever leaving the queue.
        pdf.setStatus(result.isIncomplete() ? "FAILED" : accounted > 0 ? "IMPORTED" : "IN_REVIEW");
        String summary = result.getImported() + " item(s) imported"
            + (result.getDuplicates() > 0 ? ", " + result.getDuplicates() + " already recorded" : "")
            + (result.getQueuedForReview() > 0 ? ", " + result.getQueuedForReview() + " queued for review" : "")
            + (result.getRejected() > 0 ? ", " + result.getRejected() + " rejected" : "")
            + ": " + String.join("; ", result.getSummaries());
        pdf.setResultSummary(truncate(summary));
        pendingPdfRepo.save(pdf);
        return new PdfUnlockResult(true, result.getImported() + " item(s) imported from " + pdf.getFilename());
    }

    /** Registrars and depositories: the senders of consolidated account statements. */
    private static boolean isStatementIssuer(String sender) {
        String issuer = com.marketai.document.classify.IssuerDomainRegistry.issuerFor(senderDomainOf(sender)).orElse("");
        return java.util.Set.of("CAMS", "KFintech", "MF Central", "CDSL", "NSDL").contains(issuer);
    }

    private static String senderDomainOf(String sender) {
        return com.marketai.document.classify.ClassificationCandidate.email(sender, null, null).senderDomain();
    }

    private static String step(String name, String status, String detail) {
        return "{\"step\":\"" + name + "\",\"status\":\"" + status + "\",\"detail\":\"" + escapeJson(detail) + "\"}";
    }

    private static String escapeJson(String s) {
        if (s == null) return "";
        return s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", " ").replace("\r", "");
    }

    private static String toJson(List<String> steps) {
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < steps.size(); i++) {
            if (i > 0) sb.append(",");
            sb.append(steps.get(i));
        }
        sb.append("]");
        String result = sb.toString();
        return result.length() > 4000 ? result.substring(0, 4000) : result;
    }

    private String truncate(String s, int max) {
        return s != null && s.length() > max ? s.substring(0, max) : s;
    }

    /**
     * Puts locked statements whose password failed back in the queue to be tried again. Saved
     * passwords are kept: deleting them here meant a retry after a changed encryption key (or any
     * systemic failure) erased every password the user had saved, for a failure that was not theirs.
     */
    @Transactional
    public void resetFailedPasswords(Long userId) {
        List<PendingPdf> failed = pendingPdfRepo.findByUserIdAndStatusOrderByCreatedAtDesc(userId, "PASSWORD_FAILED");
        for (PendingPdf pdf : failed) {
            pdf.setStatus("NEEDS_PASSWORD");
            pdf.setResultSummary(null);
            pendingPdfRepo.save(pdf);
        }
        if (!failed.isEmpty()) log.info("Reset {} PASSWORD_FAILED PDFs back to NEEDS_PASSWORD for user {}", failed.size(), userId);
    }

    @Transactional
    public void resetFailedPdfs(Long userId) {
        List<PendingPdf> failed = pendingPdfRepo.findByUserIdAndStatusOrderByCreatedAtDesc(userId, "FAILED");
        for (PendingPdf pdf : failed) {
            pdf.setStatus("NEEDS_PASSWORD");
            pdf.setResultSummary(null);
            pdf.setPipelineSteps(null);
            pdf.setTradesExtracted(null);
            pdf.setTradesImported(null);
            pdf.setTextSnippet(null);
            pendingPdfRepo.save(pdf);
        }
        if (!failed.isEmpty()) log.info("Reset {} FAILED PDFs back to NEEDS_PASSWORD for re-processing (user {})", failed.size(), userId);
    }

    public List<PendingPdf> listAll(Long userId) {
        return pendingPdfRepo.findByUserIdOrderByCreatedAtDesc(userId);
    }

    public boolean isSavedPasswordReadable(SavedPdfPassword saved) {
        return passwordCipher.canDecrypt(saved.getEncryptedPassword());
    }

    /**
     * Retries every locked statement off the request thread, under the user's sync lock so it never
     * races a running sync (which retries locked statements itself when it ends).
     */
    public void retryLockedInBackground(Long userId) {
        if (syncLockService == null) return;
        Thread t = new Thread(() -> {
            var lock = syncLockService.tryAcquire(userId);
            if (lock.isEmpty()) return;
            try (var held = lock.get()) {
                int opened = bulkAutoUnlock(userId);
                log.info("Saved password changed for user {}: retried locked statements, {} opened", userId, opened);
            } catch (Exception e) {
                log.warn("Retrying locked statements for user {} failed: {}", userId, e.getMessage());
            }
        }, "saved-password-unlock-" + userId);
        t.setDaemon(true);
        t.start();
    }

    public List<SavedPdfPassword> listSavedPasswords(Long userId) {
        return savedPasswordRepo.findByUserIdOrderByUpdatedAtDescCreatedAtDesc(userId);
    }

    @Transactional
    public void updateSavedPassword(Long userId, Long id, String newPassword) {
        SavedPdfPassword saved = savedPasswordRepo.findByIdAndUserId(id, userId)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Not found"));
        saved.setEncryptedPassword(passwordCipher.encrypt(newPassword));
        saved.setUpdatedAt(LocalDateTime.now());
        savedPasswordRepo.save(saved);
    }

    @Transactional
    public void deleteSavedPassword(Long userId, Long id) {
        SavedPdfPassword saved = savedPasswordRepo.findByIdAndUserId(id, userId)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Not found"));
        savedPasswordRepo.delete(saved);
    }

    private String truncate(String s) {
        return truncate(s, 490);
    }

    public java.util.Map<String, Object> debugPdf(Long userId, Long pendingId) {
        java.util.Map<String, Object> result = new java.util.LinkedHashMap<>();
        PendingPdf pdf = pendingPdfRepo.findByIdAndUserId(pendingId, userId).orElse(null);
        if (pdf == null) { result.put("error", "PendingPdf not found"); return result; }

        result.put("id", pdf.getId());
        result.put("filename", pdf.getFilename());
        result.put("sender", pdf.getSender());
        result.put("subject", pdf.getSubject());
        result.put("providerKey", pdf.getProviderKey());
        result.put("status", pdf.getStatus());

        GmailToken token = tokenRepo.findByUserId(userId).orElse(null);
        if (token == null) { result.put("error", "No Gmail token"); return result; }

        SavedPdfPassword saved = savedPasswordRepo.findByUserIdAndProviderKey(userId, pdf.getProviderKey()).orElse(null);
        if (saved == null && usesPanPassword(pdf.getProviderKey())) {
            for (SavedPdfPassword sp : savedPasswordRepo.findByUserIdOrderByUpdatedAtDescCreatedAtDesc(userId)) {
                if (usesPanPassword(sp.getProviderKey())) { saved = sp; break; }
            }
        }
        if (saved == null) { result.put("error", "No saved password found"); return result; }

        result.put("passwordProvider", saved.getProviderKey());

        try {
            Gmail gmail = gmailClient.buildGmailService(token.getAccessToken(), token.getRefreshToken());
            String password = passwordCipher.decrypt(saved.getEncryptedPassword());
            byte[] bytes = gmailClient.downloadAttachment(gmail, pdf.getGmailMessageId(), pdf.getAttachmentId());
            result.put("pdfBytes", bytes.length);

            String text;
            try (PDDocument doc = Loader.loadPDF(bytes, password)) {
                text = new PDFTextStripper().getText(doc);
            }
            result.put("textLength", text.length());
            result.put("fullText", text);

            // Show which lines have B/S indicators
            List<String> tradeLines = new ArrayList<>();
            for (String line : text.split("\\n")) {
                String t = line.trim();
                if (t.length() >= 10) {
                    java.util.regex.Matcher m = java.util.regex.Pattern.compile("(?:^|\\s|\\d)(B|S|BUY|SELL)(?:\\s|\\d|$)", java.util.regex.Pattern.CASE_INSENSITIVE).matcher(t);
                    if (m.find()) tradeLines.add(t);
                }
            }
            result.put("linesWithBuySell", tradeLines);

        } catch (Exception e) {
            result.put("error", e.getClass().getSimpleName() + ": " + e.getMessage());
        }

        return result;
    }

    public static class PdfUnlockResult {
        public final boolean unlocked;
        public final String message;
        public PdfUnlockResult(boolean unlocked, String message) { this.unlocked = unlocked; this.message = message; }
    }

    /** The day Gmail received the email this PDF came with — fetched only when a read needs it. */
    private java.time.LocalDate receivedDateOf(PendingPdf pdf) {
        try {
            GmailToken token = tokenRepo.findByUserId(pdf.getUserId()).orElse(null);
            if (token == null) return null;
            Gmail gmail = gmailClient.buildGmailService(token.getAccessToken(), token.getRefreshToken());
            var message = gmail.users().messages().get("me", pdf.getGmailMessageId()).setFormat("minimal").execute();
            return GmailClientService.receivedDate(message);
        } catch (Exception e) {
            return null;
        }
    }
}
