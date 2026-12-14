package com.marketai.gmail.service;

import com.marketai.auth.entity.User;
import com.marketai.gmail.parser.ParsedEmail;
import com.marketai.portfolio.dto.AddHoldingRequest;
import com.marketai.portfolio.entity.Portfolio;
import com.marketai.portfolio.service.PortfolioService;
import com.marketai.tracking.dto.FdRequest;
import com.marketai.tracking.dto.RdRequest;
import com.marketai.tracking.service.TrackingService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

/**
 * The single place a {@link ParsedEmail} — regardless of whether it came from a
 * deterministic regex parser, the AI fallback extractor, or a decrypted PDF attachment —
 * gets booked into the right table (Portfolio/FD/RD/Income/Expense/Card). Extracted out of
 * GmailSyncService so the AI and PDF import paths reuse this routing instead of duplicating it.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class ParsedEmailImporter {

    private final TrackingService trackingService;
    private final PortfolioService portfolioService;
    private final com.marketai.income.repository.IncomeRepository incomeRepo;
    private final com.marketai.expense.repository.ExpenseRepository expenseRepo;
    private final com.marketai.card.repository.CreditCardRepository cardRepo;
    private final com.marketai.card.repository.CardStatementRepository cardStatementRepo;
    private final com.marketai.card.repository.CardPaymentRepository cardPaymentRepo;
    private final com.marketai.tracking.repository.FixedDepositRepository fdRepo;
    private final com.marketai.tracking.repository.RecurringDepositRepository rdRepo;
    private final TransactionFingerprinter fingerprinter;
    private final com.marketai.gmail.repository.ImportedTransactionFingerprintRepository fingerprintRepo;
    private final com.marketai.document.identity.ReferenceHarvester referenceHarvester;
    private final TransactionMatchScorer matchScorer;
    private final com.marketai.rent.service.RentService rentService;

    /** Published NAVs and scheme links price a fund request that states no units or NAV; absent in slim test setups. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.marketai.mf.service.MfNavHistoryService navHistory;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.marketai.mf.service.MfSchemeLinkService schemeLinks;
    /** Finds the fund already held that a document's differently spelled scheme name means. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.marketai.mf.service.HeldFundResolver heldFunds;
    /** Redemption requests that stated no units or amount, completed here when their proceeds arrive. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private MfRedemptionRequests redemptionRequests;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private RedemptionInProgressService redemptionInProgressService;
    /** Folios the user confirmed are theirs though no statement for them was imported. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.marketai.mf.service.ConfirmedFolios confirmedFolios;
    @org.springframework.beans.factory.annotation.Value("${app.mf.redemption-overshoot-tolerance:0.10}")
    private java.math.BigDecimal redemptionOvershoot = com.marketai.mf.service.MfRedemptionPricing.DEFAULT_OVERSHOOT;
    // Field-injected and optional, like the other late additions, so tests built on the
    // constructor keep working; null means no remembered categories.
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.marketai.expense.service.MerchantCategoryRuleService merchantRules;

    /**
     * Records the email as a signal in the canonical ledger (a candidate awaiting institution
     * corroboration). Optional and non-final so this class still works without the data platform;
     * it never throws, so it cannot affect the legacy import.
     */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.marketai.dataplatform.service.EmailSignalRecorder emailSignals;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private org.springframework.transaction.PlatformTransactionManager txManager;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.marketai.statement.repo.StatementRepository statementRepo;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.marketai.learning.SipMandateRuleRepository sipMandateRuleRepo;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private ExcludedAccounts excludedAccounts;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.marketai.gmail.holder.LockedStatementHolderService statementHolders;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.marketai.gmail.repository.ProcessedEmailRepository processedEmailRepo;

    static final int STATEMENT_DUPLICATE_WINDOW_DAYS = 2;

    /**
     * Refuses booking transactions that belong to a family member, keyed strictly on holder
     * identity, folio suffix, bank account, or excluded sender — never on scheme name.
     */
    java.util.Optional<String> familyMemberReason(Long userId, ParsedEmail pe, String documentText) {
        return familyMemberReason(userId, pe, documentText, null);
    }

    /**
     * As {@link #familyMemberReason(Long, ParsedEmail, String)}, also checking the email's own sender and,
     * when no text is passed (a review approval or re-check), its stored body: mail read before the user
     * excluded its sender must not be booked when it is re-imported later.
     */
    java.util.Optional<String> familyMemberReason(Long userId, ParsedEmail pe, String documentText, String gmailMessageId) {
        if (userId == null || pe == null) return java.util.Optional.empty();
        String account = pe.getPaymentMethod() != null && !pe.getPaymentMethod().isBlank()
            ? pe.getPaymentMethod() : pe.getCardLast4();
        if (statementHolders != null) {
            String sender = null;
            String text = documentText;
            if (gmailMessageId != null && !gmailMessageId.isBlank()) {
                if (processedEmailRepo != null) {
                    sender = processedEmailRepo.findByUserIdAndGmailMessageId(userId, gmailMessageId)
                        .map(com.marketai.gmail.entity.ProcessedEmail::getSender).orElse(null);
                }
                if (text == null || text.isBlank()) {
                    text = statementHolders.storedBody(userId, gmailMessageId).orElse(null);
                }
            }
            return statementHolders.familyHolderReason(userId, sender, null, null, text, pe.getFolio(), account);
        }
        if (excludedAccounts != null) {
            ExcludedAccounts.Scope scope = excludedAccounts.scope(userId);
            if (scope.coversTail(pe.getFolio())) {
                return java.util.Optional.of("Folio ending " + ExcludedAccounts.last4Of(pe.getFolio())
                    + " belongs to a family member — not imported into your portfolio.");
            }
            if (scope.coversTail(account)) {
                return java.util.Optional.of("Account ending " + ExcludedAccounts.last4Of(account)
                    + " belongs to a family member — not imported into your portfolio.");
            }
            if (scope.coversText(documentText)) {
                return java.util.Optional.of("References family account or folio ending "
                    + ExcludedAccounts.tailInText(documentText) + " — not imported into your portfolio.");
            }
        }
        return java.util.Optional.empty();
    }

    /** Whether this item came from a monthly bank/card/broker statement attachment rather than a single alert email. */
    static boolean isStatementSource(ParsedEmail pe) {
        if (pe == null) return false;
        if (pe.getSourceAttachmentId() != null && !pe.getSourceAttachmentId().isBlank()) return true;
        String method = pe.getExtractionMethod();
        return com.marketai.common.ledger.Provenance.PDF_LLM.equals(method)
            || "PDF_RULES".equals(method)
            || com.marketai.common.ledger.Provenance.ATTACHMENT_LLM.equals(method);
    }

    /**
     * Checks whether the ledger already holds an expense/income matching {@code pe}'s amount and date
     * within ±2 days (compatible direction). Used when another model/prompt re-reads the same email
     * with slightly different merchant wording so an already-recorded transaction is not queued.
     */
    private boolean matchesExistingRecordByAmountAndDate(Long userId, ParsedEmail pe) {
        if (userId == null || pe == null || pe.getAmount() == null || pe.getTradeDate() == null || pe.getType() == null) {
            return false;
        }
        LocalDate from = pe.getTradeDate().minusDays(STATEMENT_DUPLICATE_WINDOW_DAYS);
        LocalDate to = pe.getTradeDate().plusDays(STATEMENT_DUPLICATE_WINDOW_DAYS);
        BigDecimal target = pe.getAmount().abs();
        switch (pe.getType()) {
            case INCOME, DIVIDEND, DEPOSIT_INTEREST -> {
                for (var i : incomeRepo.findByUserIdAndIncomeDateBetweenOrderByIncomeDateDesc(userId, from, to)) {
                    if (i.getAmount() != null && i.getAmount().abs().compareTo(target) == 0) return true;
                }
                return false;
            }
            case EXPENSE, REFUND -> {
                for (var e : expenseRepo.findByUserIdAndExpenseDateBetweenOrderByExpenseDateDesc(userId, from, to)) {
                    if (e.getAmount() != null && e.getAmount().abs().compareTo(target) == 0) return true;
                }
                return false;
            }
            default -> {
                return false;
            }
        }
    }

    /**
     * When an MF order/SIP record carries no scheme name (only a fund house such as "HDFC Mutual Fund"),
     * fall back to the user's unambiguous active {@link com.marketai.learning.SipMandateRule} for that
     * fund house so the scheme is populated instead of showing 'null'.
     */
    private ParsedEmail resolveFundFromMandateRule(Long userId, ParsedEmail pe) {
        if (sipMandateRuleRepo == null || userId == null || pe == null) return pe;
        var active = sipMandateRuleRepo.findByUserIdAndStatus(userId, com.marketai.learning.LearningStatus.ACTIVE);
        if (active == null || active.isEmpty()) return pe;
        String hint = (pe.getMerchant() != null ? pe.getMerchant() : "")
            .toLowerCase(java.util.Locale.ROOT).replaceAll("[^a-z0-9]", "");
        var matching = active.stream()
            .filter(r -> r.getSchemeName() != null && !r.getSchemeName().isBlank())
            .filter(r -> {
                if (hint.isEmpty()) return true;
                String payee = r.getPayeeKey() == null ? "" : r.getPayeeKey().toLowerCase(java.util.Locale.ROOT).replaceAll("[^a-z0-9]", "");
                String scheme = r.getSchemeName().toLowerCase(java.util.Locale.ROOT).replaceAll("[^a-z0-9]", "");
                return (!payee.isEmpty() && (hint.contains(payee) || payee.contains(hint)))
                    || scheme.startsWith(hint.substring(0, Math.min(4, hint.length())));
            })
            .toList();
        java.util.Set<String> schemes = matching.stream().map(com.marketai.learning.SipMandateRule::getSchemeName)
            .collect(java.util.stream.Collectors.toSet());
        if (schemes.size() != 1) return pe;
        var rule = matching.get(0);
        return pe.toBuilder()
            .fundName(rule.getSchemeName())
            .isin(pe.getIsin() != null ? pe.getIsin() : rule.getIsin())
            .build();
    }

    /** What happened to one extracted item. Anything that can't be booked safely throws
     *  {@link ImportRejectedException} instead, so it reaches the review queue. */
    public enum ImportOutcome {
        /** A new record was written. */
        IMPORTED,
        /** Already recorded — the same email re-read, or the same transaction from another source. */
        DUPLICATE,
        /** Carries the same payment reference as a recorded transaction but different details;
         *  the original was kept and the discrepancy flagged on it. */
        CONFLICT
    }

    public ImportOutcome importParsedEmail(Long userId, User user, ParsedEmail pe) throws Exception {
        return importParsedEmail(userId, user, pe, null);
    }

    public ImportOutcome importParsedEmail(Long userId, User user, ParsedEmail pe, String gmailMessageId) throws Exception {
        return importParsedEmail(userId, user, pe, gmailMessageId, null);
    }

    /**
     * @param documentText raw source text, used only to harvest payment-rail references. Pass
     *                     null when unavailable — reference matching is then simply skipped and
     *                     behaviour falls back to the content fingerprint.
     *
     * <p><b>Transactional because the financial record and its dedup fingerprint must commit
     * together.</b> Without it, a fingerprint write failing after the record was already booked
     * leaves the transaction in the ledger but unmarked — so the next sync sees it as new and
     * imports it a second time. Double-booking is the precise failure the fingerprint exists to
     * prevent, so the two writes cannot be allowed to diverge.
     *
     * <p>{@code rollbackFor = Exception.class} is required: this method declares a checked
     * exception, and Spring rolls back only on unchecked exceptions by default. Leaving the
     * default would mean a checked failure mid-import commits whatever had already been written.
     *
     * <p>REQUIRES_NEW, not REQUIRED: PdfImportService calls this from inside its own transaction,
     * and under REQUIRED one rejected statement line marked that shared transaction rollback-only
     * — silently undoing every other line already booked from the same statement.
     *
     * @throws ImportRejectedException when the item cannot be booked as-is; nothing is written
     *         (no record, no fingerprint), so the caller can route it to review and a later
     *         retry is not blocked by a fingerprint for a transaction that was never booked.
     */
    @org.springframework.transaction.annotation.Transactional(rollbackFor = Exception.class,
        propagation = org.springframework.transaction.annotation.Propagation.REQUIRES_NEW)
    public ImportOutcome importParsedEmail(Long userId, User user, ParsedEmail pe, String gmailMessageId,
                                           String documentText) throws Exception {

        if (!pe.isUserConfirmed()) {
            java.util.Optional<String> familyReason = familyMemberReason(userId, pe, documentText, gmailMessageId);
            if (familyReason.isPresent()) {
                throw new ImportRejectedException(familyReason.get());
            }
        }

        // --- Tier 1: a rail-issued reference is decisive.
        //
        // Checked before the content hash because it catches duplicates the hash structurally
        // cannot: one trade reported as a bank debit (gross) and as a contract note (net) shares
        // no hashable field, but both quote the same UTR.
        //
        // Safe to act on automatically because it can only ever *prevent* a double-booking.
        // Globally-unique rail references identify exactly one payment, and the lookup is scoped
        // to this user and to the reference type, so a false positive would require the rail to
        // have issued one identifier for two payments.
        com.marketai.document.identity.ExternalReference ref = attributableReference(documentText);

        String contentFingerprint = fingerprinter.fingerprint(pe);

        if (ref != null) {
            var priorByRef = fingerprintRepo.findFirstByUserIdAndExternalRefAndExternalRefType(
                userId, ref.value(), ref.type().name());

            if (priorByRef.isPresent()) {
                var prior = priorByRef.get();
                String legacyFingerprint = fingerprinter.legacyFingerprint(pe);

                // Same rail reference, different financial content. The rail issued that
                // identifier for exactly one payment, so two readings of it cannot both be
                // right — one of them is a restatement, a correction, or a parser error.
                //
                // Not importing is correct: booking it would double-count, and overwriting the
                // existing record would destroy already-verified financial history. But simply
                // returning, which is what happened before, leaves a genuine discrepancy
                // invisible. Record it against the original instead, for a human to resolve.
                if (!contentFingerprint.equals(prior.getFingerprint())
                        && !legacyFingerprint.equals(prior.getFingerprint())
                        && !prior.isConflictDetected()) {
                    prior.setConflictDetected(true);
                    prior.setConflictDetail(truncateDetail(String.format(
                        "A later document quoted the same %s (%s) with different details: %s. "
                            + "The originally imported record was kept; confirm which is correct.",
                        ref.type(), ref.value(),
                        pe.getSourceDescription() == null ? "no description" : pe.getSourceDescription())));
                    fingerprintRepo.save(prior);
                    log.warn("Conflict on {} {} for user {} — same reference, different content",
                        ref.type(), ref.value(), userId);
                    return ImportOutcome.CONFLICT;
                }

                log.debug("Skipping transaction already imported under {} {}: {}",
                    ref.type(), ref.value(), pe.getSourceDescription());
                return ImportOutcome.DUPLICATE;
            }
        }

        // --- Tier 2: uniform SHA-256 content gate, checked before any table-specific logic.
        // The same real-world transaction arriving again (resent alert, overlapping statement
        // PDF, a second parser matching the same email) hashes identically and is refused here,
        // so no individual import path can double-book by forgetting its own dedup check.
        // Rows stored before symbols were normalised carry the old hash; if already recorded under
        // it, keep using that value so a re-read is still a duplicate.
        String fp = contentFingerprint;
        if (!fingerprintRepo.existsByUserIdAndFingerprint(userId, fp)) {
            String legacyFingerprint = fingerprinter.legacyFingerprint(pe);
            if (!legacyFingerprint.equals(fp)
                    && fingerprintRepo.existsByUserIdAndFingerprint(userId, legacyFingerprint)) {
                fp = legacyFingerprint;
            }
        }
        var priorByContent = fingerprintRepo.findFirstByUserIdAndFingerprint(userId, fp);
        if (priorByContent.isPresent()) {
            var prior = priorByContent.get();
            boolean sameDocument = gmailMessageId != null && gmailMessageId.equals(prior.getGmailMessageId());
            boolean provablyDistinct = ref != null && prior.getExternalRef() != null
                && !ref.value().equals(prior.getExternalRef());
            // Cash movements that can legitimately repeat (two equal refunds, two equal transfers,
            // equal interest from two deposits) go to review, never silently dropped.
            boolean spendOrCredit = TransactionMatchScorer.SCORED_TYPES.contains(pe.getType())
                || REPEATABLE_CASH_TYPES.contains(pe.getType());

            if (pe.isUserConfirmed() && sameDocument) {
                // A person accepted an item this same email has already booked — say so rather
                // than reporting success while writing nothing.
                throw new ImportRejectedException("This email already recorded an identical transaction ("
                    + describe(prior) + "), so it was not added again.");
            }
            if (sameDocument || !(provablyDistinct || spendOrCredit)) {
                // Re-reading the same document, or an identical trade/fund/deposit record (a
                // contract note and its confirmation email) — the same transaction.
                log.debug("Skipping already-imported transaction (fingerprint {}): {}", fp, pe.getSourceDescription());
                return ImportOutcome.DUPLICATE;
            }
            if (!provablyDistinct && !pe.isUserConfirmed()) {
                if (isStatementSource(pe)) {
                    // A monthly bank or card statement naturally repeats transactions already
                    // captured from daily alerts or earlier statements — reconcile silently.
                    log.debug("Auto-reconciling statement row against existing identical transaction (fingerprint {}): {}",
                        fp, pe.getSourceDescription());
                    return ImportOutcome.DUPLICATE;
                }
                // Identical spending/credit from a different email: a resent alert, or a second
                // identical purchase (two ₹250 coffees at one café). Nothing in the data tells
                // them apart, so a person decides instead of the importer guessing.
                throw new ImportRejectedException("An identical transaction (" + describe(prior)
                    + ") was already recorded from another email — accept only if this is a separate one.");
            }
            // Known to be separate: different rail references, or a person confirmed it. Recorded
            // under a qualified fingerprint so the unique (user, fingerprint) key still holds and a
            // re-read of this document is still recognised.
            fp = fingerprinter.qualified(fp, provablyDistinct ? "ref:" + ref.value() : "msg:" + gmailMessageId);
            if (fingerprintRepo.existsByUserIdAndFingerprint(userId, fp)) {
                log.debug("Skipping already-imported transaction (fingerprint {}): {}", fp, pe.getSourceDescription());
                return ImportOutcome.DUPLICATE;
            }
            if (provablyDistinct) {
                // Two rail references are proof, so the similarity holds below (which exist for the
                // case where nothing tells two payments apart) must not re-ask the question.
                pe = pe.toBuilder().userConfirmed(true).build();
            }
        }
        final boolean establishedSeparate = pe.isUserConfirmed() && !contentFingerprint.equals(fp);

        // --- A different model or prompt re-reading an email that already booked lines. An
        // identical line stopped at tier 2 above; if an existing ledger record already matches
        // the amount and date (±2 days) with compatible direction, treat it as already recorded
        // instead of creating a review item for a minor merchant/description formatting change.
        if (gmailMessageId != null && !pe.isUserConfirmed() && pe.getExtractionVersion() != null && pe.getReadStartedAt() != null
                && fingerprintRepo.existsReadByOtherVersion(userId, gmailMessageId, pe.getExtractionVersion(), pe.getReadStartedAt())) {
            if (matchesExistingRecordByAmountAndDate(userId, pe)) {
                log.debug("Re-read by another model matches existing record by amount/date — skipping: {}", pe.getSourceDescription());
                return ImportOutcome.DUPLICATE;
            }
            throw new ImportRejectedException("This email was read before by a different model or prompt, and this "
                + "line differs from what that read recorded. Check it against the existing records before accepting.");
        }

        // --- Tier 3: weighted multi-factor match. Tiers 1/2 above only ever catch byte-for-byte
        // identical evidence; this catches the far more common case of the SAME transaction
        // described slightly differently by two documents (a transaction alert vs the statement
        // line that later restates it) — amount + near date + card + merchant, scored, not
        // hashed. See TransactionMatchScorer for the weighting and why no single signal here is
        // treated as decisive on its own (unlike the rail reference in tier 1).
        // A repeat line within one document (occurrence > 0) is a separate transaction by
        // definition, so corroboration-matching it against the first line would drop it.
        var bestMatch = pe.getOccurrenceInSource() > 0 || establishedSeparate
            ? java.util.Optional.<TransactionMatchScorer.ScoredMatch>empty()
            : matchScorer.findBestMatch(userId, pe, gmailMessageId);
        com.marketai.gmail.entity.DuplicateState duplicateState = com.marketai.gmail.entity.DuplicateState.NEW;
        Long matchedFingerprintId = null;
        Double matchConfidence = null;

        if (bestMatch.isPresent()) {
            var match = bestMatch.get();
            matchedFingerprintId = match.getMatched().getId();
            matchConfidence = match.getConfidence();

            if (match.getConfidence() >= TransactionMatchScorer.CONFIRM_THRESHOLD && pe.isUserConfirmed()) {
                throw new ImportRejectedException(String.format(
                    "This matches a transaction already recorded (%s, confidence %.2f), so it was not added again.",
                    match.getMatched().getDescription(), match.getConfidence()));
            }
            if (match.getConfidence() >= TransactionMatchScorer.CONFIRM_THRESHOLD) {
                // High-confidence match: treated as corroboration of the existing record, not a
                // new financial event. A fingerprint row is still written (see below the
                // early-return branch is deliberately NOT taken here) so a re-delivery of this
                // exact email is caught by the cheap tier-2 hash check next time, instead of
                // re-running this scorer.
                fingerprintRepo.save(buildFingerprintRow(userId, pe, gmailMessageId, fp, ref,
                    com.marketai.gmail.entity.DuplicateState.MATCHED_TO_EXISTING, matchedFingerprintId, matchConfidence));
                log.info("MATCHED_TO_EXISTING (confidence {}): {} scored against fingerprint {} — not booked as a new transaction",
                    String.format("%.2f", match.getConfidence()), pe.getSourceDescription(), matchedFingerprintId);
                return ImportOutcome.DUPLICATE;
            }

            // Below the confirm bar but above the review bar: per spec, an uncertain transaction
            // is never silently discarded. It IS imported — refusing to book a real transaction
            // just because it resembles another one would be its own kind of data loss — but the
            // fingerprint row is flagged NEEDS_REVIEW so a human/reconciliation pass can look at
            // it rather than the match being invisible.
            duplicateState = com.marketai.gmail.entity.DuplicateState.NEEDS_REVIEW;
            log.info("NEEDS_REVIEW (confidence {}): {} resembles fingerprint {} but below the auto-match threshold — importing and flagging",
                String.format("%.2f", match.getConfidence()), pe.getSourceDescription(), matchedFingerprintId);
        }

        com.marketai.common.ledger.Provenance provenance = com.marketai.common.ledger.Provenance.builder()
            .sourceEmailId(gmailMessageId).sourceFingerprint(fp)
            .extractionMethod(pe.getExtractionMethod()).extractionConfidence(pe.getExtractionConfidence())
            .sourceReference(truncate(pe.getTradeReference(), 60))
            .linkGroup(linkGroup(pe, gmailMessageId))
            .build();
        boolean booked = routeImport(userId, user, pe, gmailMessageId, provenance);
        if (booked && emailSignals != null) {
            if (org.springframework.transaction.support.TransactionSynchronizationManager.isSynchronizationActive()) {
                // After this transaction commits, not inside it. The signal is written by its own
                // REQUIRES_NEW transaction, which ran on a second connection while this one still
                // held the booked rows' locks and a connection open; a pool under load, or a
                // database that drops an idle connection, then failed the booking itself with
                // "Unable to rollback against JDBC Connection" and a contract note that had
                // already been read correctly went to review.
                final ParsedEmail booking = pe;
                final String fingerprint = fp;
                org.springframework.transaction.support.TransactionSynchronizationManager.registerSynchronization(
                    new org.springframework.transaction.support.TransactionSynchronization() {
                        @Override public void afterCommit() {
                            recordSignalAfterCommit(userId, booking, gmailMessageId, fingerprint);
                        }
                    });
            } else if (!emailSignals.record(userId, pe, gmailMessageId, fp)) {
                // Legacy tables have the row; the canonical ledger does not. Surface it for review
                // instead of leaving the two stores silently divergent.
                duplicateState = com.marketai.gmail.entity.DuplicateState.NEEDS_REVIEW;
                log.warn("Canonical email signal failed after booking {} — fingerprint flagged NEEDS_REVIEW",
                    pe.getSourceDescription());
            }
        }

        // Recorded only after a successful import, so a failed attempt stays retryable. A
        // duplicate the domain checks caught still gets one, so the next re-read stops at tier 2.
        fingerprintRepo.save(buildFingerprintRow(userId, pe, gmailMessageId, fp, ref,
            booked ? duplicateState : com.marketai.gmail.entity.DuplicateState.MATCHED_TO_EXISTING,
            matchedFingerprintId, matchConfidence));
        return booked ? ImportOutcome.IMPORTED : ImportOutcome.DUPLICATE;
    }

    /** Runs once the booking has committed; a failed signal flags the stored fingerprint for review. */
    private void recordSignalAfterCommit(Long userId, ParsedEmail pe, String gmailMessageId, String fp) {
        try {
            if (emailSignals.record(userId, pe, gmailMessageId, fp)) return;
            log.warn("Canonical email signal failed after booking {} — fingerprint flagged NEEDS_REVIEW", pe.getSourceDescription());
            if (txManager == null) return;
            var template = new org.springframework.transaction.support.TransactionTemplate(txManager);
            template.setPropagationBehavior(org.springframework.transaction.TransactionDefinition.PROPAGATION_REQUIRES_NEW);
            template.executeWithoutResult(status -> fingerprintRepo.findFirstByUserIdAndFingerprint(userId, fp).ifPresent(row -> {
                row.setDuplicateState(com.marketai.gmail.entity.DuplicateState.NEEDS_REVIEW.name());
                fingerprintRepo.save(row);
            }));
        } catch (Exception e) {
            log.warn("Could not flag the fingerprint of {} after a failed email signal: {}", pe.getSourceDescription(), e.toString());
        }
    }

    private com.marketai.gmail.entity.ImportedTransactionFingerprint buildFingerprintRow(
            Long userId, ParsedEmail pe, String gmailMessageId, String fp,
            com.marketai.document.identity.ExternalReference ref,
            com.marketai.gmail.entity.DuplicateState duplicateState, Long matchedFingerprintId, Double matchConfidence) {
        return com.marketai.gmail.entity.ImportedTransactionFingerprint.builder()
            .userId(userId)
            .fingerprint(fp)
            .type(pe.getType() != null ? pe.getType().name() : null)
            .gmailMessageId(gmailMessageId)
            .externalRef(ref != null ? ref.value() : null)
            .externalRefType(ref != null ? ref.type().name() : null)
            .description(pe.getSourceDescription() != null && pe.getSourceDescription().length() > 300
                ? pe.getSourceDescription().substring(0, 300) : pe.getSourceDescription())
            .amount(pe.getAmount())
            .transactionDate(TransactionMatchScorer.candidateDate(pe))
            .merchant(pe.getMerchant())
            .cardLast4(pe.getCardLast4())
            .duplicateState(duplicateState.name())
            .matchedFingerprintId(matchedFingerprintId)
            .matchConfidence(matchConfidence)
            .attachmentId(pe.getSourceAttachmentId())
            .documentHash(pe.getSourceDocumentHash())
            .extractionMethod(pe.getExtractionMethod())
            .extractionConfidence(pe.getExtractionConfidence())
            .extractionVersion(truncate(pe.getExtractionVersion(), 160))
            .build();
    }

    private static String describe(com.marketai.gmail.entity.ImportedTransactionFingerprint row) {
        String d = row.getDescription() != null ? row.getDescription()
            : (row.getMerchant() != null ? row.getMerchant() : "same details");
        return d + (row.getTransactionDate() != null ? ", " + row.getTransactionDate() : "");
    }

    /**
     * The rail reference that belongs to this transaction, or null when it can't be attributed.
     *
     * <p>References are harvested from the whole source text. That is only meaningful when the
     * text describes one payment: in a statement, "the strongest reference in the document" is
     * one line's UTR, and stamping it on every line made the importer treat line 2 onwards as
     * conflicting restatements of line 1 — and drop them. So a reference is used only when the
     * document carries exactly one distinct globally-unique reference; callers additionally pass
     * the text only for single-transaction sources.
     */
    private com.marketai.document.identity.ExternalReference attributableReference(String documentText) {
        if (documentText == null) return null;
        List<com.marketai.document.identity.ExternalReference> unique = referenceHarvester.harvest(documentText).stream()
            .filter(com.marketai.document.identity.ExternalReference::isGloballyUnique)
            .toList();
        long distinctValues = unique.stream().map(com.marketai.document.identity.ExternalReference::value).distinct().count();
        return distinctValues == 1 ? unique.get(0) : null;
    }

    /**
     * The two legs of a switch come from one email, so the email identifies the pair: the
     * redemption leg is then known to have been reinvested, not paid out to the bank.
     */
    static String linkGroup(ParsedEmail pe, String gmailMessageId) {
        if (pe.getLinkGroup() == null) return null;
        String g = pe.getLinkGroup() + (gmailMessageId != null ? ":" + gmailMessageId : "");
        return truncate(g, 100);
    }

    private static String truncate(String s, int max) {
        if (s == null) return null;
        String t = s.trim();
        return t.length() <= max ? t : t.substring(0, max);
    }

    /** Keeps conflict detail inside its column without truncating mid-character. */
    private static String truncateDetail(String s) {
        if (s == null) return null;
        return s.length() <= 500 ? s : s.substring(0, 497) + "...";
    }

    /** @return false when the item turned out to be a duplicate of an existing record. */
    private boolean routeImport(Long userId, User user, ParsedEmail pe, String gmailMessageId,
                                com.marketai.common.ledger.Provenance provenance) throws Exception {
        String lineKey = provenance.getSourceFingerprint();
        // Switching on a null enum throws NullPointerException. That a null type is reachable is
        // not hypothetical — the fingerprinter a few lines above this call explicitly handles
        // `getType() == null`, so such a ParsedEmail gets as far as here and then aborts the
        // whole message rather than skipping one unroutable item.
        if (pe.getType() == null) {
            log.warn("Skipping parsed item with no transaction type — nothing to route it to. Source: {}",
                pe.getSourceDescription());
            throw new ImportRejectedException("No transaction type could be determined for this item.");
        }

        switch (pe.getType()) {
            case TRADE_BUY:
            case TRADE_SELL:
                return importTrade(userId, user, pe, provenance);
            case FD_OPEN:
                // Every field below feeds interest, maturity and renewal-linking maths, so none of
                // them is defaulted: a placeholder bank, a 7% rate or "today" as the start date
                // would book a deposit that looks real and is wrong in every derived figure.
                String fdBank = pe.getBank();
                LocalDate fdStart = pe.getStartDate();
                // FdRequest carries @NotNull on principal, but bean validation only runs on the
                // controller's @Valid boundary — this path calls the service directly, so a null
                // principal would persist and then break every interest and maturity calculation
                // that reads it.
                if (pe.getPrincipal() == null || pe.getPrincipal().signum() <= 0) {
                    throw new ImportRejectedException("Fixed deposit" + (fdBank != null ? " at " + fdBank : "")
                        + " has no usable principal amount.");
                }
                if (fdBank == null || fdBank.isBlank()) {
                    throw new ImportRejectedException("Fixed deposit of ₹" + pe.getPrincipal() + " does not name the bank.");
                }
                if (pe.getRate() == null || pe.getRate().signum() <= 0) {
                    throw new ImportRejectedException("Fixed deposit at " + fdBank + " does not state an interest rate.");
                }
                if (fdStart == null) {
                    throw new ImportRejectedException("Fixed deposit at " + fdBank + " does not state a start date.");
                }
                // Same-email re-sync is already stopped by the fingerprint gate, so an identical FD
                // here came from a different email. That is usually the same deposit described
                // twice — but people do open several identical FDs on one day, so it is a question
                // for the user, not something to guess either way. Repeat lines within one document
                // are distinct deposits by definition.
                if (!pe.isUserConfirmed() && pe.getOccurrenceInSource() == 0
                        && fdRepo.existsByUser_IdAndBankAndPrincipalAndStartDate(userId, fdBank, pe.getPrincipal(), fdStart)) {
                    throw new ImportRejectedException("A ₹" + pe.getPrincipal() + " FD at " + fdBank + " starting "
                        + fdStart + " is already recorded — accept only if this is a second, separate deposit.");
                }
                FdRequest fdReq = new FdRequest();
                fdReq.setBank(fdBank);
                fdReq.setPrincipal(pe.getPrincipal());
                fdReq.setRate(pe.getRate());
                fdReq.setCompounding(pe.getCompounding() != null ? pe.getCompounding() : "quarterly");
                fdReq.setAutoRenew(false);
                fdReq.setStartDate(fdStart);
                fdReq.setMaturityDate(pe.getMaturityDate());
                fdReq.setProvenance(provenance);
                com.marketai.tracking.dto.FdResponse newFd = trackingService.addFd(userId, fdReq, user);
                // A bank "new FD opened" email is exactly what a renewal looks like from the
                // mailbox's point of view — there is no separate "renewed" notification to key
                // off, so every FD_OPEN is checked against the user's other FDs at the same
                // bank for a maturity/amount match. See TrackingService.detectAndLinkRenewal
                // for the tolerances; an unmatched FD is simply left as a fresh one.
                trackingService.detectAndLinkRenewal(userId, newFd.getId());
                break;
            case RD_OPEN:
                // Same reasoning as FD_OPEN: nothing that drives the maturity maths is defaulted.
                String rdBank = pe.getBank();
                LocalDate rdStart = pe.getStartDate();
                if (pe.getMonthlyAmount() == null || pe.getMonthlyAmount().signum() <= 0) {
                    throw new ImportRejectedException("Recurring deposit" + (rdBank != null ? " at " + rdBank : "")
                        + " has no usable monthly amount.");
                }
                if (rdBank == null || rdBank.isBlank()) {
                    throw new ImportRejectedException("Recurring deposit of ₹" + pe.getMonthlyAmount() + "/month does not name the bank.");
                }
                if (pe.getRate() == null || pe.getRate().signum() <= 0) {
                    throw new ImportRejectedException("Recurring deposit at " + rdBank + " does not state an interest rate.");
                }
                if (rdStart == null) {
                    throw new ImportRejectedException("Recurring deposit at " + rdBank + " does not state a start date.");
                }
                if (pe.getTenureMonths() == null || pe.getTenureMonths() <= 0) {
                    throw new ImportRejectedException("Recurring deposit at " + rdBank + " does not state its tenure.");
                }
                if (!pe.isUserConfirmed() && pe.getOccurrenceInSource() == 0
                        && rdRepo.existsByUser_IdAndBankAndMonthlyAmountAndStartDate(userId, rdBank, pe.getMonthlyAmount(), rdStart)) {
                    throw new ImportRejectedException("A ₹" + pe.getMonthlyAmount() + "/month RD at " + rdBank + " starting "
                        + rdStart + " is already recorded — accept only if this is a second, separate deposit.");
                }
                RdRequest rdReq = new RdRequest();
                rdReq.setBank(rdBank);
                rdReq.setMonthlyAmount(pe.getMonthlyAmount());
                rdReq.setRate(pe.getRate());
                rdReq.setStartDate(rdStart);
                rdReq.setTenureMonths(pe.getTenureMonths());
                rdReq.setProvenance(provenance);
                trackingService.addRd(userId, rdReq, user);
                break;
            case MF_SIP:
            case MF_REDEEM:
                return importMf(userId, user, pe, provenance);
            case DIVIDEND:
                return importDividend(userId, pe, gmailMessageId, lineKey);
            case INCOME:
                return importIncome(userId, pe, gmailMessageId, lineKey);
            case EXPENSE:
                return importExpense(userId, pe, gmailMessageId, lineKey);
            case CARD_BILL:
                applyCardBill(userId, pe, gmailMessageId);
                break;
            case CARD_PAYMENT:
                importCardPayment(userId, pe, gmailMessageId);
                break;
            case CORPORATE_ACTION:
                return importCorporateAction(userId, user, pe, provenance);
            case DEPOSIT_CLOSE:
                return closeDeposit(userId, pe, gmailMessageId);
            case DEPOSIT_INTEREST:
                return importDepositInterest(userId, pe, gmailMessageId, lineKey);
            case REFUND:
                return importRefund(userId, pe, gmailMessageId, lineKey);
            case OWN_TRANSFER:
                return importOwnTransfer(userId, pe, gmailMessageId, lineKey);
            default:
                break;
        }
        return true;
    }

    private boolean importDividend(Long userId, ParsedEmail pe, String gmailMessageId, String lineKey) throws ImportRejectedException {
        LocalDate date = requireDate(pe);
        String company = pe.getSymbol();
        String shortName = company != null ? company.replaceAll("(?i)\\s*(Limited|Ltd\\.?|Industries|Corporation)\\s*", " ").trim() : null;
        String desc = shortName != null ? shortName + " Dividend" : "Dividend";

        // The amount is what was credited; the dividend declared is that plus the TDS withheld.
        BigDecimal tds = pe.getTds() != null && pe.getTds().signum() > 0 ? pe.getTds() : null;
        // Compared on the gross, which is what is stored.
        if (isDuplicateIncome(userId, tds == null ? pe : pe.toBuilder().amount(pe.getAmount().add(tds)).build(),
                date, desc, gmailMessageId, lineKey)) {
            log.debug("Skipping duplicate dividend: {} on {} for ₹{}", desc, date, pe.getAmount());
            return false;
        }
        var matched = portfolioService.findDividendTarget(userId, company, pe.getIsin());
        incomeRepo.save(com.marketai.income.entity.Income.builder()
            .userId(userId)
            .description(desc)
            .amount(tds == null ? pe.getAmount() : pe.getAmount().add(tds))
            .tds(tds)
            .source(com.marketai.income.entity.IncomeSource.DIVIDEND)
            .incomeDate(date)
            .payer(company)
            .holdingId(matched.map(com.marketai.portfolio.entity.Holding::getId).orElse(null))
            .symbol(matched.map(com.marketai.portfolio.entity.Holding::getSymbol).orElse(null))
            .isin(matched.map(com.marketai.portfolio.entity.Holding::getIsin).filter(s -> s != null && !s.isBlank()).orElse(pe.getIsin()))
            .paymentMethod(pe.getPaymentMethod())
            .sourceEmailId(gmailMessageId)
            .sourceFingerprint(lineKey)
            .note("Auto-imported from email")
            .build());
        return true;
    }

    private boolean importIncome(Long userId, ParsedEmail pe, String gmailMessageId, String lineKey) throws ImportRejectedException {
        LocalDate date = requireDate(pe);
        String payer = pe.getMerchant();
        String source = pe.getIncomeSource() != null ? pe.getIncomeSource() : "Other";
        String desc = payer != null ? source + " from " + payer : source;
        if (pe.getSourceDescription() != null && pe.getSourceDescription().length() > desc.length()) {
            desc = pe.getSourceDescription();
        }

        if (isDuplicateIncome(userId, pe, date, desc, gmailMessageId, lineKey)) {
            log.debug("Skipping duplicate income: {} on {} for ₹{}", desc, date, pe.getAmount());
            return false;
        }
        // If this bank credit is settlement proceeds for an in-progress MF redemption, settle the
        // receivable and true up the realised gain rather than booking the payout as income.
        if (redemptionInProgressService != null && pe.getAmount() != null) {
            String narration = (payer != null ? payer : "") + " " + desc;
            if (redemptionInProgressService.trySettleIncomingCredit(userId, pe.getAmount(), date, narration, null).isPresent()) {
                return true;
            }
        }
        incomeRepo.save(com.marketai.income.entity.Income.builder()
            .userId(userId)
            .description(desc)
            .amount(pe.getAmount())
            .source(com.marketai.income.entity.IncomeSource.fromLabel(source))
            .incomeDate(date)
            .payer(payer)
            .paymentMethod(pe.getPaymentMethod())
            .sourceEmailId(gmailMessageId)
            .sourceFingerprint(lineKey)
            .note("Auto-imported from email")
            .build());
        return true;
    }

    private boolean importExpense(Long userId, ParsedEmail pe, String gmailMessageId, String lineKey) throws ImportRejectedException {
        LocalDate date = requireDate(pe);
        String merchant = pe.getMerchant();
        String desc = merchant != null ? merchant
            : (pe.getCategory() != null ? pe.getCategory() + " spend" : "Expense");

        if (isDuplicateExpense(userId, pe, date, merchant, desc, gmailMessageId, lineKey)) {
            log.debug("Skipping duplicate expense: {} on {} for ₹{}", desc, date, pe.getAmount());
            return false;
        }
        if (looksLikeRent(merchant, desc, pe.getCategory())) {
            // Rent has its own ledger (RentSchedule/Rent) so a schedule-generated "Upcoming"
            // placeholder and its real payment stay one row, not a placeholder plus a second
            // Expense row — see RentService.matchOrCreateFromGmail.
            rentService.matchOrCreateFromGmail(userId, pe.getAmount(), date, merchant, gmailMessageId,
                pe.getOccurrenceInSource());
            return true;
        }
        expenseRepo.save(com.marketai.expense.entity.Expense.builder()
            .userId(userId)
            .description(desc)
            .amount(pe.getAmount())
            .category(categoryFor(userId, pe.getCategory(), merchant))
            .expenseDate(date)
            .merchant(merchant)
            .paymentMethod(pe.getPaymentMethod())
            .sourceEmailId(gmailMessageId)
            .sourceFingerprint(lineKey)
            .note(pe.isNeedsCategory()
                ? "Auto-imported from email [needs_category] — the bank gave no payee; categorise it when known"
                : "Auto-imported from email")
            .build());
        return true;
    }

    /** Rent detection is deliberately keyword-based, not a full classifier — a false negative
     *  just means the payment lands as an ordinary Expense (already correct behaviour today),
     *  so this only needs to catch the obvious cases without risking a false positive that
     *  would silently reroute an unrelated expense into the rent ledger. */
    private boolean looksLikeRent(String merchant, String description, String category) {
        return containsRent(merchant) || containsRent(description) || containsRent(category);
    }

    // "rent" as a word: as a substring it matched "Torrent Power", "current" and "parent", and
    // sent those payments to the rent ledger.
    private static final java.util.regex.Pattern RENT_WORD = java.util.regex.Pattern.compile("\\brent\\b", java.util.regex.Pattern.CASE_INSENSITIVE);

    private boolean containsRent(String s) {
        return s != null && RENT_WORD.matcher(s).find();
    }

    /**
     * The merchant's remembered category when the user chose one, else the keyword guess. Never
     * moves money the guess calls a transfer or investment into spending: those stay out of totals.
     */
    private com.marketai.expense.entity.ExpenseCategory categoryFor(Long userId, String label, String merchant) {
        var guess = com.marketai.expense.entity.ExpenseCategory.fromLabel(label);
        if (merchantRules == null || !guess.isSpending()) return guess;
        return merchantRules.categoryFor(userId, merchant).orElse(guess);
    }

    /**
     * Whether this exact line is already booked. Silent only when it provably is:
     *
     * <ul>
     *   <li><b>Same email:</b> rows this email already produced for the same amount and date are
     *       counted against the line's occurrence index (numbered on the same key). The 2nd identical line of a statement
     *       (index 1) is a duplicate only once two such rows exist — so identical lines are each
     *       booked once and a re-sync books none of them again. (This used to be "any row from
     *       this email exists", which dropped every line of a multi-line statement after the
     *       first.)</li>
     *   <li><b>Another email or a manual entry</b> with the same amount, day and merchant is not
     *       proof: two ₹250 coffees at the same café on one day are two transactions. That case
     *       goes to review with the reason instead of being silently dropped.</li>
     * </ul>
     */
    private boolean isDuplicateExpense(Long userId, ParsedEmail pe, LocalDate date, String merchant, String desc,
                                       String gmailMessageId, String lineKey) throws ImportRejectedException {
        BigDecimal amount = pe.getAmount();
        if (amount == null) throw new ImportRejectedException("No amount could be determined for this expense.");
        // Rows this email already produced with this amount and date — expenses and the rent rows
        // that rent-like expenses are routed to — against the line's occurrence index, which
        // EmailLLMParserService numbers on exactly the same key (debit, amount, date).
        long sameEmailSameLine = gmailMessageId == null ? 0
            : rentService.countFromEmail(userId, gmailMessageId, amount, date);
        boolean fromStatement = isStatementSource(pe);
        LocalDate fromDate = fromStatement ? date.minusDays(STATEMENT_DUPLICATE_WINDOW_DAYS) : date;
        LocalDate toDate = fromStatement ? date.plusDays(STATEMENT_DUPLICATE_WINDOW_DAYS) : date;
        com.marketai.expense.entity.Expense otherSource = null;
        int otherSourceCount = 0;
        com.marketai.expense.entity.Expense enteredByHand = null;
        String[] mine = {merchant, desc};
        for (com.marketai.expense.entity.Expense e :
                expenseRepo.findByUserIdAndExpenseDateBetweenOrderByExpenseDateDesc(userId, fromDate, toDate)) {
            if (e.getAmount() == null || e.getAmount().compareTo(amount) != 0) continue;
            if (gmailMessageId != null && gmailMessageId.equals(e.getSourceEmailId())) {
                if (!date.equals(e.getExpenseDate())) continue;
                // Amount and date alone do not make two lines one payment: a clearly different
                // payee in the same email (its body and its statement) is a different one.
                if (!differentParty(merchant, e.getMerchant())) sameEmailSameLine++;
            } else if (com.marketai.common.ledger.PartyNames.anySame(mine, new String[]{e.getMerchant(), e.getDescription()})
                    || (fromStatement && date.equals(e.getExpenseDate()) && !differentParty(merchant, e.getMerchant()))) {
                if (e.getSourceEmailId() == null) {
                    if (enteredByHand == null) enteredByHand = e;
                } else {
                    if (otherSource == null) otherSource = e;
                    otherSourceCount++;
                }
            }
        }
        if (sameEmailSameLine > pe.getOccurrenceInSource()) return true;
        if (fromStatement && !pe.isUserConfirmed() && otherSourceCount > pe.getOccurrenceInSource()) {
            log.debug("Auto-reconciling statement expense ₹{} on {} against existing expense #{}", amount, date,
                otherSource != null ? otherSource.getId() : null);
            return true;
        }
        if (enteredByHand != null && gmailMessageId != null && !pe.isUserConfirmed()) {
            // The user recorded this payment by hand before the email arrived: the email is the
            // evidence for that row, not a second payment. Linked, so the next hand-entered
            // twin is not matched to the same email again.
            enteredByHand.setSourceEmailId(gmailMessageId);
            enteredByHand.setSourceFingerprint(lineKey);
            expenseRepo.save(enteredByHand);
            log.info("Linked email {} to hand-entered expense {}", gmailMessageId, enteredByHand.getId());
            return true;
        }
        if (enteredByHand != null && otherSource == null) otherSource = enteredByHand;
        if (otherSource != null && !pe.isUserConfirmed()) {
            throw new ImportRejectedException("A ₹" + amount + " expense (" + (merchant != null ? merchant : desc) + ") on " + date
                + " is already recorded from another source (expense #" + otherSource.getId()
                + ") — accept only if this is a separate payment.");
        }
        return false;
    }

    /** Both name a counterparty, and not the same one. Unknown on either side is never "different". */
    static boolean differentParty(String a, String b) {
        return a != null && !a.isBlank() && b != null && !b.isBlank()
            && !com.marketai.common.ledger.PartyNames.sameParty(a, b);
    }

    /** Same rules as {@link #isDuplicateExpense}. */
    private boolean isDuplicateIncome(Long userId, ParsedEmail pe, LocalDate date, String desc,
                                      String gmailMessageId, String lineKey) throws ImportRejectedException {
        BigDecimal amount = pe.getAmount();
        if (amount == null) throw new ImportRejectedException("No amount could be determined for this credit.");
        int sameEmailSameLine = 0;
        boolean fromStatement = isStatementSource(pe);
        LocalDate fromDate = fromStatement ? date.minusDays(STATEMENT_DUPLICATE_WINDOW_DAYS) : date;
        LocalDate toDate = fromStatement ? date.plusDays(STATEMENT_DUPLICATE_WINDOW_DAYS) : date;
        com.marketai.income.entity.Income otherSource = null;
        int otherSourceCount = 0;
        com.marketai.income.entity.Income enteredByHand = null;
        String[] mine = {desc, pe.getMerchant(), pe.getSymbol()};
        for (com.marketai.income.entity.Income i :
                incomeRepo.findByUserIdAndIncomeDateBetweenOrderByIncomeDateDesc(userId, fromDate, toDate)) {
            if (i.getAmount() == null || i.getAmount().compareTo(amount) != 0) continue;
            if (gmailMessageId != null && gmailMessageId.equals(i.getSourceEmailId())) {
                if (!date.equals(i.getIncomeDate())) continue;
                // The payer is stored as the company for a dividend, the counterparty otherwise.
                String myPayer = pe.getType() == ParsedEmail.Type.DIVIDEND ? pe.getSymbol() : pe.getMerchant();
                if (!differentParty(myPayer, i.getPayer())) sameEmailSameLine++;
                continue;
            }
            boolean sameParty = com.marketai.common.ledger.PartyNames.anySame(mine,
                new String[]{i.getDescription(), i.getPayer()});
            boolean bothDividends = com.marketai.income.entity.IncomeSource.DIVIDEND == i.getSource()
                && desc != null && desc.toLowerCase().contains("dividend");
            boolean statementSameDay = fromStatement && date.equals(i.getIncomeDate())
                && !differentParty(pe.getMerchant(), i.getPayer());
            if (!(sameParty || bothDividends || statementSameDay)) continue;
            if (i.getSourceEmailId() == null) {
                if (enteredByHand == null) enteredByHand = i;
            } else {
                if (otherSource == null) otherSource = i;
                otherSourceCount++;
            }
        }
        if (sameEmailSameLine > pe.getOccurrenceInSource()) return true;
        if (fromStatement && !pe.isUserConfirmed() && otherSourceCount > pe.getOccurrenceInSource()) {
            log.debug("Auto-reconciling statement credit ₹{} on {} against existing income #{}", amount, date,
                otherSource != null ? otherSource.getId() : null);
            return true;
        }
        if (enteredByHand != null && gmailMessageId != null && !pe.isUserConfirmed()) {
            // See isDuplicateExpense: the email is the evidence for the hand-entered row.
            enteredByHand.setSourceEmailId(gmailMessageId);
            enteredByHand.setSourceFingerprint(lineKey);
            incomeRepo.save(enteredByHand);
            log.info("Linked email {} to hand-entered income {}", gmailMessageId, enteredByHand.getId());
            return true;
        }
        if (enteredByHand != null && otherSource == null) otherSource = enteredByHand;
        if (otherSource != null && !pe.isUserConfirmed()) {
            throw new ImportRejectedException("A ₹" + amount + " credit (" + otherSource.getDescription() + ") on " + date
                + " is already recorded from another source (income #" + otherSource.getId()
                + ") — accept only if this is a separate credit.");
        }
        return false;
    }

    /** The transaction's own date. Never "today": a guessed date books the item into the wrong
     *  month and defeats every date-based duplicate check. */
    private static LocalDate requireDate(ParsedEmail pe) throws ImportRejectedException {
        if (pe.getTradeDate() == null) {
            throw new ImportRejectedException("No transaction date could be determined for this item.");
        }
        return pe.getTradeDate();
    }

    /**
     * A statement is booked as an immutable {@link com.marketai.card.entity.CardStatement} row
     * — never overwritten — so a later bill doesn't erase the history a
     * {@link com.marketai.card.service.CardReconciliationService} needs to explain a prior
     * cycle. {@code CreditCard.currentDue}/{@code currentDueDate} are still updated too, purely
     * as a cheap "what's due right now" cache for the existing card-list UI; the statement row,
     * not this cache, is the source of truth for reconciliation and history.
     */
    private void applyCardBill(Long userId, ParsedEmail pe, String gmailMessageId) throws ImportRejectedException {
        com.marketai.card.entity.CreditCard card = findCard(userId, pe);
        // Previously returned quietly — and the caller then wrote the fingerprint, so the bill was
        // marked imported and never retried even after the card was added. Now nothing is written
        // and the item waits in review, where accepting it after adding the card books it.
        if (card == null) {
            // The card page offers to add a card seen here, so the bill can be accepted once it is.
            if (detectedCards != null) detectedCards.noteCard(userId, pe.getBank(), pe.getCardLast4());
            throw new ImportRejectedException("No saved credit card matches this bill"
                + (pe.getCardLast4() != null ? " (card ending " + pe.getCardLast4() + ")" : "")
                + (pe.getBank() != null ? " from " + pe.getBank() : "")
                + " — add the card, or several cards from this issuer need the last 4 digits to tell them apart.");
        }

        // CardStatement.totalDue is NOT NULL, and every other import path (FD, RD) already
        // refuses an unusable amount with a REJECTED log. Without the same guard here, a bill
        // whose amount regex missed — a new issuer template — failed the not-null constraint,
        // and because the transaction rolls back the fingerprint row too, the same message was
        // retried and failed identically on every subsequent sync: a permanent, self-repeating
        // sync failure instead of one skipped item.
        if (pe.getAmount() == null || pe.getAmount().signum() <= 0) {
            throw new ImportRejectedException("Credit card bill for " + card.getName() + " has no usable amount due.");
        }

        // The document's own internal redundancy is the strongest available check on a
        // statement figure — far stronger than the extractor's own confidence, because a
        // misread digit almost always breaks the identity the statement itself asserts. Only
        // run it when every operand was actually found; a statement template that omits the
        // cycle debit/credit breakdown simply isn't checked, rather than treated as a failure.
        //
        // ArithmeticValidator.statementBalances(opening, credits, debits, closing) models a bank
        // account, where a credit INCREASES the balance and a debit DECREASES it. A credit card
        // is the opposite polarity: a purchase (cycleDebits) INCREASES what is owed, and a
        // payment (cycleCredits) DECREASES it. So the card's "purchases" fill the generic
        // method's "credits" slot and its "payments" fill the "debits" slot — previous +
        // purchases − payments = new due is the same identity, just relabelled for debt instead
        // of a balance.
        Boolean arithmeticMismatch = null;
        String arithmeticMismatchDetail = null;
        if (pe.getPreviousBalance() != null && pe.getCycleCredits() != null
                && pe.getCycleDebits() != null) {
            com.marketai.document.confidence.ArithmeticValidator.Check check =
                com.marketai.document.confidence.ArithmeticValidator.statementBalances(
                    pe.getPreviousBalance(), pe.getCycleDebits(), pe.getCycleCredits(), pe.getAmount());
            arithmeticMismatch = !check.passed();
            arithmeticMismatchDetail = check.detail();
            if (arithmeticMismatch) {
                log.warn("Card statement arithmetic mismatch for card {} (source {}): {}",
                    card.getName(), gmailMessageId, check.detail());
            }
        }

        cardStatementRepo.save(com.marketai.card.entity.CardStatement.builder()
            .cardId(card.getId())
            .userId(userId)
            .statementDate(pe.getStatementDate())
            .dueDate(pe.getDueDate())
            .totalDue(pe.getAmount())
            .minimumDue(pe.getMinimumDue())
            .previousBalance(pe.getPreviousBalance())
            .arithmeticMismatch(arithmeticMismatch)
            .arithmeticMismatchDetail(arithmeticMismatchDetail)
            .sourceEmailId(gmailMessageId)
            .build());

        // "What's due right now" must not regress when an older bill is backfilled. The statement
        // row above is the source of truth and keeps every cycle; this cache should only ever move
        // forward, so a statement older than the one already cached leaves it alone.
        boolean isNewerCycle = card.getCurrentDueDate() == null || pe.getDueDate() == null
            || !pe.getDueDate().isBefore(card.getCurrentDueDate());
        if (isNewerCycle) {
            card.setCurrentDue(pe.getAmount());
            card.setCurrentDueDate(pe.getDueDate());
            cardRepo.save(card);
        } else {
            log.debug("Backfilled older statement for card {} — leaving the current-due cache at {}",
                card.getName(), card.getCurrentDueDate());
        }
    }

    /**
     * A payment confirmation is booked as an immutable {@link com.marketai.card.entity.CardPayment}
     * fact. {@code cardId} is left null when no saved card matches — the row is not dropped,
     * just parked unreconciled, so a payment for a card the user hasn't added yet is not lost.
     * This never touches any balance directly: {@code CardReconciliationService} derives
     * outstanding/paid status by walking statements and payments together at read time.
     */
    private void importCardPayment(Long userId, ParsedEmail pe, String gmailMessageId) throws ImportRejectedException {
        // Never "today": a payment booked on the day it was imported lands in the wrong card
        // cycle and can't be matched against the statement it settled.
        LocalDate paidOn = pe.getPaymentDate() != null ? pe.getPaymentDate() : pe.getTradeDate();
        if (paidOn == null) {
            throw new ImportRejectedException("The card payment's date isn't stated — confirm the date to record it.");
        }
        com.marketai.card.entity.CreditCard card = findCard(userId, pe);
        if (card == null && detectedCards != null) {
            try { detectedCards.noteCard(userId, pe.getBank(), pe.getCardLast4()); }
            catch (RuntimeException e) { log.debug("Could not note detected card: {}", e.getMessage()); }
        }
        com.marketai.card.entity.CardPaymentStatus status =
            "REVERSED".equalsIgnoreCase(pe.getPaymentStatus())
                ? com.marketai.card.entity.CardPaymentStatus.REVERSED
                : com.marketai.card.entity.CardPaymentStatus.CONFIRMED;

        cardPaymentRepo.save(com.marketai.card.entity.CardPayment.builder()
            .cardId(card != null ? card.getId() : null)
            .userId(userId)
            .amount(pe.getAmount())
            .paymentDate(paidOn)
            .referenceNumber(pe.getPaymentReference())
            .status(status)
            .sourceEmailId(gmailMessageId)
            .build());
    }

    /**
     * Keeps the figures a card statement states, against the card they belong to. Unlike
     * {@link #applyCardBill} it changes nothing on the card itself: the person applies the
     * statement from the card's page. Returns false when nothing was kept — no card matches
     * (several from one issuer need the last 4 digits), or this email's statement is already on file.
     */
    public boolean recordCardStatement(Long userId, com.marketai.card.service.CardStatementFacts f, String gmailMessageId) {
        // ₹0 (nothing spent, or paid in full) and a credit balance are statements too, and are kept.
        if (f == null || f.totalDue() == null) return false;
        if (cardStatementRepo.existsByUserIdAndSourceEmailId(userId, gmailMessageId)) return false;
        com.marketai.card.entity.CreditCard card = findCard(userId, f.cardLast4(), f.issuer());
        if (card == null) {
            log.info("Card statement in {} matches no single saved card (issuer {}, last4 {})", gmailMessageId, f.issuer(), f.cardLast4());
            // Kept, not dropped: the card page asks the user to add or link the card, and the
            // statement is filed onto it then.
            if (detectedCards != null) detectedCards.holdStatement(userId, f, gmailMessageId);
            return false;
        }
        if (statementIngest != null) return statementIngest.file(userId, card, f, gmailMessageId) != null;
        cardStatementRepo.save(com.marketai.card.entity.CardStatement.builder()
            .cardId(card.getId()).userId(userId)
            .statementDate(f.statementDate()).dueDate(f.dueDate())
            .totalDue(f.totalDue()).minimumDue(f.minimumDue()).previousBalance(f.previousBalance())
            .creditLimit(f.creditLimit()).availableLimit(f.availableLimit())
            .cardLastFour(f.cardLast4()).flagsJson(f.flagsJson())
            .sourceEmailId(gmailMessageId).build());
        return true;
    }

    // Optional so the importer's many unit tests, which build it by hand, need not supply them.
    private com.marketai.card.service.DetectedCardService detectedCards;
    private com.marketai.card.service.CardStatementIngestService statementIngest;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setDetectedCards(com.marketai.card.service.DetectedCardService s) { this.detectedCards = s; }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setStatementIngest(com.marketai.card.service.CardStatementIngestService s) { this.statementIngest = s; }

    private com.marketai.card.entity.CreditCard findCard(Long userId, ParsedEmail pe) {
        return findCard(userId, pe.getCardLast4(), pe.getBank());
    }

    private com.marketai.card.entity.CreditCard findCard(Long userId, String last4, String bank) {
        List<com.marketai.card.entity.CreditCard> matches = new ArrayList<>();
        if (last4 != null) {
            matches = cardRepo.findByUserIdAndLastFour(userId, last4);
        }
        if (matches.isEmpty() && bank != null) {
            matches = cardRepo.findByUserIdAndIssuerIgnoreCase(userId, bank);
        }
        if (matches.isEmpty() && bank != null) {
            // "HDFC Bank" on a statement, "HDFC" on the saved card.
            String b = bank.toLowerCase().replaceAll("[^a-z0-9]", "");
            matches = cardRepo.findByUserIdOrderByCreatedAtDesc(userId).stream()
                .filter(c -> c.getIssuer() != null && !c.getIssuer().isBlank()
                    && b.contains(c.getIssuer().toLowerCase().replaceAll("[^a-z0-9]", "")))
                .toList();
        }
        // With two cards from one issuer and no last-4 to tell them apart, picking the first
        // would attach the bill or payment to whichever card happened to be saved first.
        return matches.size() == 1 ? matches.get(0) : null;
    }

    /* ── Corporate actions ───────────────────────────────────── */

    private boolean importCorporateAction(Long userId, User user, ParsedEmail pe,
                                          com.marketai.common.ledger.Provenance provenance) throws Exception {
        String action = pe.getCorporateAction();
        LocalDate date = requireDate(pe);
        Portfolio portfolio = getOrCreatePortfolio(userId, user);
        String symbol = equitySymbol(pe.getSymbol(), pe.getExchange());
        PortfolioService.CorporateActionResult result;
        try {
            result = switch (action == null ? "" : action) {
                case "SPLIT" -> portfolioService.recordSplit(portfolio.getId(), symbol, pe.getRatioFrom(), pe.getRatioTo(), date, provenance);
                case "BONUS" -> portfolioService.recordBonus(portfolio.getId(), symbol, pe.getRatioFrom(), pe.getRatioTo(),
                    pe.getUnits(), date, provenance);
                case "MERGER" -> portfolioService.recordMerger(portfolio.getId(), symbol,
                    equitySymbol(pe.getNewSymbol(), pe.getExchange()), pe.getRatioFrom(), pe.getRatioTo(), date, provenance);
                default -> throw new ImportRejectedException("The corporate action (" + action + ") could not be recorded automatically.");
            };
        } catch (IllegalArgumentException e) {
            throw new ImportRejectedException(e.getMessage());
        }
        log.info("Corporate action for user {}: {}", userId, result.detail());
        return result.booked();
    }

    private static String equitySymbol(String raw, String exchange) {
        if (raw == null || raw.isBlank()) return null;
        String s = raw.trim().toUpperCase();
        if (s.endsWith(".NS") || s.endsWith(".BO")) return s;
        return s + ("BSE".equalsIgnoreCase(exchange) ? ".BO" : ".NS");
    }

    /* ── Deposits ────────────────────────────────────────────── */

    /**
     * A maturity or premature-closure payout closes the one open deposit it belongs to, on the
     * bank's figures. It never creates a record of its own: the principal was already counted
     * while the deposit was open, and only the excess paid out is interest.
     */
    private boolean closeDeposit(Long userId, ParsedEmail pe, String gmailMessageId) throws ImportRejectedException {
        LocalDate date = requireDate(pe);
        BigDecimal paid = pe.getAmount();
        if (paid == null || paid.signum() <= 0) {
            throw new ImportRejectedException("The deposit payout amount could not be read.");
        }
        boolean rd = "RD".equalsIgnoreCase(pe.getInstrumentKind());
        String bank = pe.getBank();
        String what = (rd ? "RD" : "FD") + " payout of ₹" + paid.toPlainString() + (bank != null ? " from " + bank : "");
        if (rd) {
            List<com.marketai.tracking.entity.RecurringDeposit> open = new ArrayList<>();
            boolean closedOnTheseFigures = false;
            for (var d : rdRepo.findByUserIdOrderByCreatedAtDesc(userId)) {
                if (!com.marketai.common.ledger.PartyNames.sameParty(bank, d.getBank())) continue;
                if (isClosed(d.getStatus())) {
                    closedOnTheseFigures |= sameClosure(d.getMaturityAmount(), d.getClosedDate(), paid, date);
                    continue;
                }
                open.add(d);
            }
            // Only when nothing open could take it: a second identical deposit at the same bank
            // must be closed, not mistaken for the first one's payout.
            if (open.isEmpty() && closedOnTheseFigures) return false;
            var target = single(open, what, "recurring deposit");
            closeOrDuplicate(() -> trackingService.closeRd(target.getId(), userId, paid, pe.getTds(), date, gmailMessageId));
            return true;
        }
        List<com.marketai.tracking.entity.FixedDeposit> open = new ArrayList<>();
        boolean closedOnTheseFigures = false;
        for (var d : fdRepo.findByUserIdOrderByCreatedAtDesc(userId)) {
            if (!com.marketai.common.ledger.PartyNames.sameParty(bank, d.getBank())) continue;
            if (isClosed(d.getStatus())) {
                boolean principalFits = pe.getPrincipal() == null || d.getPrincipal() == null || d.getPrincipal().compareTo(pe.getPrincipal()) == 0;
                closedOnTheseFigures |= principalFits && sameClosure(d.getMaturityAmount(), d.getClosedDate(), paid, date);
                continue;
            }
            // The principal, when the advice states it, tells two deposits at one bank apart;
            // a payout smaller than the principal can't belong to that deposit.
            if (pe.getPrincipal() != null && d.getPrincipal() != null && d.getPrincipal().compareTo(pe.getPrincipal()) != 0) continue;
            if (pe.getPrincipal() == null && d.getPrincipal() != null && paid.add(nz(pe.getTds())).compareTo(d.getPrincipal()) < 0) continue;
            open.add(d);
        }
        if (open.size() > 1 && pe.getPrincipal() == null) {
            // Several open deposits at the bank: the one due soonest before the payout is the
            // likeliest, but that is a guess — only an exact maturity-date match is taken.
            List<com.marketai.tracking.entity.FixedDeposit> onDate = open.stream()
                .filter(d -> date.equals(d.getMaturityDate())).toList();
            if (onDate.size() == 1) open = onDate;
        }
        if (open.isEmpty() && closedOnTheseFigures) return false;
        if (open.isEmpty() && pe.isAssumeOpening()) {
            return bookUntrackedDepositPayout(userId, pe, date, paid, what, gmailMessageId);
        }
        var target = single(open, what, "fixed deposit");
        closeOrDuplicate(() -> trackingService.closeFd(target.getId(), userId, paid, pe.getTds(), date, gmailMessageId));
        return true;
    }

    /**
     * A payout from a deposit the app never tracked, once no deposit advice has turned up to match
     * it: the money did reach the bank, so it is recorded as a credit — but under UNMATCHED_SALE,
     * which every income total leaves out, because its principal is the user's own money coming back
     * and its interest is unknown. Adding the deposit later splits the two properly.
     */
    private boolean bookUntrackedDepositPayout(Long userId, ParsedEmail pe, LocalDate date, BigDecimal paid, String what,
                                               String gmailMessageId) throws ImportRejectedException {
        String desc = "FD payout" + (pe.getBank() != null ? " from " + pe.getBank() : "") + " (deposit not tracked)";
        if (isDuplicateIncome(userId, pe.toBuilder().amount(paid).build(), date, desc, gmailMessageId, null)) return false;
        incomeRepo.save(com.marketai.income.entity.Income.builder()
            .userId(userId)
            .description(desc)
            .payer(pe.getBank())
            .amount(paid)
            .source(com.marketai.income.entity.IncomeSource.UNMATCHED_SALE)
            .incomeDate(date)
            .sourceEmailId(gmailMessageId)
            .note("[fd_maturity] " + what + " credited to the bank. No deposit of this bank matched it, so principal and "
                + "interest are not split and it is kept out of income totals; add the FD to split them.")
            .build());
        return true;
    }

    /** A deposit already closed with this payout on this day: the advice has been recorded. */
    private static boolean sameClosure(BigDecimal closedAmount, LocalDate closedOn, BigDecimal paid, LocalDate date) {
        return closedAmount != null && closedAmount.compareTo(paid) == 0 && (closedOn == null || closedOn.equals(date));
    }

    private static boolean isClosed(String status) {
        return "CLOSED".equalsIgnoreCase(status) || "MATURED_RENEWED".equalsIgnoreCase(status);
    }

    private static BigDecimal nz(BigDecimal v) { return v == null ? BigDecimal.ZERO : v; }

    private static <T> T single(List<T> candidates, String what, String kind) throws ImportRejectedException {
        if (candidates.isEmpty()) {
            throw new ImportRejectedException(what + " — no open " + kind + " at that bank matches it. "
                + "Add the deposit (or close it by hand) so the principal and interest are split correctly.");
        }
        if (candidates.size() > 1) {
            throw new ImportRejectedException(what + " — " + candidates.size() + " open " + kind
                + "s at that bank could be the one that paid out; close the right one by hand.");
        }
        return candidates.get(0);
    }

    private interface Closer { void run(); }

    /** Already closed (by hand, or by a renewal) means its interest is already booked. */
    private static void closeOrDuplicate(Closer c) throws ImportRejectedException {
        try {
            c.run();
        } catch (org.springframework.web.server.ResponseStatusException e) {
            throw new ImportRejectedException(e.getReason() != null ? e.getReason() : "The deposit could not be closed.");
        }
    }

    /**
     * Interest paid out by a deposit during its term, or TDS withheld from it. Booked gross, with
     * the TDS beside it: the TDS is tax already paid, not money that vanished. A TDS-only advice
     * is attached to the interest it was withheld from when that is on record.
     */
    private boolean importDepositInterest(Long userId, ParsedEmail pe, String gmailMessageId, String lineKey)
            throws ImportRejectedException {
        LocalDate date = requireDate(pe);
        String bank = pe.getBank();
        String kind = "RD".equalsIgnoreCase(pe.getInstrumentKind()) ? "RD" : "FD";
        BigDecimal tds = pe.getTds() != null && pe.getTds().signum() > 0 ? pe.getTds() : null;
        if (pe.getAmount() == null) {
            if (tds == null) throw new ImportRejectedException("The deposit interest amount could not be read.");
            for (var i : incomeRepo.findByUserIdAndSourceAndIncomeDateBetweenOrderByIncomeDateDesc(userId,
                    com.marketai.income.entity.IncomeSource.INTEREST, date.minusDays(45), date.plusDays(45))) {
                // Only interest from the same bank: equal TDS at another bank is a different advice.
                boolean sameBank = bank != null && com.marketai.common.ledger.PartyNames.anySame(
                    new String[]{bank}, new String[]{i.getPayer(), i.getDescription()});
                if (!sameBank) continue;
                if (i.getTds() != null && i.getTds().compareTo(tds) == 0) return false; // already attached
                if (i.getTds() == null) {
                    i.setTds(tds);
                    i.setAmount(i.getAmount().add(tds)); // the credit was net; interest earned is gross
                    i.setNote(truncate((i.getNote() == null ? "" : i.getNote() + " ") + "TDS ₹" + tds + " added from a later advice.", 500));
                    incomeRepo.save(i);
                    return true;
                }
            }
            throw new ImportRejectedException("TDS of ₹" + tds.toPlainString() + " was withheld from " + kind + " interest"
                + (bank != null ? " at " + bank : "") + ", but the interest it came from isn't on record yet.");
        }
        BigDecimal gross = pe.getAmount().add(tds != null ? tds : BigDecimal.ZERO);
        String desc = kind + " interest" + (bank != null ? " — " + bank : "");
        if (isDuplicateIncome(userId, pe.toBuilder().amount(gross).build(), date, desc, gmailMessageId, lineKey)) {
            return false;
        }
        incomeRepo.save(com.marketai.income.entity.Income.builder()
            .userId(userId)
            .description(desc)
            .amount(gross)
            .tds(tds)
            .source(com.marketai.income.entity.IncomeSource.INTEREST)
            .incomeDate(date)
            .payer(bank)
            .sourceEmailId(gmailMessageId)
            .sourceFingerprint(lineKey)
            .note("Auto-imported from email" + (tds != null ? " — credited ₹" + pe.getAmount() + " after TDS ₹" + tds : ""))
            .build());
        return true;
    }

    /* ── Refunds and own-account transfers ───────────────────── */

    /** Not scored by {@link TransactionMatchScorer}, but just as able to repeat identically. */
    static final java.util.Set<ParsedEmail.Type> REPEATABLE_CASH_TYPES = java.util.EnumSet.of(
        ParsedEmail.Type.REFUND, ParsedEmail.Type.OWN_TRANSFER, ParsedEmail.Type.DEPOSIT_INTEREST);

    static final int REFUND_LOOKBACK_DAYS = 120;

    private static final java.util.regex.Pattern FEE_TAX_REVERSAL = java.util.regex.Pattern.compile(
        "(?i)\\b(igst|sgst|cgst|gst)\\b.*revers|\\btax\\s*[-–]?\\s*revers|\\bfee\\s*[-–]?\\s*revers|"
            + "\\bwaiver\\b|\\bsurcharge\\s*(?:revers|waiv)|\\binterest\\s*(?:revers|waiv)|"
            + "\\bfinance\\s*charge.*revers|\\blate\\s*fee.*revers|\\boverlimit.*revers|"
            + "revers(?:al|ed)\\s+of\\s+(?:fee|tax|gst|charges?|interest|surcharge)");

    private static final java.util.regex.Pattern CREDIT_CARD_PAYMENT_METHOD = java.util.regex.Pattern.compile(
        "(?i)credit\\s*card|\\bcc\\b|regalia|infinia|millennia|diners|amex|wealth\\s+credit|sapphiro|rubyx|coral|magnus");

    /** Bank fee/tax/GST/interest/surcharge reversals and waivers — never matched to a merchant purchase. */
    static boolean isFeeOrTaxReversal(String merchant, String description) {
        String text = ((merchant == null ? "" : merchant + " ") + (description == null ? "" : description)).trim();
        return !text.isEmpty() && FEE_TAX_REVERSAL.matcher(text).find();
    }

    /** A credit-card statement credit (e.g. UPICC/CR gpayref, cashback, merchant credit) whose prior purchase may not carry the same narration. */
    static boolean isCreditCardStatementCredit(ParsedEmail pe) {
        return pe != null && isStatementSource(pe)
            && pe.getPaymentMethod() != null && CREDIT_CARD_PAYMENT_METHOD.matcher(pe.getPaymentMethod()).find();
    }

    /**
     * A refund reduces the spend it reverses. It is booked as a negative expense in that
     * purchase's category, linked to it, so the purchase itself is never edited and both rows
     * stay traceable to their emails. Fee/tax/GST/interest/surcharge reversals and credit-card
     * statement credits are booked directly as negative expenses without requiring a prior
     * merchant purchase; plain bank refunds with no matching purchase still go to review.
     */
    private boolean importRefund(Long userId, ParsedEmail pe, String gmailMessageId, String lineKey)
            throws ImportRejectedException {
        LocalDate date = requireDate(pe);
        BigDecimal amount = pe.getAmount();
        if (amount == null || amount.signum() <= 0) throw new ImportRejectedException("The refund amount could not be read.");
        String merchant = pe.getMerchant();
        if (merchant == null || merchant.isBlank()) {
            throw new ImportRejectedException("A refund of ₹" + amount.toPlainString() + " on " + date
                + " doesn't say who it is from, so it can't be matched to the purchase it reverses.");
        }
        BigDecimal negative = amount.negate();
        boolean feeOrTax = isFeeOrTaxReversal(merchant, pe.getSourceDescription());
        String descPrefix = feeOrTax ? "Fee/Tax Reversal — " : "Refund — ";
        if (isDuplicateExpense(userId, pe.toBuilder().amount(negative).build(), date, merchant, descPrefix + merchant,
                gmailMessageId, lineKey)) {
            return false;
        }
        if (feeOrTax) {
            expenseRepo.save(com.marketai.expense.entity.Expense.builder()
                .userId(userId)
                .description(truncate("Fee/Tax Reversal — " + merchant, 255))
                .amount(negative)
                .category(com.marketai.expense.entity.ExpenseCategory.BANK_CHARGES)
                .expenseDate(date)
                .merchant(merchant)
                .paymentMethod(pe.getPaymentMethod())
                .sourceEmailId(gmailMessageId)
                .sourceFingerprint(lineKey)
                .note("Fee/tax reversal credit — auto-imported from email")
                .build());
            return true;
        }
        com.marketai.expense.entity.Expense original = null;
        for (com.marketai.expense.entity.Expense e : expenseRepo.findByUserIdAndExpenseDateBetweenOrderByExpenseDateDesc(
                userId, date.minusDays(REFUND_LOOKBACK_DAYS), date)) {
            if (e.getAmount() == null || e.getAmount().signum() <= 0 || e.getRefundOfExpenseId() != null) continue;
            if (e.getCategory() == com.marketai.expense.entity.ExpenseCategory.ACCOUNT_TRANSFER) continue;
            if (!com.marketai.common.ledger.PartyNames.anySame(new String[]{merchant},
                    new String[]{e.getMerchant(), e.getDescription()})) continue;
            BigDecimal refundedSoFar = expenseRepo.findByRefundOfExpenseId(e.getId()).stream()
                .map(r -> r.getAmount() == null ? BigDecimal.ZERO : r.getAmount().negate())
                .reduce(BigDecimal.ZERO, BigDecimal::add);
            if (e.getAmount().subtract(refundedSoFar).compareTo(amount) < 0) continue;
            // An exact-amount purchase beats a larger one (a full refund of that order), and the
            // most recent beats an older one — the list is newest first.
            if (original == null || (e.getAmount().compareTo(amount) == 0 && original.getAmount().compareTo(amount) != 0)) {
                original = e;
            }
        }
        if (original == null) {
            if (isCreditCardStatementCredit(pe)) {
                expenseRepo.save(com.marketai.expense.entity.Expense.builder()
                    .userId(userId)
                    .description(truncate("Card Credit — " + merchant, 255))
                    .amount(negative)
                    .category(com.marketai.expense.entity.ExpenseCategory.UNCATEGORIZED)
                    .expenseDate(date)
                    .merchant(merchant)
                    .paymentMethod(pe.getPaymentMethod())
                    .sourceEmailId(gmailMessageId)
                    .sourceFingerprint(lineKey)
                    .note("Credit card statement credit — auto-imported from email")
                    .build());
                return true;
            }
            throw new ImportRejectedException("A refund of ₹" + amount.toPlainString() + " from " + merchant + " on " + date
                + " matches no purchase from " + merchant + " of at least that amount in the previous "
                + REFUND_LOOKBACK_DAYS + " days, so it was not booked. It will be retried automatically when the statement containing that purchase arrives.");
        }
        expenseRepo.save(com.marketai.expense.entity.Expense.builder()
            .userId(userId)
            .description("Refund — " + (original.getDescription() != null ? original.getDescription() : merchant))
            .amount(negative)
            .category(original.getCategory())
            .expenseDate(date)
            .merchant(original.getMerchant() != null ? original.getMerchant() : merchant)
            .paymentMethod(pe.getPaymentMethod() != null ? pe.getPaymentMethod() : original.getPaymentMethod())
            .planCategoryOverride(original.getPlanCategoryOverride())
            .refundOfExpenseId(original.getId())
            .sourceEmailId(gmailMessageId)
            .sourceFingerprint(lineKey)
            .note(truncate("Refund of the ₹" + original.getAmount() + " purchase on " + original.getExpenseDate()
                + " — auto-imported from email", 500))
            .build());
        return true;
    }

    static final int TRANSFER_PAIR_DAYS = 3;

    /**
     * Money moved between the user's own accounts is neither spending nor income. The outgoing
     * leg is kept as an account transfer (visible, excluded from spend); the incoming leg is the
     * same money arriving, so it is matched to that outgoing leg rather than booked again.
     */
    private boolean importOwnTransfer(Long userId, ParsedEmail pe, String gmailMessageId, String lineKey)
            throws ImportRejectedException {
        LocalDate date = requireDate(pe);
        BigDecimal amount = pe.getAmount();
        if (amount == null || amount.signum() <= 0) throw new ImportRejectedException("The transfer amount could not be read.");
        if (!Boolean.TRUE.equals(pe.getIncoming())) {
            String desc = "Transfer to own account" + (pe.getMerchant() != null ? " — " + pe.getMerchant() : "");
            if (isDuplicateExpense(userId, pe, date, pe.getMerchant(), desc, gmailMessageId, lineKey)) return false;
            expenseRepo.save(com.marketai.expense.entity.Expense.builder()
                .userId(userId)
                .description(desc)
                .amount(amount)
                .category(com.marketai.expense.entity.ExpenseCategory.ACCOUNT_TRANSFER)
                .expenseDate(date)
                .merchant(pe.getMerchant())
                .paymentMethod(pe.getPaymentMethod())
                .sourceEmailId(gmailMessageId)
                .sourceFingerprint(lineKey)
                .note("Own-account transfer — not spending. Auto-imported from email")
                .build());
            return true;
        }
        for (com.marketai.expense.entity.Expense e : expenseRepo.findByUserIdAndExpenseDateBetweenOrderByExpenseDateDesc(
                userId, date.minusDays(TRANSFER_PAIR_DAYS), date.plusDays(TRANSFER_PAIR_DAYS))) {
            if (e.getCategory() != com.marketai.expense.entity.ExpenseCategory.ACCOUNT_TRANSFER) continue;
            if (e.getAmount() == null || e.getAmount().compareTo(amount) != 0) continue;
            String arrived = "Arrived " + date + (pe.getPaymentMethod() != null ? " in " + pe.getPaymentMethod() : "") + ".";
            if (e.getNote() != null && e.getNote().contains(arrived)) return false; // already paired
            e.setNote(truncate((e.getNote() == null ? "" : e.getNote() + " ") + arrived, 500));
            expenseRepo.save(e);
            log.info("Paired incoming own-account transfer of ₹{} with outgoing leg {}", amount, e.getId());
            return false;
        }
        throw new ImportRejectedException("₹" + amount.toPlainString() + " arrived on " + date
            + " from one of your own accounts, but the matching outgoing transfer isn't recorded. Nothing was booked — "
            + "it is not income. Dismiss this if the sending account isn't tracked here.");
    }


    private record PricedNav(BigDecimal nav, LocalDate navDate) { }

    /** The NAV AMFI published for the request's day (or the next business day), when it is known. */
    private java.util.Optional<PricedNav> publishedNav(ParsedEmail pe) {
        return publishedNav(pe, null, pe.getTradeDate());
    }

    /** As above, for a fund whose scheme code is already known (a held fund) and a chosen day. */
    private java.util.Optional<PricedNav> publishedNav(ParsedEmail pe, String knownCode, LocalDate day) {
        if (navHistory == null || day == null || (knownCode == null && (schemeLinks == null || pe.getFundName() == null))) {
            return java.util.Optional.empty();
        }
        try {
            java.util.Optional<String> code = knownCode != null ? java.util.Optional.of(knownCode)
                : confirmedFolios != null && confirmedFolios.matches(pe.getFolio(), pe.getFundName()) ? schemeLinks.resolveSameScheme(pe.getFundName())
                : schemeLinks.resolveSchemeCodeByFundName(pe.getFundName());
            return code.flatMap(c -> navHistory.navApplicableOn(c, day, 5))
                .map(h -> new PricedNav(h.getNav(), h.getDate()));
        } catch (RuntimeException e) {
            log.debug("No published NAV for '{}' on {}: {}", pe.getFundName(), pe.getTradeDate(), e.getMessage());
            return java.util.Optional.empty();
        }
    }

    private Portfolio getOrCreatePortfolio(Long userId, User user) throws Exception {
        List<Portfolio> portfolios = portfolioService.getUserPortfolios(userId);
        if (!portfolios.isEmpty()) return portfolios.get(0);
        return portfolioService.createPortfolio(userId, "My Portfolio", "Auto-created");
    }

    /**
     * The portfolio a trade from {@code broker} is booked in: the one named after that broker
     * ("Mirae Asset" for m.Stock), else the only portfolio when it isn't named after another
     * broker, else a new one for this broker. Every trade used to go into the first portfolio,
     * so an Upstox trade could be added to a Mirae holding of the same stock.
     */
    private Portfolio portfolioForBroker(Long userId, String broker) throws Exception {
        List<Portfolio> portfolios = portfolioService.getUserPortfolios(userId);
        if (broker == null) {
            return portfolios.isEmpty() ? portfolioService.createPortfolio(userId, "My Portfolio", "Auto-created") : portfolios.get(0);
        }
        for (Portfolio p : portfolios) if (PortfolioService.sameBroker(p.getName(), broker)) return p;
        if (portfolios.size() == 1 && !namesABroker(portfolios.get(0).getName())) return portfolios.get(0);
        return portfolioService.createPortfolio(userId, broker, "Trades from " + broker + " emails");
    }

    private static boolean namesABroker(String name) {
        for (String b : List.of("Zerodha", "Groww", "Upstox", "Angel One", "ICICI Direct", "Mirae Asset", "Dhan", "Kotak Securities"))
            if (PortfolioService.sameBroker(name, b)) return true;
        return false;
    }

    private boolean importTrade(Long userId, User user, ParsedEmail pe, com.marketai.common.ledger.Provenance provenance) throws Exception {
        // A trade is only a trade if it has a symbol, a quantity and a price. Each of these was
        // previously used unchecked:
        //
        //   - `pe.getSymbol() + ".NS"` on a null symbol produced the literal string "null.NS"
        //     and created a holding under it — a fabricated position that then took part in
        //     ledger replay like any other.
        //   - `BigDecimal.valueOf(pe.getQuantity())` unboxes an Integer, so a null quantity threw
        //     NullPointerException out of the middle of the import and abandoned the message.
        //   - `pe.getPrice()` was dereferenced further down the same path.
        //
        // Parsers return best-effort output from messy email; validating it here is what keeps
        // that best-effort quality from becoming a ledger entry.
        if (pe.getSymbol() == null || pe.getSymbol().isBlank()
                || pe.getQuantity() == null || pe.getQuantity() <= 0
                || pe.getPrice() == null || pe.getPrice().signum() <= 0) {
            throw new ImportRejectedException("Trade is incomplete (symbol=" + pe.getSymbol()
                + ", quantity=" + pe.getQuantity() + ", price=" + pe.getPrice()
                + ") — not creating a holding from partial data.");
        }

        Portfolio portfolio = portfolioForBroker(userId, pe.getBroker());
        String exchange = pe.getExchange() != null ? pe.getExchange() : "NSE";
        String symbol;
        try {
            symbol = portfolioService.portfolioSymbol(portfolio.getId(), pe.getSymbol(),
                "BSE".equalsIgnoreCase(exchange) ? ".BO" : ".NS", pe.getBroker());
        } catch (IllegalStateException e) {
            throw new ImportRejectedException(e.getMessage());
        }
        LocalDate date = requireDate(pe);
        BigDecimal quantity = BigDecimal.valueOf(pe.getQuantity());

        // The portfolio's shares were reset to a broker statement dated on or after this trade:
        // the trade is already inside its quantities, and booking it again would count it twice.
        if (portfolio.getSharesAsOf() != null && !date.isAfter(portfolio.getSharesAsOf())) {
            log.info("Trade {} {} on {} predates the {} holdings statement of {} — already reflected",
                pe.getType(), symbol, date, portfolio.getName(), portfolio.getSharesAsOf());
            return false;
        }

        if (portfolioService.isDuplicateTrade(portfolio.getId(), symbol, date, quantity, pe.getPrice(), pe.getTradeReference(),
                pe.getOccurrenceInSource())
                || (pe.getOccurrenceInSource() == 0 && portfolioService.isCrossSourceDuplicateTrade(
                    portfolio.getId(), symbol, pe.getType() == ParsedEmail.Type.TRADE_SELL,
                    date, quantity, pe.getPrice(), pe.getCharges(), pe.getTradeReference(),
                    provenance != null ? provenance.getSourceEmailId() : null))) {
            log.debug("Skipping duplicate trade: {} {} @ {} on {}", symbol, pe.getQuantity(), pe.getPrice(), date);
            return false;
        }

        if (pe.getType() == ParsedEmail.Type.TRADE_SELL) {
            var target = portfolioService.findSellTarget(userId, portfolio.getId(), symbol, pe.getIsin(), pe.getBroker(),
                ParsedEmailImporter::namesABroker);
            if (target.isPresent()) {
                if (pe.isAssumeOpening()) {
                    portfolioService.recordAssumedOpening(target.get().portfolioId(), target.get().holdingId(), userId,
                        quantity, pe.getPrice(), date, provenance);
                    sell(target.get().portfolioId(), target.get().holdingId(), userId, quantity, pe.getPrice(), date, provenance, pe.getCharges());
                } else {
                    try {
                        sell(target.get().portfolioId(), target.get().holdingId(), userId, quantity, pe.getPrice(), date, provenance, pe.getCharges());
                    } catch (ImportRejectedException e) {
                        if (isOfficialContractNoteSmallShortfall(userId, pe, e.getMessage())) {
                            portfolioService.recordAssumedOpening(target.get().portfolioId(), target.get().holdingId(), userId,
                                quantity, pe.getPrice(), date, provenance);
                            sell(target.get().portfolioId(), target.get().holdingId(), userId, quantity, pe.getPrice(), date, provenance, pe.getCharges());
                        } else {
                            throw e;
                        }
                    }
                }
                log.info("Imported SELL: {} x {} @ ₹{}", symbol, quantity, pe.getPrice());
            } else {
                log.warn("SELL trade for {} but no holding found — recording as transaction only", symbol);
                return importSellAsTransaction(portfolio.getId(), userId, symbol, pe, date, quantity, provenance);
            }
            return true;
        }

        AddHoldingRequest req = new AddHoldingRequest();
        req.setSymbol(symbol);
        req.setName(pe.getSymbol());
        req.setQuantity(quantity);
        req.setPrice(pe.getPrice());
        req.setTransactionDate(date);
        // Brokerage, STT, GST and stamp duty, when the contract note states them: they are part
        // of what the shares cost, and leaving them out overstated every later gain.
        req.setCharges(pe.getCharges() != null && pe.getCharges().signum() > 0 ? pe.getCharges() : BigDecimal.ZERO);
        req.setBroker(pe.getBroker() != null ? pe.getBroker() : pe.getExchange());
        req.setIsin(pe.getIsin());
        req.setDpId(pe.getDpId());
        req.setClientId(pe.getClientId());
        req.setProvenance(provenance);

        portfolioService.addHolding(portfolio.getId(), userId, req);
        return true;
    }

    private static final java.util.regex.Pattern SHORT_SELL_MSG = java.util.regex.Pattern.compile(
        "(?i)cannot sell ([\\d.,]+) units of [^:]+: only ([\\d.,]+) (?:are|is) held");

    /**
     * An official broker contract note selling slightly more units than the ledger shows held
     * (and with no locked/pending contract note from that broker waiting to be unlocked): auto-book
     * an assumed opening lot for the exact shortfall so the sale does not sit in human review.
     */
    private boolean isOfficialContractNoteSmallShortfall(Long userId, ParsedEmail pe, String errorMessage) {
        if (pe == null || errorMessage == null || statementRepo == null) return false;
        boolean deterministic = pe.getExtractionVersion() != null && pe.getExtractionVersion().startsWith("rules:");
        boolean highConfContract = pe.getExtractionConfidence() != null && pe.getExtractionConfidence() >= 0.99
            && pe.getBroker() != null && !pe.getBroker().isBlank() && isStatementSource(pe);
        if (!deterministic && !highConfContract) return false;
        if (!isSmallShortfall(errorMessage)) return false;
        return !hasPendingBrokerStatement(statementRepo, userId, pe.getBroker());
    }

    /** True when the message reports a small shortfall against an existing non-zero holding (shortfall <= max(5, 50% of sold)). */
    public static boolean isSmallShortfall(String reason) {
        if (reason == null) return false;
        java.util.regex.Matcher m = SHORT_SELL_MSG.matcher(reason);
        if (!m.find()) return false;
        try {
            BigDecimal sold = new BigDecimal(m.group(1).replace(",", ""));
            BigDecimal held = new BigDecimal(m.group(2).replace(",", ""));
            if (held.signum() <= 0 || sold.compareTo(held) <= 0) return false;
            BigDecimal shortfall = sold.subtract(held);
            BigDecimal limit = sold.multiply(new BigDecimal("0.5")).max(new BigDecimal("5"));
            return shortfall.compareTo(limit) <= 0;
        } catch (NumberFormatException e) {
            return false;
        }
    }

    /** True when the user has any locked or unprocessed BROKER statement for {@code broker}. */
    public static boolean hasPendingBrokerStatement(com.marketai.statement.repo.StatementRepository repo, Long userId, String broker) {
        if (repo == null || userId == null) return false;
        for (com.marketai.statement.domain.Statement s : repo.findByUserIdOrderByImportedAtDesc(userId)) {
            if (s.getStatementType() != com.marketai.statement.domain.StatementType.BROKER) continue;
            var status = s.getProcessingStatus();
            if (status != com.marketai.statement.domain.ProcessingStatus.LOCKED
                    && status != com.marketai.statement.domain.ProcessingStatus.RECEIVED
                    && status != com.marketai.statement.domain.ProcessingStatus.PROCESSING) {
                continue;
            }
            if (broker == null || broker.isBlank() || s.getInstitution() == null || s.getInstitution().isBlank()
                    || PortfolioService.sameBroker(s.getInstitution(), broker)) {
                return true;
            }
        }
        return false;
    }

    /** A sale the ledger refuses (more units than held) goes to review instead of being clamped. */
    private void sell(Long portfolioId, Long holdingId, Long userId, BigDecimal qty, BigDecimal price,
                      LocalDate date, com.marketai.common.ledger.Provenance provenance) throws ImportRejectedException {
        sell(portfolioId, holdingId, userId, qty, price, date, provenance, null);
    }

    private void sell(Long portfolioId, Long holdingId, Long userId, BigDecimal qty, BigDecimal price,
                      LocalDate date, com.marketai.common.ledger.Provenance provenance, BigDecimal charges)
            throws ImportRejectedException {
        try {
            portfolioService.sellHolding(portfolioId, holdingId, userId, qty, price, date, provenance,
                charges != null && charges.signum() > 0 ? charges : BigDecimal.ZERO);
        } catch (IllegalArgumentException e) {
            throw new ImportRejectedException(e.getMessage());
        }
    }

    /**
     * Records an unmatchable sale as proceeds, not as a gain.
     *
     * <p>Nothing here knows the cost basis — that is the whole reason this branch exists — so the
     * row is booked under {@code UNMATCHED_SALE}. It used to be booked under {@code CAPITAL_GAIN},
     * which {@code TaxService} taxes directly: a ₹1,50,000 sale whose true gain was ₹8,000 added
     * ₹1,50,000 to the year's taxable gains and inflated the estimate by tens of thousands.
     */
    private boolean importSellAsTransaction(Long portfolioId, Long userId, String symbol,
            ParsedEmail pe, LocalDate date, BigDecimal quantity, com.marketai.common.ledger.Provenance provenance) throws ImportRejectedException {
        BigDecimal saleValue = pe.getPrice().multiply(quantity);
        String desc = "Sale of " + symbol.replace(".NS", "").replace(".BO", "");
        if (isDuplicateIncome(userId, pe.toBuilder().amount(saleValue).build(), date, desc, null, null)) {
            log.debug("Skipping duplicate sell-as-income: {} on {} for ₹{}", desc, date, saleValue);
            return false;
        }
        incomeRepo.save(com.marketai.income.entity.Income.builder()
            .userId(userId)
            .description(desc)
            .amount(saleValue)
            .source(com.marketai.income.entity.IncomeSource.UNMATCHED_SALE)
            .incomeDate(date)
            // Traceable to its contract note, like every other imported row.
            .sourceEmailId(provenance != null ? provenance.getSourceEmailId() : null)
            .sourceFingerprint(provenance != null ? provenance.getSourceFingerprint() : null)
            .note("Sold " + quantity.stripTrailingZeros().toPlainString() + " units @ ₹" + pe.getPrice()
                + " — gross proceeds, no matching holding so the cost basis and therefore the gain are unknown")
            .build());
        return true;
    }

    private boolean importMf(Long userId, User user, ParsedEmail pe, com.marketai.common.ledger.Provenance provenance) throws Exception {
        if ((pe.getFundName() == null || pe.getFundName().isBlank()) && sipMandateRuleRepo != null) {
            pe = resolveFundFromMandateRule(userId, pe);
        }
        if (com.marketai.common.util.FinancialDataValidator.looksLikeUnverifiableFundName(pe.getFundName())) {
            throw new ImportRejectedException("Fund name '" + pe.getFundName()
                + "' does not look like a real scheme name — please confirm the fund.");
        }

        String symbol;
        if (pe.getFundName() != null) {
            String clean = pe.getFundName().toUpperCase().replaceAll("[^A-Z0-9]", "");
            symbol = clean.substring(0, Math.min(30, clean.length())) + ".MF";
        } else {
            symbol = "MFSIP.MF";
        }
        com.marketai.mf.service.HeldFundResolver.Held held = heldFunds == null ? null
            : heldFunds.find(userId, pe.getFundName(), pe.getFolio(), pe.getIsin(), pe.getNav()).orElse(null);
        Portfolio portfolio;
        if (held != null) {
            // The statement's spelling ("HDFC Flexi Cap Fund DP Growth") differs from the name the CAS
            // loaded; the units belong to the fund held, not to a second holding named after the text.
            symbol = held.holding().getSymbol();
            portfolio = held.portfolio();
            if (pe.getIsin() == null && held.holding().getIsin() != null) {
                pe = pe.toBuilder().isin(held.holding().getIsin()).build();
            }
        } else {
            portfolio = portfolioService.portfolioHoldingFund(userId, symbol, pe.getIsin()).orElse(null);
            if (portfolio == null) portfolio = getOrCreatePortfolio(userId, user);
        }

        // Units come from the document, or are derived as amount ÷ NAV. Both inputs must be
        // present *and* the NAV non-zero: a malformed email carrying "NAV: 0.00" would otherwise
        // throw ArithmeticException mid-import and abort the whole message.
        BigDecimal units = pe.getUnits();
        if (units == null && pe.getNav() != null && pe.getAmount() != null
                && pe.getNav().signum() > 0) {
            units = pe.getAmount().divide(pe.getNav(), 4, java.math.RoundingMode.HALF_UP);
        }

        // Previously this fell back to one unit priced at the whole transaction amount. The
        // total value came out right, which is why it looked harmless — but the quantity and
        // cost basis were both invented, and `recomputeFromLedger` replays them as fact. Mixing
        // a fabricated "1 unit @ ₹5,000" with real units produces a nonsense average cost for
        // the holding, and nothing downstream can tell which figure was made up.
        //
        // Refusing is consistent with the fund-name check above: this system does not create
        // unverified holdings.
        String estimate = null;
        boolean fullRedemption = false;
        if (pe.getType() == ParsedEmail.Type.MF_REDEEM && pe.getUnits() == null && pe.getNav() == null
                && pe.getAmount() != null && pe.getAmount().signum() > 0) {
            // If an AMC/RTA request already removed the units and opened a proceeds receivable,
            // settle and true up that receivable rather than booking a second SELL.
            if (redemptionInProgressService != null && pe.getTradeDate() != null) {
                String narration = (pe.getFundName() != null ? pe.getFundName() : "") + " "
                    + (pe.getMerchant() != null ? pe.getMerchant() : "") + " "
                    + (pe.getFolio() != null ? pe.getFolio() : "");
                if (redemptionInProgressService.trySettleIncomingCredit(userId, pe.getAmount(), pe.getTradeDate(), narration, null).isPresent()) {
                    return true;
                }
            }
            // Proceeds credited to the bank, with no units: a redemption stated only by what it paid.
            com.marketai.portfolio.entity.Holding target = held != null ? held.holding() : null;
            if (target == null) {
                Long id = portfolioService.findHoldingId(portfolio.getId(), symbol);
                if (id == null) {
                    throw new ImportRejectedException("Redemption proceeds of ₹" + pe.getAmount().stripTrailingZeros().toPlainString()
                        + " from '" + pe.getFundName() + "' has no matching holding — import the purchase history first.");
                }
                target = new com.marketai.portfolio.entity.Holding();
                target.setId(id);
                target.setSymbol(symbol);
            }
            LocalDate requestDate = null;
            boolean allUnits = false;
            if (redemptionRequests != null && target.getId() != null && pe.getTradeDate() != null) {
                var request = redemptionRequests.findOpenRequest(userId, target.getId(), pe.getTradeDate());
                requestDate = request.map(com.marketai.gmail.ledger.EmailFinancialEvent::getEventDate).orElse(null);
                allUnits = request.map(MfRedemptionRequests::impliesAllUnits).orElse(false);
            }
            LocalDate navDay = requestDate != null ? requestDate : pe.getTradeDate();
            var priced = publishedNav(pe, held != null ? held.holding().getAmfiSchemeCode() : null, navDay);
            if (priced.isEmpty() || priced.get().nav().signum() <= 0) {
                throw new ImportRejectedException("Redemption proceeds of ₹" + pe.getAmount().stripTrailingZeros().toPlainString()
                    + " from '" + pe.getFundName() + "' state no units, and the NAV for " + navDay
                    + " is not published yet, so this is retried automatically on each sync.");
            }
            BigDecimal heldOnDay = portfolioService.unitsHeldOn(target.getId(), navDay);
            var sized = com.marketai.mf.service.MfRedemptionPricing.price(pe.getAmount(), priced.get().nav(), heldOnDay, redemptionOvershoot, allUnits);
            if (sized.kind() == com.marketai.mf.service.MfRedemptionPricing.Kind.EXCEEDS_HOLDING && !pe.isAssumeOpening()) {
                throw new ImportRejectedException("Cannot sell " + sized.impliedUnits().stripTrailingZeros().toPlainString()
                    + " units of " + symbol + " (₹" + pe.getAmount().stripTrailingZeros().toPlainString() + " at the NAV of "
                    + priced.get().navDate() + "): only " + heldOnDay.stripTrailingZeros().toPlainString()
                    + " are held. A purchase is probably missing from the history.");
            }
            units = sized.units();
            fullRedemption = sized.kind() == com.marketai.mf.service.MfRedemptionPricing.Kind.FULL;
            estimate = "Units estimated as the ₹" + pe.getAmount().stripTrailingZeros().toPlainString() + " credited ÷ the AMFI NAV of "
                + priced.get().navDate() + " (₹" + priced.get().nav().stripTrailingZeros().toPlainString() + ")"
                + (fullRedemption ? ", read as the whole holding being redeemed" : "")
                + (requestDate != null ? "; redemption requested on " + requestDate : "") + ".";
            pe = pe.toBuilder().nav(sized.price()).units(units)
                .tradeDate(requestDate != null ? requestDate : pe.getTradeDate()).build();
        } else if ((units == null || units.signum() <= 0) && pe.getUnits() == null && pe.getNav() == null && pe.getAmount() != null) {
            // An order confirmation ("request received"): the money is committed but the units are
            // allotted at the NAV of a later day. The allotment email or CAS statement is the
            // record. Until it arrives the units are worked out from the NAV AMFI published for the
            // request's day — a published figure, labelled as an estimate on the transaction, and
            // recognised as the same purchase when the allotment email does arrive. With no
            // published NAV yet, nothing is invented: the order waits and is retried each sync.
            var priced = publishedNav(pe, held != null ? held.holding().getAmfiSchemeCode() : null, pe.getTradeDate());
            if (priced.isEmpty() || priced.get().nav().signum() <= 0) {
                String fundLabel = pe.getFundName() != null && !pe.getFundName().isBlank() ? pe.getFundName()
                    : (pe.getMerchant() != null && !pe.getMerchant().isBlank() ? pe.getMerchant() : "unidentified fund");
                throw new ImportRejectedException("Order confirmation for '" + fundLabel + "' (₹"
                    + pe.getAmount().stripTrailingZeros().toPlainString() + "): the units and NAV are not known until the units are "
                    + "allotted. The NAV for " + pe.getTradeDate() + " is not published yet, so this is retried automatically on each "
                    + "sync; the allotment email or your CAS statement books it directly if it arrives first.");
            }
            units = pe.getAmount().divide(priced.get().nav(), 4, java.math.RoundingMode.HALF_UP);
            estimate = "Units estimated from the AMFI NAV of " + priced.get().navDate() + " (₹"
                + priced.get().nav().stripTrailingZeros().toPlainString() + ") for a purchase request; the allotment statement confirms them.";
            pe = pe.toBuilder().nav(priced.get().nav()).units(units).build();
        } else if (units != null && units.signum() > 0 && pe.getNav() == null && pe.getAmount() == null) {
            // A redemption stated in units only: valued at the NAV published for its day.
            var priced = publishedNav(pe, held != null ? held.holding().getAmfiSchemeCode() : null, pe.getTradeDate());
            if (priced.isEmpty() || priced.get().nav().signum() <= 0) {
                throw new ImportRejectedException("Redemption of " + units.stripTrailingZeros().toPlainString() + " units of '"
                    + pe.getFundName() + "' states no amount, and the NAV for " + pe.getTradeDate()
                    + " is not published yet, so this is retried automatically on each sync.");
            }
            estimate = "Valued at the AMFI NAV of " + priced.get().navDate() + " (₹"
                + priced.get().nav().stripTrailingZeros().toPlainString() + "), because the notice states units only.";
            pe = pe.toBuilder().nav(priced.get().nav()).build();
        }
        if (units == null || units.signum() <= 0) {
            throw new ImportRejectedException("Units for '" + pe.getFundName()
                + "' could not be determined (units=" + pe.getUnits() + ", nav=" + pe.getNav()
                + ", amount=" + pe.getAmount() + ").");
        }

        BigDecimal nav = pe.getNav() != null && pe.getNav().signum() > 0 ? pe.getNav() : null;
        if (nav == null && pe.getAmount() != null) {
            // Derive the per-unit price from the figures we do trust, rather than recording the
            // transaction amount in a field that means "price per unit".
            nav = pe.getAmount().divide(units, 4, java.math.RoundingMode.HALF_UP);
        }
        if (nav == null || nav.signum() <= 0) {
            throw new ImportRejectedException("NAV for '" + pe.getFundName() + "' could not be determined.");
        }

        // The name-derived symbol is only a label; the ISIN is the fund's identity. It finds
        // the holding when a statement spells the name differently, and it keeps a fund's
        // Growth and IDCW options apart when their names share the first 30 characters.
        symbol = portfolioService.resolveFundSymbol(portfolio.getId(), symbol, pe.getIsin());
        LocalDate date = requireDate(pe);

        if (portfolioService.isDuplicateTrade(portfolio.getId(), symbol, date, units, nav)
                || (pe.getType() == ParsedEmail.Type.MF_REDEEM
                    ? portfolioService.isDuplicateFundRedemption(portfolio.getId(), symbol, date, units, nav)
                    : portfolioService.isDuplicateFundPurchase(portfolio.getId(), symbol, date, units, nav))) {
            log.debug("Skipping duplicate MF import: {} {} units @ {} on {}", symbol, units, nav, date);
            return false;
        }

        // A redemption removes units. This branch used to be absent: MF_SIP and MF_REDEEM both
        // fell through to addHolding below, which writes a BUY — so a CAMS statement redeeming
        // 500 units of a 1,000-unit position left the holding reading 1,500 units with a cost
        // basis blended against the redemption NAV, added the withdrawn money to net worth
        // instead of removing it, and recorded no MfRedemption (so no STCG/LTCG at all).
        boolean isSwitch = pe.getLinkGroup() != null && pe.getLinkGroup().toUpperCase(java.util.Locale.ROOT).contains("SWITCH");
        if (pe.getType() == ParsedEmail.Type.MF_REDEEM) {
            Long holdingId = portfolioService.findHoldingId(portfolio.getId(), symbol);
            if (!isSwitch && confirmedFolios != null && confirmedFolios.matches(pe.getFolio(), pe.getFundName())) {
                // The user confirmed this folio is theirs, but it was never in an imported statement: the units
                // it held before this redemption are an assumed opening position (date and cost unknown).
                String isin = pe.getIsin();
                if (isin == null && schemeLinks != null) {
                    isin = schemeLinks.resolveSameScheme(pe.getFundName()).flatMap(schemeLinks::isinOf).orElse(null);
                }
                holdingId = portfolioService.addAssumedFolioOpening(portfolio.getId(), userId, symbol,
                    held != null ? held.holding().getName() : pe.getFundName(), isin, pe.getFolio(), units, nav,
                    date.minusDays(1), provenance);
            }
            if (holdingId == null) {
                // Refusing, not falling through: without the position there is no cost basis, and
                // the one thing that must never happen is a redemption being recorded as a purchase.
                throw new ImportRejectedException("Redemption of " + units.stripTrailingZeros().toPlainString()
                    + " units of '" + pe.getFundName() + "' has no matching holding — import the purchase history first.");
            }
            if (portfolioService.predatesOpeningLot(holdingId, date)) {
                // The holding was loaded from a summary dated after this redemption, so the units
                // it removed are already gone; removing them again would understate the fund.
                log.info("MF redemption of {} on {} predates the summary it was loaded from — already reflected", symbol, date);
                return false;
            }
            try {
                if (pe.isAssumeOpening()) {
                    portfolioService.recordAssumedOpening(portfolio.getId(), holdingId, userId, units, nav, date, provenance);
                }
                if (isSwitch) {
                    portfolioService.sellHolding(portfolio.getId(), holdingId, userId, units, nav, date, provenance,
                        BigDecimal.ZERO, "SWITCH_OUT", pe.getLinkGroup(), null);
                } else if (estimate != null) {
                    portfolioService.sellHolding(portfolio.getId(), holdingId, userId, units, nav, date, provenance,
                        BigDecimal.ZERO, "REDEMPTION", null, null, estimate);
                } else {
                    portfolioService.sellHolding(portfolio.getId(), holdingId, userId, units, nav, date, provenance,
                        BigDecimal.ZERO);
                }
                if (redemptionRequests != null) {
                    redemptionRequests.completeFor(userId, holdingId, date, units, pe.getAmount(),
                        pe.getAmount() != null ? "the bank credit narrated as a redemption" : "a confirmation");
                }
            } catch (IllegalArgumentException e) {
                throw new ImportRejectedException(e.getMessage());
            }
            log.info("Imported MF {}: {} x {} units @ ₹{}", isSwitch ? "SWITCH_OUT" : "REDEMPTION", symbol, units, nav);
            return true;
        }

        AddHoldingRequest req = new AddHoldingRequest();
        req.setSymbol(symbol);
        req.setName(pe.getFundName() != null ? pe.getFundName() : "Mutual Fund SIP");
        req.setQuantity(units);
        req.setPrice(nav != null ? nav : BigDecimal.ONE);
        req.setTransactionDate(date);
        req.setCharges(BigDecimal.ZERO);
        req.setBroker(pe.getProvider());
        req.setFolio(pe.getFolio());
        req.setIsin(pe.getIsin());
        if (isSwitch) req.setNotes("Switch in (" + pe.getLinkGroup() + ")");
        if (estimate != null) req.setNotes(req.getNotes() == null ? estimate : req.getNotes() + " " + estimate);
        req.setProvenance(provenance);

        com.marketai.portfolio.entity.Holding saved = portfolioService.addHolding(portfolio.getId(), userId, req);
        if (pe.isIdcwReinvest() && pe.getAmount() != null && pe.getAmount().signum() > 0) {
            // A reinvested IDCW is still a dividend for tax: it is income received and then spent
            // on new units. Booking only the units left it out of the year's dividend income.
            incomeRepo.save(com.marketai.income.entity.Income.builder()
                .userId(userId)
                .description("IDCW reinvested — " + req.getName())
                .amount(pe.getAmount().add(pe.getTds() != null && pe.getTds().signum() > 0 ? pe.getTds() : BigDecimal.ZERO))
                .tds(pe.getTds() != null && pe.getTds().signum() > 0 ? pe.getTds() : null)
                .source(com.marketai.income.entity.IncomeSource.DIVIDEND)
                .incomeDate(date)
                .payer(req.getName())
                .holdingId(saved != null ? saved.getId() : null)
                .symbol(saved != null ? saved.getSymbol() : symbol)
                .isin(saved != null && saved.getIsin() != null ? saved.getIsin() : pe.getIsin())
                .sourceEmailId(provenance.getSourceEmailId())
                .sourceFingerprint(provenance.getSourceFingerprint())
                .note("Reinvested into " + units.stripTrailingZeros().toPlainString() + " units — no cash was received")
                .build());
        }
        return true;
    }
}
