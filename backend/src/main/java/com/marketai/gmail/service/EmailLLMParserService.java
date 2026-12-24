package com.marketai.gmail.service;

import com.marketai.ai.prompt.PromptLibrary;

import com.marketai.ai.llm.LlmTask;

import com.marketai.ai.llm.LlmService;

import com.fasterxml.jackson.databind.JsonNode;
import com.marketai.ai.audit.service.AiAuditService;
import com.marketai.ai.intel.EmailIntelResult;
import com.marketai.ai.intel.EmailIntelType;
import com.marketai.ai.llm.LlmCompletion;
import com.marketai.ai.llm.LlmJsonParser;
import com.marketai.ai.llm.LlmUnavailableException;
import com.marketai.ai.review.service.EmailReviewService;
import com.marketai.auth.entity.User;
import com.marketai.document.classify.ClassificationCandidate;
import com.marketai.document.classify.IssuerDomainRegistry;
import com.marketai.document.classify.SenderTrustEvaluator;
import com.marketai.document.extract.ExtractedField;
import com.marketai.document.extract.SpanVerifier;
import com.marketai.expense.entity.ExpenseCategory;
import com.marketai.gmail.ledger.EmailFinancialEvent;
import com.marketai.gmail.ledger.EventState;
import com.marketai.gmail.ledger.FinancialEventLedger;
import com.marketai.gmail.parser.BankAlertParsers;
import com.marketai.gmail.parser.DocumentDates;
import com.marketai.gmail.parser.NonTransactionalMail;
import com.marketai.gmail.parser.ParsedEmail;
import com.marketai.gmail.parser.SpendCategorizer;
import com.marketai.identity.service.PasswordStrategy;
import com.marketai.market.entity.Stock;
import com.marketai.market.service.MarketDataService;
import com.marketai.mf.entity.CasBalanceSnapshot;
import com.marketai.mf.repository.CasBalanceSnapshotRepository;
import com.marketai.mf.service.MfSchemeLinkService;
import lombok.Builder;
import lombok.Data;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Single LLM-based replacement for the whole regex parser cascade (18 {@code EmailParser}
 * implementations), the email-body AI fallback ({@code EmailIntelAgent}) and the PDF-text AI
 * fallback ({@code AiEmailExtractor}). Every synced email — with or without a decrypted PDF
 * attachment's text — goes through exactly two LLM calls handled here:
 *
 * <ol>
 *   <li>{@link #classify} — subject/body only. Answers "is this a financial statement, who does
 *       it claim to be from, and what password format (if any) does it imply". Used both to
 *       gate extraction and, by {@link PdfImportService}, to drive the deterministic password
 *       derivation flow (the model only ever names a {@link PasswordStrategy}; it never sees or
 *       produces PAN, DOB, or a password).</li>
 *   <li>{@link #process} — runs extraction on the given source text (email body, or decrypted
 *       PDF text) and does everything downstream: sender-trust gating, span verification,
 *       instrument resolution, confidence gating, persistence via {@link ParsedEmailImporter},
 *       and routing anything uncertain to {@link EmailReviewService}.</li>
 * </ol>
 *
 * <p><b>Deterministic-safety boundary, unchanged from the classes this replaces:</b> the model
 * supplies semantics only. Every number is re-read through {@link LlmJsonParser} (which refuses
 * to coerce), every numeric/date field must cite a verbatim span of the source text
 * ({@link SpanVerifier}), every mutual-fund scheme name is resolved against AMFI
 * ({@link MfSchemeLinkService}) and every equity symbol against the real stock master
 * ({@link MarketDataService}), and nothing below {@code app.llm.min-confidence} is auto-booked —
 * it goes to the review queue instead. Nothing here ever fabricates, estimates, silently drops,
 * or overwrites a financial record.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class EmailLLMParserService {

    private final LlmService llm;
    private final LlmJsonParser json;
    private final AiAuditService audit;
    private final MarketDataService marketDataService;
    private final MfSchemeLinkService mfSchemeLinkService;
    private final SenderTrustEvaluator senderTrustEvaluator;
    private final EmailReviewService emailReviewService;
    private final ParsedEmailImporter importer;
    private final CasBalanceSnapshotRepository casBalanceSnapshotRepository;
    private final FinancialEventLedger ledger;
    // Optional so the extractor runs without it (tests, or a context without the table).
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private LearnedTemplateService learnedTemplates;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private DepositoryMovementService depositoryMovements;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.marketai.scheduled.service.SipNoticeRecorder sipNoticeRecorder;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.marketai.portfolio.repository.HoldingRepository holdingRepository;

    private static final TransactionFingerprinter FINGERPRINTER = new TransactionFingerprinter();

    @Value("${app.llm.min-confidence:0.85}")
    private double minConfidence;

    private static final int MAX_CHARS = 8000;
    private static final String CLASSIFY_TASK = "EMAIL_LLM_CLASSIFY";
    private static final String EXTRACT_TASK = "EMAIL_LLM_EXTRACT";

    // Deliberately wide: this screen only decides whether a plain email body is worth an LLM
    // call. Missing a financial email here would lose it with no trace, while letting a
    // newsletter through costs one call that finds nothing.
    private static final String[] MONEY_SIGNALS = {
        "₹", "rs.", "rs ", "inr", "debited", "credited", "spent", "paid", "purchase",
        "sip", "mutual fund", "nav", "folio", "fd", "rd", "salary", "dividend", "upi",
        "transaction", "payment", "emi", "invested", "redeemed", "withdrawn", "balance",
        "transfer", "neft", "imps", "rtgs", "bought", "sold", "buy", "sell", "trade",
        "contract note", "order", "shares", "units", "brokerage", "settlement", "demat",
        "maturity", "interest", "refund", "statement", "password",
        "$", "€", "£", "usd", "eur", "gbp", "aed", "sgd",
        "invoice", "receipt", "bill", "premium", "cashback", "reward", "loan", "tax", "gst", "tds",
        "policy", "a/c", "acct", "account", "card", "wallet", "charge", "fee", "reversal", "reversed",
        "subscription", "renewal", "booking", "reimburse", "payout", "deposit", "allotment",
        "bonus", "split", "buyback", "rights issue", "merger", "demerger", "redemption", "switch",
    };

    // --- Call 1: classify + password hint -------------------------------------------------

    public record Classification(boolean financialStatement, String statementProvider,
                                 PasswordStrategy passwordHintType) {
        static Classification none() { return new Classification(false, null, null); }
    }

    public boolean looksFinancial(String subject, String body) {
        return looksFinancial(null, subject, body);
    }

    /** As {@link #looksFinancial(String, String)}; mail from a known bank, broker, AMC or RTA always passes. */
    public boolean looksFinancial(String from, String subject, String body) {
        if (from != null) {
            String domain = ClassificationCandidate.email(from, subject, null).senderDomain();
            if (domain != null && IssuerDomainRegistry.issuerFor(domain).isPresent()) return true;
        }
        String text = (subject == null ? "" : subject) + "\n" + (body == null ? "" : body);
        String lower = text.toLowerCase(Locale.ROOT);
        for (String signal : MONEY_SIGNALS) if (lower.contains(signal)) return true;
        return false;
    }

    /**
     * Classifies an email's subject/body only. Used both to gate extraction (via {@link #process})
     * and, by {@link PdfImportService}, purely for its {@code password_hint_type} — the only
     * thing the model ever contributes to password resolution.
     */
    public Classification classify(String from, String subject, String body) {
        return classify(null, null, from, subject, body);
    }

    /**
     * Whether {@link #process} reads this plain email body without the model: screened out, a
     * notice that only confirms what another document books, a bank's message with no amount,
     * or a template a fixed parser or a learned wording reads. The sync then skips
     * {@link #classify} too, whose only use for a body is the sender check below, so routine
     * alerts cost no model call at all. Learned wordings are matched without counting a use.
     */
    public boolean readsWithoutModel(Long userId, User user, String from, String subject, String body) {
        if (!looksFinancial(from, subject, body)) return true;
        if (NonTransactionalMail.reasonFor(from, subject, body).isPresent()) return true;
        String domain = ClassificationCandidate.email(from, subject, null).senderDomain();
        if (isExchangeTradeAlert(domain, subject) || isDepositoryMovementNotice(domain, subject)) return true;
        if (body == null || chunk(body, MAX_CHARS).size() != 1) return false;
        if (BankAlertParsers.isBank(domain) && !BankAlertParsers.statesAmount(body)
                && BankAlertParsers.parse(domain, subject, body, null).isEmpty()) return true;
        return BankAlertParsers.parse(domain, subject, body, user != null ? user.getName() : null).isPresent()
            || com.marketai.gmail.parser.FundEmailParsers.parse(domain, subject, body).isPresent()
            || (learnedTemplates != null && learnedTemplates.matches(userId, domain, subject, body));
    }

    /** As {@link #classify(String, String, String)}, with the audit record attributed to the
     *  user and email it was run for (it used to be saved with neither). */
    public Classification classify(Long userId, String gmailMessageId, String from, String subject, String body) {
        if (!looksFinancial(from, subject, body)) return Classification.none();

        String text = (subject == null ? "" : subject) + "\n" + (body == null ? "" : body);
        String truncated = text.length() > MAX_CHARS ? text.substring(0, MAX_CHARS) : text;
        String prompt = "From: " + from + "\nSubject: " + subject + "\n\n" + truncated;

        LlmCompletion completion;
        try {
            completion = llm.complete(LlmTask.EMAIL_CLASSIFICATION, PromptLibrary.EMAIL_CLASSIFICATION, prompt);
        } catch (LlmUnavailableException e) {
            audit.recordFailure(userId, CLASSIFY_TASK, gmailMessageId, PromptLibrary.EMAIL_CLASSIFICATION.system(), prompt,
                "UNAVAILABLE", "No LLM provider available: " + e.getMessage());
            return Classification.none();
        } catch (Exception e) {
            log.warn("Classification call failed for {}: {}", gmailMessageId, e.getMessage());
            audit.recordFailure(userId, CLASSIFY_TASK, gmailMessageId, PromptLibrary.EMAIL_CLASSIFICATION.system(), prompt,
                "UNAVAILABLE", "Classification call failed: " + e.getMessage());
            return Classification.none();
        }

        Optional<JsonNode> parsed = json.parse(completion.getText());
        if (parsed.isEmpty()) {
            audit.record(userId, CLASSIFY_TASK, gmailMessageId, PromptLibrary.EMAIL_CLASSIFICATION.system(), prompt, completion, null,
                "PARSE_FAILED", "Model output was not valid JSON");
            return Classification.none();
        }
        JsonNode node = parsed.get();
        boolean isStatement = node.path("is_financial_statement").asBoolean(false);
        String provider = json.str(node, "statement_provider");
        PasswordStrategy strategy = mapPasswordHint(json.str(node, "password_hint_type"));

        audit.record(userId, CLASSIFY_TASK, gmailMessageId, PromptLibrary.EMAIL_CLASSIFICATION.system(), prompt, completion, null,
            "ACCEPTED", "is_financial_statement=" + isStatement + " provider=" + provider);
        return new Classification(isStatement, provider, strategy);
    }

    /**
     * Maps the model's free-form hint label onto a concrete {@link PasswordStrategy}. Returns
     * null — fail safe, no password guess, caller must route to review/manual entry — for
     * anything that doesn't map cleanly, including {@code USER_DEFINED} (a password chosen by
     * the user at request time cannot be derived from identity at all).
     */
    PasswordStrategy mapPasswordHint(String raw) {
        if (raw == null) return null;
        String h = raw.trim().toUpperCase(Locale.ROOT).replaceAll("[^A-Z0-9]+", "_");
        return switch (h) {
            case "PAN", "PAN_UPPERCASE" -> PasswordStrategy.PAN_UPPERCASE;
            case "PAN_LOWERCASE" -> PasswordStrategy.PAN_LOWERCASE;
            case "DOB", "DOB_DDMMYYYY" -> PasswordStrategy.DOB_DDMMYYYY;
            case "DOB_SHORT", "DOB_DDMMYY" -> PasswordStrategy.DOB_DDMMYY;
            case "PAN_DOB", "PAN_PLUS_DOB", "PAN_UPPERCASE_PLUS_DOB_DDMMYYYY" ->
                PasswordStrategy.PAN_UPPERCASE_PLUS_DOB_DDMMYYYY;
            case "PAN_FIRST4_DOB", "PAN_FIRST4_PLUS_DOB_DDMMYYYY" ->
                PasswordStrategy.PAN_FIRST4_PLUS_DOB_DDMMYYYY;
            case "PAN_FIRST5_DOB", "PAN_FIRST5_PLUS_DOB_DDMMYYYY" ->
                PasswordStrategy.PAN_FIRST5_PLUS_DOB_DDMMYYYY;
            case "DOB_DDMM" -> PasswordStrategy.DOB_DDMM;
            case "NAME_FIRST4_DDMM", "NAME_FIRST4_UPPER_DDMM", "NAME_FIRST4_UPPER_PLUS_DDMM" ->
                PasswordStrategy.NAME_FIRST4_UPPER_PLUS_DDMM;
            case "NAME_FIRST4_LOWER_DDMM", "NAME_FIRST4_LOWER_PLUS_DDMM" ->
                PasswordStrategy.NAME_FIRST4_LOWER_PLUS_DDMM;
            default -> null; // USER_DEFINED, UNKNOWN, or anything unrecognised
        };
    }

    // --- Call 2: extraction + everything downstream -----------------------------------------

    public enum Outcome { IMPORTED, REVIEW, NOT_FINANCIAL, UNAVAILABLE }

    /** The per-document record of what {@code r} produced (see {@link DocumentCounts}). */
    public static com.marketai.gmail.entity.DocumentCounts countsOf(Result r) {
        String outcome;
        if (r.getOutcome() == Outcome.NOT_FINANCIAL && r.getExtracted() == 0 && !r.isIncomplete()) {
            outcome = com.marketai.gmail.entity.DocumentCounts.NO_TRANSACTION;
        } else if (r.isIncomplete()) {
            outcome = r.getImported() + r.getDuplicates() + r.getResolved() > 0
                ? com.marketai.gmail.entity.DocumentCounts.PARTIAL_SUCCESS
                : com.marketai.gmail.entity.DocumentCounts.FAILED;
        } else if (r.getQueuedForReview() > 0 || r.getConflicts() > 0 || "MISMATCHED".equals(r.getTotalsCheck())) {
            outcome = com.marketai.gmail.entity.DocumentCounts.RECONCILIATION_REQUIRED;
        } else if (r.getExtracted() > 0 && r.getImported() + r.getDuplicates() + r.getResolved() == 0) {
            outcome = com.marketai.gmail.entity.DocumentCounts.FAILED;
        } else {
            outcome = com.marketai.gmail.entity.DocumentCounts.SUCCESS;
        }
        return com.marketai.gmail.entity.DocumentCounts.builder()
            .extracted(r.getExtracted()).imported(r.getImported()).duplicates(r.getDuplicates())
            .conflicts(r.getConflicts()).needsReview(r.getQueuedForReview()).failed(r.getRejected())
            .resolved(r.getResolved())
            .totalsCheck(r.getTotalsCheck())
            .totalsDetail(r.getTotalsDetail() != null && r.getTotalsDetail().length() > 500
                ? r.getTotalsDetail().substring(0, 500) : r.getTotalsDetail())
            .outcome(outcome).build();
    }

    @Data
    @Builder
    public static class Result {
        private Outcome outcome;
        @Builder.Default private int imported = 0;
        /** Items recognised as already recorded — accounted for, but not new. */
        @Builder.Default private int duplicates = 0;
        /** Items quoting the same payment reference as a recorded one with different details —
         *  not booked; flagged on the original for a person to resolve. */
        @Builder.Default private int conflicts = 0;
        /** Transaction lines the model reported, before any validation. */
        @Builder.Default private int extracted = 0;
        /** MATCHED / MISMATCHED against the statement's own stated totals; null when it states none. */
        private String totalsCheck;
        private String totalsDetail;
        @Builder.Default private int queuedForReview = 0;
        @Builder.Default private int rejected = 0;
        /** Events that need no record, for a stated reason (a failed or cancelled payment). */
        @Builder.Default private int resolved = 0;
        @Builder.Default private List<String> summaries = new ArrayList<>();
        // True when part of the source could not be read; the caller must not mark the email done.
        @Builder.Default private boolean incomplete = false;
        private String detail;
        private String matchedProvider;
        /** What read the source: "rules" for a fixed parser, else the model's provider. */
        private String readBy;
        /** Which reader: the fixed parser or learned wording ("axis-alert", "learned-12"), else the model. */
        private String parser;

        /** The reader to show against the email: the parser when one read it. */
        public String parserOr(String fallback) {
            return parser != null && !parser.isBlank() ? parser : fallback;
        }
    }

    /**
     * One result for several documents of the same email (its body and its text attachments),
     * decided the same way a single document's is.
     */
    public static Result merge(Result a, Result b) {
        if (a == null) return b;
        if (b == null) return a;
        int imported = a.getImported() + b.getImported();
        int duplicates = a.getDuplicates() + b.getDuplicates();
        int conflicts = a.getConflicts() + b.getConflicts();
        int resolved = a.getResolved() + b.getResolved();
        int queued = a.getQueuedForReview() + b.getQueuedForReview();
        boolean incomplete = a.isIncomplete() || b.isIncomplete();
        boolean unavailable = a.getOutcome() == Outcome.UNAVAILABLE || b.getOutcome() == Outcome.UNAVAILABLE;
        Outcome outcome = incomplete ? (unavailable && imported == 0 ? Outcome.UNAVAILABLE : Outcome.REVIEW)
            : imported > 0 || ((duplicates + conflicts + resolved) > 0 && queued == 0) ? Outcome.IMPORTED
            : queued > 0 ? Outcome.REVIEW : Outcome.NOT_FINANCIAL;
        String totalsCheck = "MISMATCHED".equals(a.getTotalsCheck()) || "MISMATCHED".equals(b.getTotalsCheck()) ? "MISMATCHED"
            : a.getTotalsCheck() != null ? a.getTotalsCheck() : b.getTotalsCheck();
        List<String> summaries = new ArrayList<>(a.getSummaries());
        summaries.addAll(b.getSummaries());
        return Result.builder().outcome(outcome)
            .imported(imported).duplicates(duplicates).conflicts(conflicts).resolved(resolved)
            .extracted(a.getExtracted() + b.getExtracted()).queuedForReview(queued)
            .rejected(a.getRejected() + b.getRejected()).incomplete(incomplete)
            .totalsCheck(totalsCheck).totalsDetail(joinNonNull(a.getTotalsDetail(), b.getTotalsDetail()))
            .detail(joinNonNull(a.getDetail(), b.getDetail()))
            .summaries(summaries).build();
    }

    private static String joinNonNull(String x, String y) {
        if (x == null) return y;
        if (y == null) return x;
        return x + "; " + y;
    }

    /**
     * Runs extraction on {@code sourceText} (an email body, or decrypted-and-stripped PDF text)
     * and does everything downstream — sender-trust gating, span verification, instrument
     * resolution, confidence gating, persistence, and review-queue routing. Never throws for a
     * model failure; every outcome lands as either an import or a review row.
     *
     * @param classification the result of a prior {@link #classify} call on the same email
     *                        (subject/body). Optional — pass null when unavailable, in which
     *                        case only the header-based sender-trust check runs (still the same
     *                        defence {@link SenderTrustEvaluator} always performs). Passing it
     *                        adds a second, LLM-claim-aware check: a {@code statement_provider}
     *                        the sending domain doesn't support is treated as spoofed too.
     */
    public Result process(Long userId, User user, String from, String subject, String sourceText,
                          String gmailMessageId, Classification classification) {
        return process(userId, user, from, subject, sourceText, gmailMessageId, classification, 0);
    }

    /**
     * @param itemIndexBase first review-queue item index for this source. The email body uses 0;
     *        each PDF attachment of the same email gets its own range (see
     *        {@link #attachmentItemIndexBase}) so its review items cannot overwrite the body's —
     *        review items are keyed on (email, item index). The source's whole-email placeholder
     *        sits at {@code itemIndexBase - 1}.
     */
    public Result process(Long userId, User user, String from, String subject, String sourceText,
                          String gmailMessageId, Classification classification, int itemIndexBase) {
        return process(userId, user, from, subject, sourceText, gmailMessageId, classification, itemIndexBase, null, null);
    }

    /**
     * @param attachmentId  the PDF attachment {@code sourceText} came from; null for an email body
     * @param documentHash  SHA-256 of the attachment's text; recorded against every event read
     *                      from it, so each can be traced to its document
     */
    public Result process(Long userId, User user, String from, String subject, String sourceText,
                          String gmailMessageId, Classification classification, int itemIndexBase,
                          String attachmentId, String documentHash) {
        return process(userId, user, from, subject, sourceText, gmailMessageId, classification, itemIndexBase,
            attachmentId, documentHash, null);
    }

    /** @param extractionMethod recorded on each event; null means email body or PDF by attachment */
    public Result process(Long userId, User user, String from, String subject, String sourceText,
                          String gmailMessageId, Classification classification, int itemIndexBase,
                          String attachmentId, String documentHash, String extractionMethod) {
        return process(userId, user, from, subject, sourceText, gmailMessageId, classification, itemIndexBase,
            new SourceDoc(attachmentId, null, documentHash, extractionMethod));
    }

    /**
     * The document {@code sourceText} came from. All null for an email body.
     *
     * @param extractionMethod recorded on each event; null means email body, or PDF when there is an attachment
     */
    public record SourceDoc(String attachmentId, String name, String documentHash, String extractionMethod,
                            java.util.function.Supplier<LocalDate> receivedOn) {
        public SourceDoc(String attachmentId, String name, String documentHash, String extractionMethod) {
            this(attachmentId, name, documentHash, extractionMethod, null);
        }

        public static final SourceDoc BODY = new SourceDoc(null, null, null, null);

        boolean isDocument() { return attachmentId != null || extractionMethod != null; }

        /** The day the email carrying this source arrived (India), or null when not known. */
        LocalDate receivedDate() {
            try {
                return receivedOn == null ? null : receivedOn.get();
            } catch (RuntimeException e) {
                return null;
            }
        }
    }

    /**
     * What a stored re-evaluation feeds the reader: the exact chunks of an earlier read and the
     * extractor output kept for each (by prompt). The model is never called while it is set.
     */
    public record StoredRead(List<String> chunks, java.util.Map<String, String> outputsByPrompt) {}

    private static final ThreadLocal<StoredRead> STORED = new ThreadLocal<>();
    /** The user whose mail is being read, for the holdings a scheme name may refer to; unset outside {@link #read}. */
    private static final ThreadLocal<Long> READING_USER = new ThreadLocal<>();

    /** Late-added and optional, so parsers built without the holdings still work. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.marketai.mf.service.HeldFundResolver heldFunds;

    /** What the person has taught the importer, all optional: reading works the same without any of it. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.marketai.learning.InstrumentAliasService aliasService;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.marketai.learning.DocKindRuleService docKindRules;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.marketai.learning.LearnedFieldRuleService fieldRuleService;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.marketai.learning.ExtractionExampleService exampleService;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.marketai.gmail.holder.LockedStatementHolderService statementHolders;

    /** A statement row's fields as the person has corrected them for this template, applied before the checks. */
    private void applyLearnedFields(Long userId, String from, String subject, JsonNode t, SourceDoc src, String sourceText) {
        if (fieldRuleService == null || userId == null || !(t instanceof com.fasterxml.jackson.databind.node.ObjectNode node)) return;
        String evidence = json.str(t, "evidence");
        java.util.function.Predicate<LocalDate> supported = d ->
            SpanVerifier.containsDate(evidence, d) || SpanVerifier.containsDate(sourceText, d);
        List<Long> applied = fieldRuleService.apply(userId, from, subject, node, sourceText, supported);
        if (!applied.isEmpty()) log.info("Learned corrections {} applied to a line from {}", applied, domainOf(from));
        LocalDate date = parseDate(json.str(t, "transaction_date"));
        if (src != null && src.isDocument() && (date == null || !supported.test(date))) {
            com.marketai.learning.LearnedFieldRuleService.attachHeaderDates(node, sourceText);
        }
    }

    private static String domainOf(String from) {
        return com.marketai.learning.TemplateShape.domain(from);
    }

    /** The extractor's instructions, with the readings already confirmed for this sender's template appended. */
    private com.marketai.ai.prompt.PromptTemplate extractionTemplate(Long userId, String from, String subject) {
        com.marketai.ai.prompt.PromptTemplate base = PromptLibrary.TRANSACTION_EXTRACTION;
        if (exampleService == null || userId == null) return base;
        String block = exampleService.promptBlock(userId, from, subject);
        return block.isEmpty() ? base : new com.marketai.ai.prompt.PromptTemplate(base.id(), base.version(), base.system() + block);
    }

    /**
     * A statement row whose amount is not among the figures the model quoted for it, or whose
     * quoted evidence was stitched across a chunk boundary: the row's own printed amount, date
     * and the direction its running balance shows replace the model's, or nothing changes.
     */
    private void repairStatementRow(JsonNode t, SourceDoc src, String sourceText) {
        if (!src.isDocument() || !(t instanceof com.fasterxml.jackson.databind.node.ObjectNode node)) return;
        String evidence = json.str(t, "evidence");
        if (evidence == null) return;
        if (!SpanVerifier.appearsIn(sourceText, evidence)
                && com.marketai.gmail.parser.StatementRowRepair.repairSplitRow(node, evidence, sourceText)) {
            log.info("Statement row repaired from split-chunk span: date={}, amount={}",
                json.str(t, "transaction_date"), json.decimal(t, "amount_inr"));
            evidence = json.str(t, "evidence");
        }
        BigDecimal amount = json.decimal(t, "amount_inr");
        if (amount == null || SpanVerifier.containsAmount(evidence, amount)) return;
        if (com.marketai.gmail.parser.StatementRowRepair.repair(node, evidence, sourceText)) {
            log.info("Statement row read again from its own printed figures: {} -> {}", amount, json.decimal(t, "amount_inr"));
        }
    }

    /**
     * Reads a source again from what the audit trail kept of an earlier read — the same chunks and
     * the extractor's own output — under today's rules and checks. No Gmail call, no model call:
     * a chunk with no stored output is left unread and the result says so.
     */
    public Result reprocessStored(Long userId, User user, String from, String subject, String gmailMessageId,
                                  int itemIndexBase, SourceDoc src, StoredRead stored) {
        STORED.set(stored);
        try {
            return process(userId, user, from, subject, String.join("\n", stored.chunks()), gmailMessageId, null,
                itemIndexBase, src == null ? SourceDoc.BODY : src);
        } finally {
            STORED.remove();
        }
    }

    /** An email body, with the day it arrived so an alert that states no date can still be dated. */
    public Result processBody(Long userId, User user, String from, String subject, String body,
                              String gmailMessageId, Classification classification, LocalDate receivedOn) {
        return process(userId, user, from, subject, body, gmailMessageId, classification, 0,
            new SourceDoc(null, null, null, null, receivedOn == null ? null : () -> receivedOn));
    }

    public Result process(Long userId, User user, String from, String subject, String sourceText,
                          String gmailMessageId, Classification classification, int itemIndexBase, SourceDoc src) {
        if (src == null || src.attachmentId() == null) {
            return read(userId, user, from, subject, sourceText, gmailMessageId, classification, itemIndexBase, src);
        }
        // An attachment is re-read on its own (a PDF retried after a password or a quota reset),
        // outside the email's re-read, so the questions its earlier read left are cleared here.
        Set<Integer> outer = emailReviewService.beginAttachmentReread();
        Result result = null;
        try {
            result = read(userId, user, from, subject, sourceText, gmailMessageId, classification, itemIndexBase, src);
            return result;
        } finally {
            emailReviewService.finishAttachmentReread(userId, gmailMessageId, itemIndexBase - 1, itemIndexBase + 999,
                result != null && !result.isIncomplete(), outer);
        }
    }

    private Result read(Long userId, User user, String from, String subject, String sourceText,
                        String gmailMessageId, Classification classification, int itemIndexBase, SourceDoc src) {
        if (src == null) src = SourceDoc.BODY;
        if (docKindRules != null && userId != null) {
            Optional<String> learnedSkip = docKindRules.reasonFor(userId, from, subject);
            if (learnedSkip.isPresent()) {
                return Result.builder().outcome(Outcome.NOT_FINANCIAL).detail(learnedSkip.get()).build();
            }
        }
        if (statementHolders != null && userId != null) {
            Optional<String> family = statementHolders.familyHolderReason(
                userId, from, subject, src.name(), sourceText, null, null);
            if (family.isPresent()) {
                log.info("Skipping family-member email {} for user {}: {}", gmailMessageId, userId, family.get());
                return Result.builder().outcome(Outcome.NOT_FINANCIAL).resolved(1).detail(family.get()).build();
            }
        }
        String attachmentId = src.attachmentId();
        String documentHash = src.documentHash();
        String extractionMethod = src.extractionMethod();
        // A document someone attached is always read. Only a plain body is screened first, and
        // the screen is wide on purpose: it lets through anything naming money, an account, a
        // card, a bill or a known issuer, and the reason is kept when it does not.
        if (!src.isDocument() && !looksFinancial(from, subject, sourceText)) {
            return Result.builder().outcome(Outcome.NOT_FINANCIAL)
                .detail("Screened out before extraction: no amount, account, payment, bill or known "
                    + "financial sender in the subject or body").build();
        }

        if (!src.isDocument()) {
            Optional<String> notATransaction = NonTransactionalMail.reasonFor(from, subject, sourceText);
            if (notATransaction.isPresent()) {
                return Result.builder().outcome(Outcome.NOT_FINANCIAL).detail(notATransaction.get()).build();
            }
        }

        // --- Sender-trust gate. Runs once per email, ahead of any per-transaction decision (and
        // ahead of closing-balance persistence below): a spoofed sender must hold back every
        // transaction AND every closing-balance snapshot the email claims, not just the ones
        // that also happen to fail some other check.
        //
        // Two independent checks feed it: SenderTrustEvaluator's own header-based claim
        // detection (unchanged from the legacy routing's defence), and — when a prior classify()
        // call is supplied — a check of the LLM's own claimed statement_provider against the
        // verified issuer for the sending domain. Either one flagging impersonation is enough to
        // hold every transaction in this email back for review.
        SenderTrustEvaluator.Assessment trust = senderTrustEvaluator.evaluate(from);
        String domain = ClassificationCandidate.email(from, subject, null).senderDomain();
        boolean llmClaimMismatch = classification != null
            && issuerNotSupportedByDomain(classification.statementProvider(), domain);
        // The domain decides who the sender is. When the model names a different issuer than the
        // one the domain belongs to, the domain wins and the mail is attributed to its own issuer:
        // an ICICI Prudential email the model called HDFC_AMC is still an ICICI Prudential email,
        // and nothing about it is in doubt. Only the header check (a display name claiming one
        // issuer from another's domain) holds a mail back.
        String reattributedTo = llmClaimMismatch ? IssuerDomainRegistry.issuerFor(domain).orElse(null) : null;
        if (reattributedTo != null) {
            log.info("Model named {} for a mail from {}; attributing it to {}, the issuer that domain belongs to",
                classification.statementProvider(), domain, reattributedTo);
        }
        boolean senderBlocked = !trust.permitsAutoImport();
        String senderBlockReason = senderBlocked ? trust.detail() : null;
        String statementProvider = reattributedTo != null ? reattributedTo
            : classification != null && classification.statementProvider() != null
                ? classification.statementProvider() : domain;
        boolean exchangeTradeAlert = isExchangeTradeAlert(domain, subject);

        // A "your SIP is due" notice states no completed transaction, so the extractor finds nothing
        // in it, but it names the fund, amount and due date: that is a scheduled investment.
        if (!src.isDocument() && !senderBlocked && sipNoticeRecorder != null) {
            var notice = com.marketai.scheduled.service.SipNoticeParser.parse(sourceText);
            if (notice.isPresent()) {
                try {
                    var created = sipNoticeRecorder.record(userId, notice.get());
                    return Result.builder().outcome(Outcome.NOT_FINANCIAL)
                        .detail(created.isPresent()
                            ? "SIP schedule registered from this notice: " + created.get()
                            : "SIP due notice — the schedule for this fund is already registered").build();
                } catch (RuntimeException e) {
                    log.warn("Could not register a SIP schedule from {}: {}", gmailMessageId, e.getMessage());
                }
            }
        }

        // A bank's offers, reminders and notices that state no amount at all are recognised here,
        // so they never reach the extractor; anything stating an amount still does.
        if (!src.isDocument() && BankAlertParsers.isBank(domain) && !BankAlertParsers.statesAmount(sourceText)
                && BankAlertParsers.parse(domain, subject, sourceText, null).isEmpty()) {
            return Result.builder().outcome(Outcome.NOT_FINANCIAL)
                .detail("A bank's message that states no amount (an offer, reminder or notice)").build();
        }

        // A broker's documents other than its contract notes — margin statements, registers of
        // funds and securities, retention and DP holding statements — confirm what the contract
        // notes book and never book anything themselves. They used to go to the extractor on
        // every sync, which spent quota and booked the funds register's pay-ins as income.
        // The exchange's "trades executed" alert and the depository's "transactions in your demat
        // account" notice repeat what the contract note books, so they are recorded as read
        // without a model call; each used to be extracted and then set aside item by item.
        if (isExchangeTradeAlert(domain, subject)) {
            return Result.builder().outcome(Outcome.NOT_FINANCIAL).readBy("rules").detail(EXCHANGE_ALERT_REASON).build();
        }
        if (isDepositoryMovementNotice(domain, subject)) {
            // Kept, not booked: the reconciliation checks the booked trades against each row.
            int rows = senderBlocked || depositoryMovements == null ? -1
                : depositoryMovements.record(userId, gmailMessageId, sourceText);
            return Result.builder().outcome(Outcome.NOT_FINANCIAL).readBy("rules")
                .detail("The depository's notice of shares moving in or out of the demat account — it confirms the "
                    + "trades booked from the contract notes, so nothing is booked from it"
                    + (rows > 0 ? "; its " + rows + " movement(s) are kept to check the trades against." : ".")).build();
        }
        if (src.isDocument() && isBrokerConfirmationDocument(domain, subject)) {
            return Result.builder().outcome(Outcome.NOT_FINANCIAL).readBy("rules")
                .detail("A broker's " + subject.replaceAll("(?i)\\s*(dated|as on|ref).*$", "").trim()
                    + " — it confirms what the contract notes book; nothing to book.").build();
        }

        // Long sources (a month of statement lines) used to be cut at MAX_CHARS and everything
        // after the cut was silently never read. Each chunk is now extracted in turn; chunks
        // split on line boundaries and never overlap, so every line is read exactly once.
        // A contract note in a known layout is read whole by its fixed parser (no model call), so
        // it is not split into chunks for the extractor.
        Optional<BankAlertParsers.Result> fixedDocument = src.isDocument()
            ? com.marketai.gmail.parser.ContractNoteParsers.parse(domain, subject, sourceText) : Optional.empty();
        StoredRead stored = STORED.get();
        List<String> chunks = fixedDocument.isPresent() ? List.of(sourceText)
            : stored != null ? stored.chunks() : chunk(sourceText, MAX_CHARS);
        java.time.LocalDateTime readStartedAt = java.time.LocalDateTime.now();
        // An attachment or a transcribed scan is a document; a plain alert body is routine email.
        // Both run the same prompt and the same validation below — only the configured model differs.
        LlmTask extractTask = src.isDocument() ? LlmTask.DOCUMENT_EXTRACTION : LlmTask.EMAIL_EXTRACTION;
        int imported = 0, duplicates = 0, conflicts = 0, extracted = 0, queuedForReview = 0, rejected = 0, resolved = 0;
        StatementTotals totals = new StatementTotals(isCreditCardDocument(subject, src.name()));
        JsonNode cardStatementNode = null;
        List<JsonNode> allTxns = new ArrayList<>();
        List<String> summaries = new ArrayList<>();
        java.util.Map<String, Integer> occurrences = new java.util.HashMap<>();
        java.util.Map<String, Integer> rawOccurrences = new java.util.HashMap<>();
        int itemIndex = itemIndexBase;
        List<String> unreadParts = new ArrayList<>();
        boolean anyTransactions = false;
        boolean extractorUnavailable = false;
        LlmCompletion lastCompletion = null;

        for (int c = 0; c < chunks.size(); c++) {
            String part = chunks.size() == 1 ? "" : " (part " + (c + 1) + " of " + chunks.size() + ")";
            String prompt = "From: " + from + "\nSubject: " + subject + part + "\n\n" + chunks.get(c);

            LlmCompletion completion;
            // A bank alert or registrar's fund email in a known template is read by its fixed
            // parser: exact, the same every time, and no model call. Anything else goes to the extractor as before.
            Optional<BankAlertParsers.Result> fixed = fixedDocument.isPresent() ? fixedDocument
                : src.isDocument() || chunks.size() != 1 ? Optional.empty()
                : BankAlertParsers.parse(domain, subject, chunks.get(c), user != null ? user.getName() : null)
                    .or(() -> com.marketai.gmail.parser.FundEmailParsers.parse(domain, subject, chunks.get(0)))
                    // A wording learned from an earlier read of this sender's alerts.
                    .or(() -> learnedTemplates == null ? Optional.empty() : learnedTemplates.read(userId, domain, subject, chunks.get(0)));
            if (fixed.isPresent()) {
                completion = LlmCompletion.builder().text(fixed.get().json())
                    .provider("rules").model(fixed.get().parser()).promptVersion("v1").build();
            } else if (stored != null) {
                String kept = stored.outputsByPrompt().get(prompt);
                if (kept == null || kept.isBlank()) {
                    // This part never produced an answer: the result stays incomplete, so nothing is cleared on its account.
                    extractorUnavailable = true;
                    unreadParts.add(chunks.size() == 1 ? "the " + (src.isDocument() ? "document" : "email") : "part " + (c + 1) + " of " + chunks.size());
                    continue;
                }
                completion = LlmCompletion.builder().text(kept).provider("stored").model("audit-trail")
                    .promptVersion("stored").build();
            } else try {
                completion = llm.complete(extractTask, extractionTemplate(userId, from, subject), prompt);
            } catch (LlmUnavailableException e) {
                audit.recordFailure(userId, EXTRACT_TASK, gmailMessageId, PromptLibrary.TRANSACTION_EXTRACTION.system(), prompt,
                    "UNAVAILABLE", "No LLM provider available: " + e.getMessage());
                extractorUnavailable = true;
                unreadParts.add(chunks.size() == 1 ? "the " + (src.isDocument() ? "document" : "email") : "part " + (c + 1) + " of " + chunks.size());
                continue;
            }
            lastCompletion = completion;

            Optional<JsonNode> parsedJson = json.parse(completion.getText());
            if (parsedJson.isEmpty()) {
                audit.record(userId, EXTRACT_TASK, gmailMessageId, PromptLibrary.TRANSACTION_EXTRACTION.system(), prompt, completion, null,
                    "PARSE_FAILED", "Model output was not valid JSON");
                unreadParts.add(chunks.size() == 1 ? "the " + (src.isDocument() ? "document" : "email") : "part " + (c + 1) + " of " + chunks.size());
                continue;
            }

            JsonNode root = parsedJson.get();
            Double overallConfidence = json.confidence(root, "confidence");

            // Closing balances are a top-level, non-per-transaction fact — process them regardless
            // of whether this email also contains any transactions[], since a plain periodic CAS
            // statement can carry only a closing-balance summary. Never persisted from a sender that
            // failed the trust gate above, for the same reason no transaction is either.
            if (!senderBlocked) {
                persistClosingBalances(userId, root.get("closing_balances"), sourceText, gmailMessageId);
            }

            totals.readStated(root.get("statement_totals"), sourceText);
            JsonNode txns = root.get("transactions");
            if (txns != null && txns.isArray()) totals.addLines(txns);
            if (cardStatementNode == null && root.get("card_statement") != null && root.get("card_statement").isObject()) {
                cardStatementNode = root.get("card_statement");
            }
            if (txns != null && txns.isArray()) txns.forEach(allTxns::add);
            if (txns == null || !txns.isArray() || txns.isEmpty()) {
                audit.record(userId, EXTRACT_TASK, gmailMessageId, PromptLibrary.TRANSACTION_EXTRACTION.system(), prompt, completion,
                    overallConfidence, "ACCEPTED", "No transactions found");
                continue;
            }
            anyTransactions = true;
            // Rail references are harvested from the source text, so they identify a transaction
            // only when the source describes exactly one. For a statement the text is withheld and
            // lines are matched on content alone (see ParsedEmailImporter.attributableReference).
            String referenceText = chunks.size() == 1 && txns.size() == 1 ? sourceText : null;
            // One alert the model read: once the checks accept it, its wording is learned so the
            // sender's next alert worded the same way needs no model call.
            boolean learnable = learnedTemplates != null && !src.isDocument() && referenceText != null
                && !senderBlocked && !"rules".equals(completion.getProvider());

            int chunkImported = 0, chunkQueued = 0;
            extracted += txns.size();
            boolean singleAlert = chunks.size() == 1 && txns.size() == 1;
            for (JsonNode tNode : buysBeforeSells(txns)) {
                applyDateFallback(tNode, singleAlert, src, sourceText);
                repairStatementRow(tNode, src, sourceText);
                applyLearnedFields(userId, from, subject, tNode, src, sourceText);
                // Every event the model reported gets a ledger row, whatever happens to it below.
                String rawKey = rawEventKey(tNode);
                int rawN = rawOccurrences.merge(rawKey, 1, Integer::sum) - 1;
                EmailFinancialEvent event = eventFrom(tNode, userId, gmailMessageId,
                    "d" + itemIndexBase + ":" + sha256(rawKey).substring(0, 24) + "#" + rawN,
                    itemIndex, src, statementProvider, completion, overallConfidence);

                String why = senderBlocked
                    ? SENDER_BLOCK_PREFIX + senderBlockReason
                    : null;

                ParsedEmail pe = null;
                Extraction extraction = null;
                if (exchangeTradeAlert) {
                    extraction = Extraction.noMoneyMoved(EXCHANGE_ALERT_REASON);
                    why = extraction.reason();
                } else if (why == null && isBrokerFundsLine(domain, tNode)) {
                    extraction = Extraction.noMoneyMoved(BROKER_FUNDS_REASON);
                    why = extraction.reason();
                } else if (why == null) {
                    markOwnTransfer(tNode, user != null ? user.getName() : null);
                    READING_USER.set(userId);
                    try {
                        extraction = toParsedEmail(tNode, sourceText);
                    } finally {
                        READING_USER.remove();
                    }
                    pe = extraction.parsed();
                    why = extraction.reason();
                }
                if (pe != null) {
                    pe.setSourceAttachmentId(attachmentId);
                    pe.setSourceDocumentHash(documentHash);
                    pe.setBroker(com.marketai.document.classify.IssuerDomainRegistry.brokerFor(domain).orElse(null));
                    String method = "rules".equals(completion.getProvider())
                        ? (attachmentId != null ? "PDF_RULES" : "EMAIL_RULES")
                        : (extractionMethod != null ? extractionMethod : attachmentId != null
                            ? com.marketai.common.ledger.Provenance.PDF_LLM : com.marketai.common.ledger.Provenance.EMAIL_LLM);
                    pe.setExtractionMethod(method);
                    pe.setExtractionConfidence(overallConfidence);
                    pe.setExtractionVersion(completion.extractionVersion());
                    pe.setReadStartedAt(readStartedAt);
                    // Two identical lines in one statement are two transactions; numbering them
                    // keeps the second from being deduplicated against the first, and keeps each
                    // line's identity stable when the same email is re-synced.
                    int n = occurrences.merge(occurrenceKey(pe), 1, Integer::sum) - 1;
                    pe.setOccurrenceInSource(n);
                }

                if (extraction != null && extraction.resolved()) {
                    if (learnable) learnedTemplates.learn(userId, domain, subject, sourceText, tNode, txns.size());
                    // A failed or cancelled payment: nothing to book, and the reason is kept.
                    ledger.record(event.toBuilder().state(EventState.RESOLVED).reason(why)
                        .validationStatus(VERIFIED).dedupStatus(NOT_CHECKED).build());
                    emailReviewService.resolveSuperseded(userId, gmailMessageId, itemIndex);
                    summaries.add("Not booked — " + why);
                    resolved++;
                    itemIndex++;
                    continue;
                }

                if (why != null) {
                    enqueueItemForReview(userId, gmailMessageId, itemIndex, from, subject, overallConfidence, tNode, pe, why);
                    ledger.record(event.toBuilder().state(EventState.REQUIRES_REVIEW).reason(why)
                        .validationStatus(senderBlocked ? NOT_CHECKED : pe == null ? FAILED : VERIFIED)
                        .dedupStatus(NOT_CHECKED).build());
                    chunkQueued++;
                    if (pe == null) rejected++;
                    itemIndex++;
                    continue;
                }

                // Grounding is a veto the model's own score cannot outvote. The model score stays
                // as a floor below until the golden-set harness measures how well it is calibrated.
                com.marketai.document.confidence.ConfidenceVector cv =
                    com.marketai.document.confidence.ConfidenceVector.forExtractedLine(
                        json.str(tNode, "evidence"), json.decimal(tNode, "amount_inr"), sourceText, overallConfidence);
                if (cv.hasBlockingFailure()) {
                    String reason = "Not every value could be found in the " + (src.isDocument() ? "document" : "email")
                        + " (" + String.join("; ", cv.notes()) + "), so it is not imported automatically.";
                    enqueueItemForReview(userId, gmailMessageId, itemIndex, from, subject, overallConfidence, tNode, pe, reason);
                    ledger.record(event.toBuilder().state(EventState.REQUIRES_REVIEW).reason(reason)
                        .validationStatus(FAILED).dedupStatus(NOT_CHECKED).build());
                    chunkQueued++;
                    itemIndex++;
                    continue;
                }

                if (overallConfidence == null || overallConfidence < minConfidence) {
                    String reason = overallConfidence == null
                        ? "The extractor did not report a usable confidence score."
                        : String.format("Confidence %.2f is below the %.2f threshold required to import automatically.",
                            overallConfidence, minConfidence);
                    enqueueItemForReview(userId, gmailMessageId, itemIndex, from, subject, overallConfidence, tNode, pe, reason);
                    ledger.record(event.toBuilder().state(EventState.REQUIRES_REVIEW).reason(reason)
                        .validationStatus(VERIFIED).dedupStatus(NOT_CHECKED).build());
                    chunkQueued++;
                    itemIndex++;
                    continue;
                }

                // Every failure here is queued for review. Only logging it used to lose the
                // transaction for good whenever another item in the same email imported, because
                // the email was then marked IMPORTED and never looked at again.
                try {
                    ParsedEmailImporter.ImportOutcome booked =
                        importWithRetry(userId, user, pe, gmailMessageId, referenceText);
                    if (booked == ParsedEmailImporter.ImportOutcome.DUPLICATE) {
                        if (learnable) learnedTemplates.learn(userId, domain, subject, sourceText, tNode, txns.size());
                        // Counted, never reported as a fresh import: a sync that re-reads a
                        // statement it already booked says "N already recorded", not "N imported".
                        duplicates++;
                        summaries.add("Already recorded: " + pe.getSourceDescription());
                        ledger.record(event.toBuilder().state(EventState.DUPLICATE_OF_EXISTING)
                            .reason("Already on record — " + pe.getSourceDescription())
                            .validationStatus(VERIFIED).dedupStatus("DUPLICATE").build());
                        emailReviewService.resolveSuperseded(userId, gmailMessageId, itemIndex);
                    } else if (booked == ParsedEmailImporter.ImportOutcome.CONFLICT) {
                        conflicts++;
                        summaries.add("Conflicts with a recorded transaction: " + pe.getSourceDescription());
                        ledger.record(event.toBuilder().state(EventState.RECONCILIATION_REQUIRED)
                            .reason("Quotes the same payment reference as a recorded transaction, with different details. "
                                + "The recorded one was kept; compare them and mark this resolved.")
                            .validationStatus(VERIFIED).dedupStatus("CONFLICT").build());
                    } else {
                        if (learnable) learnedTemplates.learn(userId, domain, subject, sourceText, tNode, txns.size());
                        summaries.add(pe.getSourceDescription());
                        chunkImported++;
                        ledger.record(event.toBuilder().state(EventState.IMPORTED).reason(pe.getSourceDescription())
                            .validationStatus(VERIFIED).dedupStatus("NEW").build());
                        emailReviewService.resolveSuperseded(userId, gmailMessageId, itemIndex);
                    }
                } catch (ImportRejectedException e) {
                    enqueueItemForReview(userId, gmailMessageId, itemIndex, from, subject, overallConfidence, tNode, pe, e.getMessage());
                    ledger.record(event.toBuilder().state(EventState.REQUIRES_REVIEW).reason(e.getMessage())
                        .validationStatus(VERIFIED).dedupStatus("POSSIBLE_DUPLICATE").build());
                    chunkQueued++;
                    rejected++;
                } catch (Exception e) {
                    log.error("Import failed for {}: {}", pe.getSourceDescription(), e.getMessage(), e);
                    String reason = isTransientStorageFailure(e)
                        ? "Could not be saved automatically — a temporary storage error (" + firstLine(e.getMessage())
                            + "). It will be retried automatically on the next sync."
                        : "Could not be saved automatically (" + firstLine(e.getMessage()) + ") — it will be retried automatically; accept to retry now.";
                    enqueueItemForReview(userId, gmailMessageId, itemIndex, from, subject, overallConfidence, tNode, pe, reason);
                    ledger.record(event.toBuilder().state(EventState.FAILED_WITH_REASON).reason(reason)
                        .validationStatus(VERIFIED).dedupStatus(NOT_CHECKED).build());
                    chunkQueued++;
                    rejected++;
                }
                itemIndex++;
            }
            imported += chunkImported;
            queuedForReview += chunkQueued;

            audit.record(userId, EXTRACT_TASK, gmailMessageId, PromptLibrary.TRANSACTION_EXTRACTION.system(), prompt, completion,
                overallConfidence, chunkImported > 0 ? "ACCEPTED" : "REVIEW_REQUIRED",
                chunkImported + " imported, " + chunkQueued + " queued for review");
        }

        String unreadKey = "d" + itemIndexBase + ":unread";
        String totalsKey = "d" + itemIndexBase + ":totals";
        if (!unreadParts.isEmpty()) {
            // Some or all of the source could not be read. The email is reported as incomplete so
            // the sync retries it (already-booked lines are recognised and not booked twice), and
            // the ledger makes the gap visible in the meantime. An extractor that was merely
            // unavailable (quota spent, provider down) is not a question for the user, so it is
            // kept out of the review queue; unreadable output still gets a placeholder there.
            String reason = (extractorUnavailable ? "The extractor was unavailable" : "The extractor returned unreadable output")
                + " for " + String.join(", ", unreadParts) + ", so it was left unprocessed — it will be retried on the next sync.";
            if (extractorUnavailable) {
                emailReviewService.clearWholeEmailPlaceholder(userId, gmailMessageId, itemIndexBase - 1);
            } else {
                enqueueWholeEmailForReview(userId, gmailMessageId, itemIndexBase - 1, from, subject, reason);
                queuedForReview++;
            }
            ledger.record(emailLevelEvent(userId, gmailMessageId, unreadKey, itemIndexBase - 1, src, statementProvider,
                lastCompletion, EventState.RECONCILIATION_REQUIRED, reason));
            return Result.builder()
                .outcome(extractorUnavailable && imported == 0 ? Outcome.UNAVAILABLE : Outcome.REVIEW)
                .imported(imported).duplicates(duplicates).conflicts(conflicts).extracted(extracted)
                .queuedForReview(queuedForReview).rejected(rejected).resolved(resolved)
                .summaries(summaries).incomplete(true).detail(reason).build();
            // (totals are not compared for a partly unread document — lines are missing by definition)
        }
        emailReviewService.clearWholeEmailPlaceholder(userId, gmailMessageId, itemIndexBase - 1);
        ledger.resolveIfOpen(userId, gmailMessageId, unreadKey, "Read in full on a later sync.");

        String totalsCheck = totals.check();
        if (!anyTransactions && totals.statesActivity()) {
            // The statement says money moved but no line was read: a complete miss, not "no
            // transactions". Kept retryable instead of being closed as resolved.
            String detail = "The statement states totals, but no transaction lines could be read from it.";
            ledger.record(emailLevelEvent(userId, gmailMessageId, totalsKey, null, src, statementProvider,
                lastCompletion, EventState.RECONCILIATION_REQUIRED, detail));
            return Result.builder().outcome(Outcome.REVIEW).incomplete(true)
                .totalsCheck("MISMATCHED").totalsDetail(detail).detail(detail).build();
        }
        if ("MISMATCHED".equals(totalsCheck)) {
            // A line the model skipped, or read wrong. What was read is kept; the gap stays open
            // until a person checks the document against what was recorded.
            log.warn("Statement totals do not match the extracted lines for {}: {}", gmailMessageId, totals.detail());
            ledger.record(emailLevelEvent(userId, gmailMessageId, totalsKey, null, src, statementProvider,
                lastCompletion, EventState.RECONCILIATION_REQUIRED, totals.detail()));
        } else {
            ledger.resolveIfOpen(userId, gmailMessageId, totalsKey, "The document's own totals match the lines read from it.");
        }
        if (cardStatementNode != null && !senderBlocked) {
            try {
                importer.recordCardStatement(userId, cardStatementFacts(cardStatementNode, allTxns, sourceText), gmailMessageId);
            } catch (RuntimeException e) {
                // The statement's figures are a bonus on top of its transactions; never fail the import over them.
                log.warn("Could not keep the card statement figures from {}: {}", gmailMessageId, e.getMessage());
            }
        }
        if (!anyTransactions) {
            return Result.builder().outcome(Outcome.NOT_FINANCIAL)
                .totalsCheck(totalsCheck).totalsDetail(totals.detail())
                .detail("Model found no transactions").build();
        }

        // Everything found was either booked, already on record, or needs nothing: the email is accounted for.
        Outcome outcome = imported > 0 || ((duplicates + conflicts + resolved) > 0 && queuedForReview == 0) ? Outcome.IMPORTED
            : queuedForReview > 0 ? Outcome.REVIEW : Outcome.NOT_FINANCIAL;
        return Result.builder()
            .outcome(outcome).imported(imported).duplicates(duplicates).conflicts(conflicts).extracted(extracted)
            .queuedForReview(queuedForReview).rejected(rejected).resolved(resolved)
            .totalsCheck(totalsCheck).totalsDetail(totals.detail())
            .readBy(lastCompletion != null ? lastCompletion.getProvider() : null)
            .parser(lastCompletion == null ? null
                : "rules".equals(lastCompletion.getProvider()) ? lastCompletion.getModel()
                : lastCompletion.getProvider() + (lastCompletion.getModel() != null ? ":" + lastCompletion.getModel() : ""))
            .summaries(summaries).build();
    }

    private static final String VERIFIED = "VERIFIED";
    private static final String FAILED = "FAILED";
    private static final String NOT_CHECKED = "NOT_CHECKED";

    /** What the model reported, before any of it is trusted: identifies the event within its document. */
    private String rawEventKey(JsonNode t) {
        BigDecimal amount = json.decimal(t, "amount_inr");
        if (amount == null) amount = json.decimal(t, "amount");
        return String.join("|", String.valueOf(up(json.str(t, "instrument_type"))),
            String.valueOf(up(json.str(t, "transaction_type"))), String.valueOf(up(json.str(t, "sub_type"))),
            amount == null ? "" : amount.stripTrailingZeros().toPlainString(),
            String.valueOf(json.str(t, "transaction_date")));
    }

    private EmailFinancialEvent eventFrom(JsonNode t, Long userId, String gmailMessageId, String key, int itemIndex,
                                          SourceDoc src, String statementProvider, LlmCompletion completion, Double confidence) {
        String instrumentType = up(json.str(t, "instrument_type"));
        String transactionType = up(json.str(t, "transaction_type"));
        String subType = up(json.str(t, "sub_type"));
        BigDecimal amountInr = json.decimal(t, "amount_inr");
        String currency = up(json.str(t, "currency"));
        BigDecimal amount = amountInr != null ? amountInr : json.decimal(t, "amount");
        String merchant = firstNonBlank(json.str(t, "merchant"), json.str(t, "scheme_name"), json.str(t, "bank"));
        String instrument = firstNonBlank(json.str(t, "scheme_name"), json.str(t, "symbol"), json.str(t, "isin"));
        return base(userId, gmailMessageId, key, itemIndex, src, statementProvider, completion)
            .confidence(confidence)
            .eventType(String.join("/", java.util.stream.Stream.of(instrumentType, transactionType, subType)
                .filter(java.util.Objects::nonNull).toList()))
            .eventStatus(Optional.ofNullable(up(json.str(t, "status"))).orElse("SUCCESS"))
            .amount(amount)
            .currency(amountInr != null ? "INR" : currency != null ? currency : amount != null ? "INR" : null)
            .eventDate(parseDate(json.str(t, "transaction_date")))
            .merchant(merchant != null ? merchant : "UNKNOWN")
            .account(firstNonBlank(json.str(t, "folio_number"), json.str(t, "payment_method"), json.str(t, "client_id")))
            .instrument(instrument)
            .reference(json.str(t, "trade_number"))
            .evidence(json.str(t, "evidence"))
            .build();
    }

    private EmailFinancialEvent emailLevelEvent(Long userId, String gmailMessageId, String key, Integer itemIndex,
                                                SourceDoc src, String statementProvider, LlmCompletion completion,
                                                EventState state, String reason) {
        return base(userId, gmailMessageId, key, itemIndex, src, statementProvider, completion)
            .sourceKind(EmailFinancialEvent.EMAIL).eventType("DOCUMENT").state(state).reason(reason)
            .validationStatus(NOT_CHECKED).dedupStatus(NOT_CHECKED).build();
    }

    private static EmailFinancialEvent.EmailFinancialEventBuilder base(Long userId, String gmailMessageId, String key,
                                                                        Integer itemIndex, SourceDoc src,
                                                                        String statementProvider, LlmCompletion completion) {
        return EmailFinancialEvent.builder()
            .userId(userId).gmailMessageId(gmailMessageId).eventKey(key).itemIndex(itemIndex)
            .sourceKind(src.isDocument() ? EmailFinancialEvent.ATTACHMENT : EmailFinancialEvent.BODY)
            .attachmentId(src.attachmentId()).attachmentName(src.name()).documentHash(src.documentHash())
            .extractionMethod(src.extractionMethod() != null ? src.extractionMethod() : src.attachmentId() != null
                ? com.marketai.common.ledger.Provenance.PDF_LLM : com.marketai.common.ledger.Provenance.EMAIL_LLM)
            .statementProvider(statementProvider)
            .llmProvider(completion != null ? completion.getProvider() : null)
            .llmModel(completion != null ? completion.getModel() : null)
            .promptVersion(completion != null && completion.getPromptVersion() != null
                ? completion.getPromptVersion() : PromptLibrary.TRANSACTION_EXTRACTION.tag())
            .extractedAt(java.time.LocalDateTime.now());
    }

    private static String firstNonBlank(String... values) {
        for (String v : values) if (v != null && !v.isBlank()) return v;
        return null;
    }

    static String sha256(String s) {
        try {
            byte[] d = java.security.MessageDigest.getInstance("SHA-256")
                .digest(s.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            return java.util.HexFormat.of().formatHex(d);
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * Splits text into pieces of at most {@code max} characters, preferring line breaks, then
     * sentence/field separators, then spaces, so a transaction line is not cut in half. Pieces
     * never overlap: overlapping would make a line near a boundary appear twice and be booked
     * twice as two "identical lines".
     */
    /** Review item range for one PDF attachment: stable across retries (derived from the file
     *  name) and well clear of the body's 0, 1, 2, … */
    public static int attachmentItemIndexBase(String filename) {
        return 1_000_000 + Math.floorMod(filename == null ? 0 : filename.hashCode(), 1000) * 1000;
    }

    /** Line starting a new statement row with a date, so multi-line rows are never sliced across chunks. */
    private static final Pattern ROW_START_DATE = Pattern.compile(
        "(?m)^[ \\t]*(?:\\d{1,2}[-/]\\d{1,2}[-/]\\d{2,4}|\\d{1,2}[ \\t]+(?:Jan|Feb|Mar|Apr|May|Jun|Jul|Aug|Sep|Oct|Nov|Dec)[a-z]*[ \\t]+\\d{2,4}|\\d{4}-\\d{2}-\\d{2})\\b",
        Pattern.CASE_INSENSITIVE);

    static List<String> chunk(String text, int max) {
        List<String> out = new ArrayList<>();
        if (text == null || text.length() <= max) {
            out.add(text == null ? "" : text);
            return out;
        }
        int start = 0;
        while (start < text.length()) {
            int end = Math.min(start + max, text.length());
            if (end < text.length()) {
                int cut = -1;
                Matcher dm = ROW_START_DATE.matcher(text.substring(start, end));
                while (dm.find()) {
                    if (dm.start() > max / 3) cut = start + dm.start();
                }
                if (cut > start) {
                    end = cut;
                } else {
                    int nl = text.lastIndexOf('\n', end);
                    if (nl <= start + max / 2) nl = Math.max(text.lastIndexOf(". ", end), text.lastIndexOf(" | ", end));
                    if (nl <= start + max / 2) nl = text.lastIndexOf(' ', end);
                    if (nl > start + max / 2) end = nl + 1;
                }
            }
            out.add(text.substring(start, end));
            start = end;
        }
        return out;
    }

    /**
     * What makes two lines of one email "the same line". For debits and credits it is exactly
     * what {@code ParsedEmailImporter}'s same-email check counts — direction, amount and date —
     * so the numbering and that check always agree, and a re-read that names the merchant
     * slightly differently still lines up. Other types use the full content fingerprint.
     */
    private static String occurrenceKey(ParsedEmail pe) {
        String direction = switch (pe.getType() == null ? ParsedEmail.Type.UNKNOWN : pe.getType()) {
            case EXPENSE -> "DEBIT";
            case INCOME, DIVIDEND -> "CREDIT";
            default -> null;
        };
        if (direction == null) return FINGERPRINTER.fingerprint(pe);
        return direction + "|" + (pe.getAmount() == null ? "" : pe.getAmount().stripTrailingZeros().toPlainString())
            + "|" + pe.getTradeDate();
    }

    private void enqueueItemForReview(Long userId, String gmailMessageId, int itemIndex, String from,
                                      String subject, Double confidence, JsonNode raw, ParsedEmail pe, String reason) {
        // What the model read is shown alongside the reason so the item can be judged without
        // opening the email. It is display-only: an unverified figure never becomes the item's
        // amount or date, which a one-click accept would book.
        emailReviewService.enqueue(userId, gmailMessageId, itemIndex, from, subject,
            EmailIntelResult.builder()
                .outcome(EmailIntelResult.Outcome.REVIEW_REQUIRED)
                .type(EmailIntelType.UNKNOWN)
                .confidence(confidence)
                .parsed(pe)
                .reviewReason(reason)
                .evidence(raw == null ? null : FinancialEventLedger.mask(json.str(raw, "evidence")))
                .extractedFieldsJson(raw == null ? null : FinancialEventLedger.mask(raw.toString()))
                .build());
    }

    private void enqueueWholeEmailForReview(Long userId, String gmailMessageId, int itemIndex, String from,
                                            String subject, String reason) {
        emailReviewService.enqueue(userId, gmailMessageId, itemIndex, from, subject,
            EmailIntelResult.builder()
                .outcome(EmailIntelResult.Outcome.UNRESOLVED)
                .type(EmailIntelType.UNKNOWN)
                .reviewReason(reason)
                .build());
    }

    /**
     * Persists every well-formed, span-verified entry of a {@code closing_balances[]} array as a
     * {@link CasBalanceSnapshot}. An entry missing a required field, or whose evidence span
     * cannot be found in {@code sourceText}, is silently dropped rather than trusted — same rule
     * as {@link #toParsedEmail}, applied to a statement's own stated balance instead of a
     * transaction. This is intentionally not routed to the review queue the way a rejected
     * transaction is: an un-groundable closing balance is not a financial event that needs
     * booking, it is a number that just isn't usable as an independent check yet.
     */
    /**
     * The card statement's own figures, each kept only when the line quoted for it states it —
     * a due amount that is not written in its evidence is dropped, and so is the whole statement.
     * Also runs the charge/unusual-activity scan over the statement's extracted lines.
     */
    private com.marketai.card.service.CardStatementFacts cardStatementFacts(JsonNode node, List<JsonNode> txns, String sourceText) {
        String evidence = json.str(node, "evidence");
        BigDecimal totalDue = json.decimal(node, "total_due");
        if (totalDue == null || evidence == null || !SpanVerifier.containsAmount(evidence, totalDue)) return null;
        if (!statementSummaryGrounded(sourceText, evidence, totalDue)) return null;
        // A credit balance ("₹-120.00", "120.00 CR") is a real statement, but the sign has to be printed.
        if (totalDue.signum() < 0 && !CREDIT_MARK.matcher(evidence).find()) return null;
        BigDecimal minimumDue = json.decimal(node, "minimum_due");
        if (minimumDue != null && !SpanVerifier.containsAmount(evidence, minimumDue)) minimumDue = null;
        LocalDate dueDate = parseDate(json.str(node, "due_date"));
        if (dueDate != null && !SpanVerifier.containsDate(evidence, dueDate)) dueDate = null;
        LocalDate statementDate = parseDate(json.str(node, "statement_date"));
        if (statementDate != null && !SpanVerifier.containsDate(sourceText, statementDate)) statementDate = null;
        BigDecimal previous = json.decimal(node, "previous_balance");
        if (previous != null && !SpanVerifier.containsAmount(sourceText, previous)) previous = null;

        String limitEvidence = json.str(node, "limit_evidence");
        boolean limitGrounded = SpanVerifier.appearsIn(sourceText, limitEvidence);
        BigDecimal limit = json.decimal(node, "credit_limit");
        if (limit != null && !(limitGrounded && SpanVerifier.containsAmount(limitEvidence, limit))) limit = null;
        BigDecimal available = json.decimal(node, "available_limit");
        if (available != null && !(limitGrounded && SpanVerifier.containsAmount(limitEvidence, available))) available = null;
        String last4 = json.str(node, "card_last4");
        if (last4 != null && !last4.matches("\\d{4}")) last4 = null;

        List<com.marketai.card.service.CardStatementAnalyzer.Line> lines = new ArrayList<>();
        List<com.marketai.card.service.CardStatementFacts.Line> kept = new ArrayList<>();
        for (JsonNode t : txns) {
            BigDecimal amt = json.decimal(t, "amount_inr");
            if (amt == null) amt = json.decimal(t, "amount");
            String type = up(json.str(t, "transaction_type"));
            if (amt == null || (!"DEBIT".equals(type) && !"CREDIT".equals(type))) continue;
            String lineEvidence = json.str(t, "evidence");
            LocalDate date = parseDate(json.str(t, "transaction_date"));
            lines.add(new com.marketai.card.service.CardStatementAnalyzer.Line(json.str(t, "merchant"), amt.abs(),
                date, json.str(t, "currency"), "DEBIT".equals(type), lineEvidence));
            // Kept for the statement view and the expense tally only when the amount is in the
            // line it was read from; a date not written there is dropped rather than trusted.
            if (lineEvidence == null || !SpanVerifier.appearsIn(sourceText, lineEvidence)
                    || !SpanVerifier.containsAmount(lineEvidence, amt.abs())) continue;
            if (date != null && !SpanVerifier.containsDate(lineEvidence, date)) date = null;
            kept.add(new com.marketai.card.service.CardStatementFacts.Line(json.str(t, "merchant"), amt.abs(), date,
                json.str(t, "currency"), "DEBIT".equals(type), json.str(t, "category"), lineEvidence));
        }
        var flags = com.marketai.card.service.CardStatementAnalyzer.analyze(lines, limit, totalDue);
        return new com.marketai.card.service.CardStatementFacts(json.str(node, "issuer"), last4, statementDate, dueDate,
            totalDue, minimumDue, previous, limit, available, com.marketai.card.service.CardStatementAnalyzer.toJson(flags), kept);
    }

    private static final Pattern TOTAL_DUE_LABEL = Pattern.compile(
        "(?i)total\\s+(?:amount\\s+)?(?:due|dues|outstanding|payable)|amount\\s+payable");
    private static final Pattern SUMMARY_PIECE = Pattern.compile(
        "(?:₹|Rs\\.?|INR)?\\s*-?\\d[\\d,./:-]*(?:\\s*(?:DR|CR|Dr|Cr)\\b)?|[A-Za-z][A-Za-z ()*&'/-]*[A-Za-z)*]");
    private static final Pattern CREDIT_MARK = Pattern.compile("(?i)-\\s*[\\d,]|\\d\\s*cr\\b|credit");

    /**
     * Whether a card statement's quoted summary is the document's own. A verbatim quote is best,
     * but statements print the summary as a table — labels in one row, figures in the next — and
     * the model's quote pairs each label with its figure. Such a quote is accepted when every
     * label and figure in it is printed in the document, or when the total is printed just
     * after a "Total Amount Due" label. Nothing the document doesn't print gets through.
     */
    static boolean statementSummaryGrounded(String sourceText, String evidence, BigDecimal totalDue) {
        if (SpanVerifier.appearsIn(sourceText, evidence)) return true;
        if (sourceText == null || evidence == null || evidence.isBlank()) return false;
        Matcher piece = SUMMARY_PIECE.matcher(evidence);
        int pieces = 0;
        boolean allPrinted = true;
        while (piece.find()) {
            String p = piece.group().trim();
            if (p.length() < 2) continue;
            pieces++;
            if (!SpanVerifier.appearsIn(sourceText, p)) { allPrinted = false; break; }
        }
        if (allPrinted && pieces >= 2) return true;
        String flat = sourceText.replaceAll("\\s+", " ");
        Matcher label = TOTAL_DUE_LABEL.matcher(flat);
        while (label.find()) {
            String after = flat.substring(label.end(), Math.min(flat.length(), label.end() + 120));
            if (SpanVerifier.containsAmount(after, totalDue)) return true;
        }
        return false;
    }

    /**
     * Re-reads a card statement's figures from an earlier extraction kept in the audit trail —
     * the model's outputs and the text they were read from — without asking the model again.
     * Used for statements read before ₹0 / credit-balance statements and table-shaped summaries
     * were kept. Returns whether anything was kept or held for a detected card.
     */
    /**
     * A transaction held for review, checked again against the text it was read from — no model
     * call. The record to book when it now passes every check the original read applied
     * (grounding, amount and date in the quoted line, instrument), else null. {@code occurrences}
     * numbers identical lines of one document, as the original read does.
     */
    public ParsedEmail recheckHeld(String modelItem, String sourceText, String holderName, boolean fromDocument,
                                   double confidence, Map<String, Integer> occurrences) {
        if (confidence < minConfidence) return null;
        Optional<JsonNode> t = json.parse(modelItem);
        if (t.isEmpty() || !t.get().isObject()) return null;
        markOwnTransfer(t.get(), holderName);
        Extraction x = toParsedEmail(t.get(), sourceText);
        if (x.resolved() || x.reason() != null || x.parsed() == null) return null;
        ParsedEmail pe = x.parsed();
        pe.setExtractionMethod(fromDocument ? com.marketai.common.ledger.Provenance.PDF_LLM : com.marketai.common.ledger.Provenance.EMAIL_LLM);
        pe.setExtractionConfidence(confidence);
        pe.setOccurrenceInSource(occurrences.merge(occurrenceKey(pe), 1, Integer::sum) - 1);
        return pe;
    }

    /** The statement lines an earlier read held (grounded in the text), for a statement kept without them. */
    public List<com.marketai.card.service.CardStatementFacts.Line> recoverCardStatementLines(List<String> modelOutputs, String sourceText) {
        JsonNode node = null;
        List<JsonNode> txns = new ArrayList<>();
        for (String out : modelOutputs) {
            Optional<JsonNode> root = json.parse(out);
            if (root.isEmpty()) continue;
            JsonNode cs = root.get().get("card_statement");
            if (node == null && cs != null && cs.isObject()) node = cs;
            JsonNode t = root.get().get("transactions");
            if (t != null && t.isArray()) t.forEach(txns::add);
        }
        if (node == null) return List.of();
        var f = cardStatementFacts(node, txns, sourceText);
        return f == null ? List.of() : f.lines();
    }

    public boolean recoverCardStatement(Long userId, String gmailMessageId, List<String> modelOutputs, String sourceText) {
        JsonNode node = null;
        List<JsonNode> txns = new ArrayList<>();
        for (String out : modelOutputs) {
            Optional<JsonNode> root = json.parse(out);
            if (root.isEmpty()) continue;
            JsonNode cs = root.get().get("card_statement");
            if (node == null && cs != null && cs.isObject()) node = cs;
            JsonNode t = root.get().get("transactions");
            if (t != null && t.isArray()) t.forEach(txns::add);
        }
        if (node == null) return false;
        com.marketai.card.service.CardStatementFacts f = cardStatementFacts(node, txns, sourceText);
        return f != null && importer.recordCardStatement(userId, f, gmailMessageId);
    }

    private void persistClosingBalances(Long userId, JsonNode closingBalances, String sourceText,
                                        String gmailMessageId) {
        if (closingBalances == null || !closingBalances.isArray() || closingBalances.isEmpty()) return;

        for (JsonNode cb : closingBalances) {
            String folio = json.str(cb, "folio");
            String schemeName = json.str(cb, "scheme_name");
            String evidence = json.str(cb, "evidence");
            BigDecimal units = json.decimal(cb, "units");
            LocalDate asOfDate = parseDate(json.str(cb, "as_of_date"));

            if (folio == null || units == null || asOfDate == null
                    || evidence == null || evidence.isBlank()) {
                continue;
            }

            List<ExtractedField> fields = new ArrayList<>();
            try {
                fields.add(ExtractedField.ofEmail("closing_balance_units", units.toPlainString(), evidence));
            } catch (IllegalArgumentException e) {
                continue;
            }
            SpanVerifier.Result verification = SpanVerifier.verify(sourceText, fields);
            if (!verification.allFound()) {
                log.info("Span verification failed for CAS closing balance ({}): dropping rather "
                    + "than trusting an ungrounded figure", verification.unfoundFields());
                continue;
            }

            // Same rule as a transaction's scheme name: an AMFI match that doesn't clear
            // MfSchemeLinkService's confidence bar is left null rather than guessed. The
            // snapshot is still recorded — it's matchable by folio alone — just without a
            // scheme code attached.
            String schemeCode = schemeName != null
                ? mfSchemeLinkService.resolveSchemeCodeByFundName(schemeName).orElse(null)
                : null;

            // Snapshots are append-only history, one per statement date: re-reading the same
            // statement (a resync, a forwarded copy) must not add it again.
            if (casBalanceSnapshotRepository.existsByUserIdAndFolioAndSchemeCodeAndAsOfDate(
                    userId, folio, schemeCode, asOfDate)) {
                continue;
            }
            casBalanceSnapshotRepository.save(CasBalanceSnapshot.builder()
                .userId(userId)
                .folio(folio)
                .schemeCode(schemeCode)
                .isin(statedIsin(json.str(cb, "isin"), sourceText))
                .asOfDate(asOfDate)
                .statedUnits(units)
                .sourceEmailId(gmailMessageId)
                .build());
        }
    }

    /** The ISIN the model read, kept only when it is one and the statement prints it; two schemes in a folio match apart by it. */
    static String statedIsin(String isin, String sourceText) {
        if (isin == null || sourceText == null) return null;
        String i = isin.trim().toUpperCase(Locale.ROOT);
        return i.matches("IN[A-Z0-9]{9}[0-9]") && sourceText.toUpperCase(Locale.ROOT).contains(i) ? i : null;
    }

    private static boolean isCreditCardDocument(String subject, String filename) {
        String combined = ((subject == null ? "" : subject) + " " + (filename == null ? "" : filename))
            .toLowerCase(Locale.ROOT);
        return combined.contains("credit card") || combined.contains("creditcard")
            || combined.contains("card statement") || combined.contains("cc_stmt");
    }

    /**
     * A statement's own stated totals against the lines extracted from it: the check that
     * catches a line the model skipped. Only span-verified totals are used — a total that isn't
     * written in the cited line is ignored, never compared.
     */
    final class StatementTotals {
        /** Rounding across many lines; anything larger is a missing or misread line. */
        private static final BigDecimal TOLERANCE = new BigDecimal("1.00");

        private final boolean creditCard;
        private BigDecimal statedDebits, statedCredits, opening, closing;
        private BigDecimal lineDebits = BigDecimal.ZERO, lineCredits = BigDecimal.ZERO;
        private int bankLines;
        /** The number of transactions (or trades) the document says it lists, and how many were read. */
        private Integer statedCount;
        private int lines;

        StatementTotals() { this(false); }
        StatementTotals(boolean creditCard) { this.creditCard = creditCard; }

        /** Detects PDFBox right-to-left glued summary columns like "211 Credit CountDebit Count" (2 + 11 = 13). */
        private static final Pattern GLUED_COUNT_HEADER = Pattern.compile(
            "(?i)credit\\s*countdebit\\s*count|debit\\s*countcredit\\s*count");

        void readStated(JsonNode node, String sourceText) {
            if (node == null || !node.isObject()) return;
            String evidence = json.str(node, "evidence");
            if (!SpanVerifier.appearsIn(sourceText, evidence)) return;
            statedDebits = first(statedDebits, grounded(node, "total_debits", evidence));
            statedCredits = first(statedCredits, grounded(node, "total_credits", evidence));
            opening = first(opening, grounded(node, "opening_balance", evidence));
            closing = first(closing, grounded(node, "closing_balance", evidence));
            if (statedCount == null) {
                Integer count = json.integer(node, "transaction_count");
                if (count != null && count >= 0
                        && !GLUED_COUNT_HEADER.matcher(evidence).find()
                        && SpanVerifier.containsAmount(evidence, BigDecimal.valueOf(count))) {
                    statedCount = count;
                }
            }
        }

        private BigDecimal grounded(JsonNode node, String field, String evidence) {
            BigDecimal v = json.decimal(node, field);
            return v != null && SpanVerifier.containsAmount(evidence, v) ? v : null;
        }

        private static BigDecimal first(BigDecimal current, BigDecimal next) {
            return current != null ? current : next;
        }

        void addLines(JsonNode txns) {
            lines += txns.size();
            for (JsonNode t : txns) {
                String instrument = up(json.str(t, "instrument_type"));
                boolean eligible = "BANK".equals(instrument) || "UPI".equals(instrument)
                    || (creditCard && ("CREDIT_CARD".equals(instrument) || "CARD".equals(instrument)));
                if (!eligible) continue;
                BigDecimal amount = json.decimal(t, "amount_inr");
                if (amount == null) continue;
                bankLines++;
                String type = up(json.str(t, "transaction_type"));
                if ("DEBIT".equals(type)) lineDebits = lineDebits.add(amount.abs());
                else if ("CREDIT".equals(type)) lineCredits = lineCredits.add(amount.abs());
            }
        }

        /** The statement's own figures say money moved in the period. */
        boolean statesActivity() {
            return (statedCount != null && statedCount > 0) || (statedDebits != null && statedDebits.signum() != 0)
                || (statedCredits != null && statedCredits.signum() != 0)
                || (opening != null && closing != null && opening.compareTo(closing) != 0);
        }

        /** null when the statement states no usable totals or has no bank lines. */
        String check() {
            boolean amounts = bankLines > 0
                && (statedDebits != null || statedCredits != null || (opening != null && closing != null));
            if (!amounts && statedCount == null) return null;
            return detail() == null ? "MATCHED" : "MISMATCHED";
        }

        /** What didn't add up, or null when everything stated matched. */
        String detail() {
            List<String> gaps = new ArrayList<>();
            List<String> amountGaps = new ArrayList<>();
            if (bankLines > 0) addAmountGaps(amountGaps);
            boolean allMoneyMatched = bankLines > 0 && amountGaps.isEmpty()
                && statedDebits != null && statedCredits != null && opening != null && closing != null;
            if (statedCount != null && statedCount != lines
                    && !(allMoneyMatched && statedCount > Math.max(lines, 1) * 3)) {
                gaps.add("count: the document says " + statedCount + " transaction(s), " + lines + " were read");
            }
            gaps.addAll(amountGaps);
            return gaps.isEmpty() ? null
                : "The statement's totals don't match the lines read from it (" + String.join("; ", gaps)
                    + ") — a line may have been missed or misread.";
        }

        private void addAmountGaps(List<String> gaps) {
            if (statedDebits != null && off(statedDebits, lineDebits)) {
                gaps.add("debits: statement says ₹" + statedDebits.toPlainString() + ", lines add up to ₹" + lineDebits.toPlainString());
            }
            if (statedCredits != null && off(statedCredits, lineCredits)) {
                gaps.add("credits: statement says ₹" + statedCredits.toPlainString() + ", lines add up to ₹" + lineCredits.toPlainString());
            }
            if (opening != null && closing != null) {
                BigDecimal expected = creditCard
                    ? opening.add(lineDebits).subtract(lineCredits)
                    : opening.add(lineCredits).subtract(lineDebits);
                // Card issuers print Total Amount Due = ₹0 when the card is overpaid (negative balance).
                boolean overpaidZeroDue = creditCard && expected.signum() < 0 && closing.compareTo(BigDecimal.ZERO) == 0;
                if (!overpaidZeroDue && off(closing, expected)) {
                    String formula = creditCard ? " + debits − credits" : " + credits − debits";
                    gaps.add("balance: opening ₹" + opening.toPlainString() + formula + " = ₹"
                        + expected.toPlainString() + ", but the closing balance is ₹" + closing.toPlainString());
                }
            }
        }

        private static boolean off(BigDecimal stated, BigDecimal computed) {
            return stated.subtract(computed).abs().compareTo(TOLERANCE) > 0;
        }
    }

    /** Either a bookable transaction or the specific reason it has to go to review instead. */
    record Extraction(ParsedEmail parsed, String reason, boolean resolved) {
        Extraction(ParsedEmail parsed, String reason) { this(parsed, reason, false); }
        static Extraction ok(ParsedEmail pe) { return new Extraction(pe, null); }
        static Extraction review(String reason) { return new Extraction(null, reason); }
        /** Nothing to book, for the stated reason — recorded as resolved, not sent to review. */
        static Extraction noMoneyMoved(String reason) { return new Extraction(null, reason, true); }
        static Extraction orReview(ParsedEmail pe, String reason) { return pe != null ? ok(pe) : review(reason); }
    }

    /**
     * Builds a {@link ParsedEmail} from one transaction node, or a review reason when the figures
     * cannot be trusted — unresolved instrument, missing evidence or date, or a span-verification
     * failure. A review result is always queued; it is never treated as "skip silently".
     */
    Extraction toParsedEmail(JsonNode t, String sourceText) {
        String instrumentType = up(json.str(t, "instrument_type"));
        String transactionType = up(json.str(t, "transaction_type"));
        String evidence = json.str(t, "evidence");
        BigDecimal amount = json.decimal(t, "amount_inr");
        LocalDate date = parseDate(json.str(t, "transaction_date"));
        boolean dateDerived = t.path(DATE_DERIVED).asBoolean(false);

        // Grounding: every transaction must cite the verbatim source text its amount and date
        // came from. A field with no span is untraceable by construction (ExtractedField
        // refuses to be built without one) — treated the same as a failed verification.
        if (evidence == null || evidence.isBlank()) {
            return Extraction.review("The extractor did not cite the source line for this transaction.");
        }
        if ("EQUITY".equals(instrumentType) && CORPORATE_ACTIONS.contains(transactionType)) {
            return toCorporateAction(t, transactionType, date, evidence, sourceText);
        }
        if ("FNO".equals(instrumentType)) {
            // Futures and options are not tracked as holdings; recorded so the trade is accounted for.
            return Extraction.noMoneyMoved("A futures & options trade (" + json.str(t, "symbol")
                + ") — F&O positions are not tracked by this app.");
        }
        if (amount == null && "MF".equals(instrumentType)
                && ("REDEMPTION".equals(transactionType) || "SWITCH_OUT".equals(transactionType))) {
            // A redemption request or "processed" notice states no rupee figure. With no units either
            // ("all units", "processed with a value date") there is nothing to book from it; the fund
            // house's statement of account carries the units and proceeds. With units it is valued
            // at the published NAV when it is booked.
            BigDecimal units = json.decimal(t, "units");
            if (units == null || units.signum() <= 0) {
                // Not closed and forgotten: the request stays on record as pending and is completed by a
                // confirmation with units or an amount, or by the bank credit narrated as a redemption.
                return Extraction.noMoneyMoved(MfRedemptionRequests.pendingReason(
                    "a request or processing notice for " + (json.str(t, "scheme_name") != null ? json.str(t, "scheme_name") : "a fund")
                        + (date != null ? " dated " + date : "") + " that states neither units nor an amount. The units are booked "
                        + "when a confirmation states them or when the proceeds are credited to your bank.", sourceText));
            }
            if (date == null) return Extraction.review("No transaction date could be read for this transaction.");
            if (!SpanVerifier.containsAmount(sourceText, units)) {
                return Extraction.review("The units " + units.toPlainString() + " are not stated in the email, so they were not trusted.");
            }
            return Extraction.orReview(toMfParsedEmail(t, transactionType, null, date),
                "The mutual fund scheme could not be matched to an AMFI scheme, or the transaction type was unclear.");
        }
        if (amount == null) {
            String currency = up(json.str(t, "currency"));
            BigDecimal foreign = json.decimal(t, "amount");
            if (currency != null && !"INR".equals(currency) && foreign != null) {
                // Booking the foreign figure as rupees would be wrong by the exchange rate.
                return Extraction.review("A " + currency + " " + foreign.toPlainString() + " transaction with no rupee "
                    + "amount stated — enter the amount in ₹ that was actually charged or credited.");
            }
            return Extraction.review("No amount could be read for this transaction.");
        }
        // Defaulting to today mis-dated every historical transaction on a full resync — booked
        // in the wrong month, wrong cash-flow and wrong tax year. Never guess a date.
        if (date == null) {
            return Extraction.review("No transaction date could be read for this transaction.");
        }
        if (!SpanVerifier.containsAmount(evidence, amount) && !SpanVerifier.containsAmount(sourceText, amount)
                && !statesAnyAmount(evidence) && !statesAnyAmount(sourceText)) {
            return Extraction.noMoneyMoved("The extractor reported ₹" + amount.toPlainString()
                + ", but no amount appears anywhere in the email — nothing usable to book, so it was dropped.");
        }
        List<ExtractedField> fields = new ArrayList<>();
        try {
            fields.add(ExtractedField.ofEmail("amount_inr", amount.toPlainString(), evidence));
            // The prompt requires "evidence" to be the sentence/line the amount AND date were
            // both read from, so the date is grounded against the same span rather than trusted
            // on the model's say-so — same rule as the amount.
            if (!dateDerived) fields.add(ExtractedField.ofEmail("transaction_date", date.toString(), evidence));
        } catch (IllegalArgumentException e) {
            return Extraction.review("The cited source line could not be used to verify the figures.");
        }
        SpanVerifier.Result verification = SpanVerifier.verify(sourceText, fields);
        if (!verification.allFound()) {
            log.info("Span verification failed for fields {} — dropping transaction rather than trusting an ungrounded figure",
                verification.unfoundFields());
            return Extraction.review("The figures for " + verification.unfoundFields()
                + " could not be found in the email text, so they were not trusted.");
        }
        // The cited line exists; now the figures must actually be in it. A real line quoted
        // with a different amount is exactly the error span-existence alone cannot catch.
        if (!SpanVerifier.containsAmount(evidence, amount)) {
            return Extraction.review("The amount ₹" + amount.toPlainString()
                + " does not appear in the line it was read from, so it was not trusted.");
        }
        // The date must be in the cited line, or at least stated in the document (an alert
        // often gives the date once, apart from the amount line).
        if (!dateDerived && !SpanVerifier.containsDate(evidence, date) && !SpanVerifier.containsDate(sourceText, date)) {
            return Extraction.review("The date " + date + " is not stated in the document, so it was not trusted.");
        }

        // Whether the money actually moved. A failed or cancelled payment is recorded as needing
        // nothing — but only when the source line itself says so; the model's word alone sends
        // it to review instead, so a mislabelled real payment is never closed unseen.
        String status = up(json.str(t, "status"));
        if (status != null && !"SUCCESS".equals(status) && !"REFUNDED".equals(status)
                && !"PARTIALLY_REFUNDED".equals(status)) {
            String what = "₹" + amount.toPlainString() + " on " + date;
            switch (status) {
                case "FAILED", "CANCELLED", "DECLINED", "REVERSED" -> {
                    if (NO_MONEY_MOVED.matcher(evidence).find()) {
                        return Extraction.noMoneyMoved("A " + status.toLowerCase(Locale.ROOT) + " payment of " + what
                            + " — no money moved, so nothing was booked.");
                    }
                    return Extraction.review("The extractor marked the payment of " + what + " as "
                        + status.toLowerCase(Locale.ROOT) + ", but the line it quoted does not say so — confirm whether money moved.");
                }
                case "PENDING" -> {
                    return Extraction.noMoneyMoved("The payment of " + what + " is still pending — nothing was booked; "
                        + "it is recorded when the bank's debit alert or statement confirms it went through.");
                }
                default -> {
                    return Extraction.review("It is unclear whether the payment of " + what + " went through (status "
                        + status + ").");
                }
            }
        }

        // The model often leaves instrument_type empty on a plain bank/UPI alert. A bare debit or
        // credit with a verified amount and date is a bank movement; anything else still goes to review.
        if (instrumentType == null && ("DEBIT".equals(transactionType) || "CREDIT".equals(transactionType))) {
            instrumentType = "BANK";
        }
        Extraction built = switch (instrumentType == null ? "" : instrumentType) {
            case "MF" -> Extraction.orReview(toMfParsedEmail(t, transactionType, amount, date),
                "The mutual fund scheme could not be matched to an AMFI scheme, or the transaction type was unclear.");
            case "EQUITY" -> {
                String refused = refuseAsShareTrade(t, transactionType, evidence);
                yield refused != null ? Extraction.review(refused)
                    : Extraction.orReview(toEquityParsedEmail(t, transactionType, amount, date),
                        "The stock symbol, quantity or price could not be confirmed.");
            }
            case "FD", "RD" -> toDepositParsedEmail(t, instrumentType, transactionType, amount, date);
            case "BANK", "UPI" -> toBankOrUpiParsedEmail(t, transactionType, amount, date, evidence);
            default -> Extraction.review("The kind of transaction (" + instrumentType + ") could not be determined.");
        };
        if (dateDerived && built.parsed() != null) {
            ParsedEmail pe = built.parsed();
            pe.setSourceDescription((pe.getSourceDescription() == null ? "" : pe.getSourceDescription() + " ")
                + "(dated from the email's received date)");
        }
        return built;
    }


    /**
     * A contract note lists trades in the order the exchange executed them, and a sale can come
     * before a purchase of the same share made later in the day. Booking in that order refuses the
     * sale ("only 22 are held") although the day's net position is fine, so each such sale is
     * moved to just after the last purchase of the same security on its date. Nothing else moves.
     */
    static List<JsonNode> buysBeforeSells(JsonNode txns) {
        List<JsonNode> rows = new ArrayList<>();
        txns.forEach(rows::add);
        List<JsonNode> out = new ArrayList<>();
        List<JsonNode> sells = new ArrayList<>();
        for (int i = 0; i < rows.size(); i++) {
            JsonNode row = rows.get(i);
            boolean laterBuy = false;
            if (isEquityLeg(row, "SELL")) {
                for (int j = i + 1; j < rows.size() && !laterBuy; j++) {
                    laterBuy = isEquityLeg(rows.get(j), "BUY") && sameSecurityAndDay(row, rows.get(j));
                }
            }
            (laterBuy ? sells : out).add(row);
        }
        if (sells.isEmpty()) return rows;
        for (JsonNode sell : sells) {
            int at = -1;
            for (int k = 0; k < out.size(); k++) {
                if (isEquityLeg(out.get(k), "BUY") && sameSecurityAndDay(sell, out.get(k))) at = k;
            }
            out.add(Math.min(at + 1, out.size()), sell);
        }
        return out;
    }

    private static boolean isEquityLeg(JsonNode t, String side) {
        return t != null && "EQUITY".equalsIgnoreCase(textOf(t, "instrument_type")) && side.equalsIgnoreCase(textOf(t, "transaction_type"));
    }

    private static boolean sameSecurityAndDay(JsonNode a, JsonNode b) {
        String da = textOf(a, "transaction_date"), db = textOf(b, "transaction_date");
        if (da == null || !da.equals(db)) return false;
        String ia = textOf(a, "isin"), ib = textOf(b, "isin");
        if (ia != null && ib != null) return ia.equalsIgnoreCase(ib);
        String sa = textOf(a, "symbol"), sb = textOf(b, "symbol");
        return sa != null && sa.equalsIgnoreCase(sb);
    }

    private static String textOf(JsonNode t, String field) {
        JsonNode n = t.get(field);
        return n == null || n.isNull() || n.asText().isBlank() ? null : n.asText().trim();
    }

    static final String DATE_DERIVED = "date_derived";

    private static final int IMPORT_ATTEMPTS = 3;

    /**
     * Books one line, trying again when the database rather than the line was the problem: a
     * dropped connection or a failed rollback leaves nothing written, and a retry that finds the
     * first attempt did commit is recognised as already recorded, so it cannot double-book.
     */
    ParsedEmailImporter.ImportOutcome importWithRetry(Long userId, User user, ParsedEmail pe, String gmailMessageId,
                                                      String referenceText) throws Exception {
        for (int attempt = 1; ; attempt++) {
            try {
                return importer.importParsedEmail(userId, user, pe, gmailMessageId, referenceText);
            } catch (ImportRejectedException e) {
                throw e;
            } catch (Exception e) {
                if (attempt >= IMPORT_ATTEMPTS || !isTransientStorageFailure(e)) throw e;
                log.warn("Storage error booking {} (attempt {} of {}), trying again: {}", pe.getSourceDescription(),
                    attempt, IMPORT_ATTEMPTS, firstLine(e.getMessage()));
                try {
                    Thread.sleep(250L * attempt);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    throw e;
                }
            }
        }
    }

    /** A failure of the connection or transaction itself, which says nothing about the line being saved. */
    static boolean isTransientStorageFailure(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause() == t ? null : t.getCause()) {
            if (t instanceof org.springframework.dao.TransientDataAccessException
                    || t instanceof org.springframework.transaction.TransactionSystemException
                    || t instanceof org.springframework.transaction.CannotCreateTransactionException
                    || t instanceof org.springframework.dao.DataAccessResourceFailureException
                    || t instanceof java.sql.SQLTransientException || t instanceof java.sql.SQLRecoverableException
                    || t instanceof org.hibernate.exception.JDBCConnectionException
                    || t instanceof org.hibernate.TransactionException) return true;
            String m = t.getMessage() == null ? "" : t.getMessage().toLowerCase(Locale.ROOT);
            if (m.contains("unable to rollback") || m.contains("unable to commit") || m.contains("connection is closed")
                    || m.contains("has been closed") || m.contains("connection reset") || m.contains("terminating connection")
                    || m.contains("connection is not available") || m.contains("i/o error") || m.contains("broken pipe")
                    || m.contains("could not open jpa entitymanager") || m.contains("deadlock")) return true;
        }
        return false;
    }

    private static String firstLine(String s) {
        if (s == null) return "no message";
        String line = s.strip().split("\\R", 2)[0];
        return line.length() > 160 ? line.substring(0, 160) + "…" : line;
    }

    private static final Pattern ANY_AMOUNT = Pattern.compile(
        "(?i)(?:rs\\.?|inr|₹)\\s?\\d|\\d[\\d,]*\\.\\d{1,2}(?!\\d)|\\b\\d{1,3}(?:,\\d{2,3})+\\b");

    /** Whether the text states any money figure at all. */
    static boolean statesAnyAmount(String text) {
        return text != null && ANY_AMOUNT.matcher(text).find();
    }

    /**
     * Gives a transaction the date the document itself supports when the extractor's is missing
     * or not in the text: a dividend notice's stated payment (or record) date, or, for a
     * single-transaction alert or a dividend payment the text clearly states, the day the email
     * arrived. An alert is sent when the thing happens, so its arrival day is the transaction day;
     * the node is marked so the date is not "verified" against text that never contained it.
     */
    void applyDateFallback(JsonNode t, boolean singleAlert, SourceDoc src, String sourceText) {
        if (!(t instanceof com.fasterxml.jackson.databind.node.ObjectNode node)) return;
        String evidence = json.str(t, "evidence");
        LocalDate date = parseDate(json.str(t, "transaction_date"));
        if (date != null && (SpanVerifier.containsDate(evidence, date) || SpanVerifier.containsDate(sourceText, date))) return;

        String tt = up(json.str(t, "transaction_type"));
        boolean dividend = "DIVIDEND".equals(tt) || "IDCW_PAYOUT".equals(tt);
        if (dividend) {
            Optional<LocalDate> stated = DocumentDates.dividendDate(sourceText);
            if (stated.isPresent()) {
                node.put("transaction_date", stated.get().toString());
                return;
            }
            LocalDate received = src == null ? null : src.receivedDate();
            if (received != null && DocumentDates.statesDividendPayment(sourceText)) {
                node.put("transaction_date", received.toString());
                node.put(DATE_DERIVED, true);
            }
            return;
        }
        if (singleAlert && (src == null || !src.isDocument())) {
            LocalDate received = src == null ? null : src.receivedDate();
            if (received != null) {
                node.put("transaction_date", received.toString());
                node.put(DATE_DERIVED, true);
            }
        }
    }

    private Extraction toDepositParsedEmail(JsonNode t, String instrumentType, String transactionType,
                                            BigDecimal amount, LocalDate date) {
        String bank = json.str(t, "bank");
        String kind = instrumentType.equals("FD") ? "Fixed" : "Recurring";
        if ("MATURITY".equals(transactionType) || "PREMATURE_CLOSURE".equals(transactionType)) {
            // Matched to the open deposit by the importer, which closes it with the amount paid —
            // the principal comes back as cash and only the excess is interest income.
            if (bank == null) {
                return Extraction.review(kind + " deposit payout of ₹" + amount.toPlainString() + " — the bank could not be read, so it cannot be matched to a deposit.");
            }
            return Extraction.ok(ParsedEmail.builder()
                .type(ParsedEmail.Type.DEPOSIT_CLOSE)
                .instrumentKind(instrumentType)
                .bank(bank)
                .principal(json.decimal(t, "principal_inr"))
                .amount(amount)
                .tds(json.decimal(t, "tds_inr"))
                .tradeDate(date)
                .sourceDescription("AI-extracted " + kind.toLowerCase(Locale.ROOT) + " deposit "
                    + ("PREMATURE_CLOSURE".equals(transactionType) ? "premature closure" : "maturity") + ": " + bank + " ₹" + amount)
                .build());
        }
        if ("INTEREST_PAYOUT".equals(transactionType) || "TDS".equals(transactionType)) {
            boolean tdsOnly = "TDS".equals(transactionType);
            return Extraction.ok(ParsedEmail.builder()
                .type(ParsedEmail.Type.DEPOSIT_INTEREST)
                .instrumentKind(instrumentType)
                .bank(bank)
                .amount(tdsOnly ? null : amount)
                .tds(tdsOnly ? amount : json.decimal(t, "tds_inr"))
                .tradeDate(date)
                .sourceDescription("AI-extracted " + (tdsOnly ? "TDS on deposit interest" : "deposit interest")
                    + (bank != null ? ": " + bank : "") + " ₹" + amount)
                .build());
        }
        if (!"OPEN".equals(transactionType)) {
            return Extraction.review(kind + " deposit event" + (bank != null ? " at " + bank : "")
                + " for ₹" + amount.toPlainString() + " could not be identified (" + transactionType + ").");
        }
        if (bank == null) {
            return Extraction.review("A new deposit was found but the bank could not be read.");
        }
        BigDecimal rate = json.decimal(t, "rate");
        if (rate == null) {
            return Extraction.noMoneyMoved("A new deposit at " + bank + " ₹" + amount.toPlainString()
                + " is listed without its interest rate (the statement keeps rates in a separate table) — informational; "
                + "the deposit is created from the deposit advice, which states the rate.");
        }
        if ("FD".equals(instrumentType)) {
            return Extraction.ok(ParsedEmail.builder()
                .type(ParsedEmail.Type.FD_OPEN)
                .bank(bank)
                .principal(amount)
                .rate(rate)
                .startDate(date)
                .maturityDate(parseDate(json.str(t, "maturity_date")))
                .sourceDescription("AI-extracted FD: " + bank + " ₹" + amount + " @ " + rate + "%")
                .build());
        }
        Integer tenure = json.integer(t, "tenure_months");
        if (tenure == null || tenure <= 0) {
            return Extraction.review("A new recurring deposit at " + bank + " was found but its tenure could not be read.");
        }
        return Extraction.ok(ParsedEmail.builder()
            .type(ParsedEmail.Type.RD_OPEN)
            .bank(bank)
            .monthlyAmount(amount)
            .rate(rate)
            .tenureMonths(tenure)
            .startDate(date)
            .sourceDescription("AI-extracted RD: " + bank + " ₹" + amount + "/mo @ " + rate + "%")
            .build());
    }

    static String withPlanAndOption(String name, String plan, String option) {
        String lower = name.toLowerCase(Locale.ROOT);
        StringBuilder sb = new StringBuilder(name.trim());
        if (plan != null && !plan.isBlank() && !lower.contains("direct") && !lower.contains("regular")) {
            sb.append(' ').append(plan.trim()).append(" Plan");
        }
        if (option != null && !option.isBlank() && !lower.contains("growth") && !lower.contains("idcw")
                && !lower.contains("dividend")) {
            sb.append(' ').append(option.trim());
        }
        return sb.toString();
    }

    private ParsedEmail toMfParsedEmail(JsonNode t, String transactionType, BigDecimal amount, LocalDate date) {
        String schemeName = json.str(t, "scheme_name");
        if (schemeName == null) return null;

        // Never book against a scheme name the AMFI master can't confidently confirm — a
        // fabricated or approximate scheme name would otherwise create (or contribute to) a
        // holding with no real fund behind it.
        Optional<String> schemeCode = Optional.empty();
        String heldIsin = null;
        Optional<com.marketai.learning.InstrumentAlias> alias = READING_USER.get() == null || aliasService == null ? Optional.empty()
            : aliasService.lookup(READING_USER.get(), com.marketai.learning.InstrumentAlias.Kind.SCHEME, schemeName, json.str(t, "folio_number"));
        String statedIsin = json.str(t, "isin");
        if (alias.isPresent() && statedIsin != null && alias.get().getIsin() != null
                && !statedIsin.equalsIgnoreCase(alias.get().getIsin())) {
            alias = Optional.empty();
        }
        if (alias.isPresent()) {
            // How the person settled this spelling before. A document that states a different ISIN is read on its own.
            schemeName = alias.get().getResolvedName() != null ? alias.get().getResolvedName() : schemeName;
            schemeCode = Optional.of(alias.get().getResolvedCode() != null ? alias.get().getResolvedCode() : "HELD");
            heldIsin = alias.get().getIsin();
        }
        if (schemeCode.isEmpty()) schemeCode = mfSchemeLinkService.resolveSchemeCodeByFundName(schemeName);
        if (schemeCode.isEmpty()) {
            // Registrars print the plan and option in their own fields ("SBI Aggressive Hybrid Fund",
            // Direct, Growth); AMFI lists the scheme with both, so they are put back before matching.
            String full = withPlanAndOption(schemeName, json.str(t, "plan_type"), json.str(t, "option_type"));
            if (!full.equals(schemeName)) {
                schemeCode = mfSchemeLinkService.resolveSchemeCodeByFundName(full);
                if (schemeCode.isPresent()) schemeName = full;
            }
        }
        if (schemeCode.isEmpty()) {
            // A name that states no plan is settled by the NAV the document prints.
            schemeCode = mfSchemeLinkService.resolveSchemeCodeByFundName(schemeName, json.decimal(t, "nav"));
        }
        if (schemeCode.isEmpty() && heldFunds != null && READING_USER.get() != null) {
            // AMFI's name is only one spelling of the scheme. The user's own holdings are another:
            // "HDFC Flexi Cap Fund DP Growth" on a bank statement is the one fund of that name held.
            var held = heldFunds.find(READING_USER.get(), schemeName, json.str(t, "folio_number"), json.str(t, "isin"),
                json.decimal(t, "nav"));
            if (held.isPresent()) {
                schemeName = held.get().holding().getName();
                heldIsin = held.get().holding().getIsin();
                schemeCode = Optional.ofNullable(held.get().holding().getAmfiSchemeCode()).or(() -> Optional.of("HELD"));
            }
        }
        if (schemeCode.isEmpty()) {
            log.info("Could not confidently resolve MF scheme name '{}' against AMFI — routing to review", schemeName);
            return null;
        }

        String tt = transactionType == null ? "" : transactionType;
        if ("IDCW_PAYOUT".equals(tt)) {
            // A distribution paid out to the bank: dividend income from the fund. Units unchanged.
            return ParsedEmail.builder()
                .type(ParsedEmail.Type.DIVIDEND)
                .symbol(schemeName)
                .merchant(schemeName)
                .amount(amount)
                .tds(json.decimal(t, "tds_inr"))
                .tradeDate(date)
                .sourceDescription("AI-extracted IDCW payout: " + schemeName + " ₹" + amount)
                .build();
        }
        ParsedEmail.Type type = switch (tt) {
            case "REDEMPTION", "SWITCH_OUT" -> ParsedEmail.Type.MF_REDEEM;
            case "PURCHASE", "SIP", "DIVIDEND_REINVEST", "IDCW_REINVEST", "SWITCH_IN" -> ParsedEmail.Type.MF_SIP;
            default -> null;
        };
        if (type == null) return null;
        boolean isSwitch = tt.startsWith("SWITCH_");

        return ParsedEmail.builder()
            .type(type)
            // Both legs of a switch carry a marker; the parser gives them one shared group per
            // email, so the redemption is known to have gone into the other fund, not to a bank.
            .linkGroup(isSwitch ? "SWITCH" : null)
            .idcwReinvest("IDCW_REINVEST".equals(tt) || "DIVIDEND_REINVEST".equals(tt))
            .tds(json.decimal(t, "tds_inr"))
            .fundName(schemeName)
            .folio(json.str(t, "folio_number"))
            .isin(json.str(t, "isin") != null ? json.str(t, "isin") : heldIsin)
            .nav(json.decimal(t, "nav"))
            .units(json.decimal(t, "units"))
            .amount(amount)
            .tradeDate(date)
            .sourceDescription("AI-extracted " + (isSwitch ? tt.replace('_', ' ').toLowerCase(Locale.ROOT) : type)
                + ": " + schemeName + (amount != null ? " ₹" + amount : " " + json.decimal(t, "units") + " units"))
            .build();
    }

    /** Wording that says a payment did not happen, or was put back. */
    static final java.util.regex.Pattern NO_MONEY_MOVED = java.util.regex.Pattern.compile(
        "(?i)\\b(fail(ed|ure)?|declined|unsuccessful|not (been )?(processed|completed)|cancell?ed|rejected|revers(ed|al)"
            + "|could not be (completed|processed))\\b");

    /** Wording that says a credit gives back an earlier payment. */
    static final java.util.regex.Pattern REFUND_WORDING = java.util.regex.Pattern.compile(
        "(?i)(refund|revers|chargeback|charge back|returned|cancell?ation credit|credited back|money back)");

    /** Wording on a bank or credit-card statement that marks a refund, cashback, waiver or credit adjustment. */
    static final java.util.regex.Pattern CARD_CREDIT_WORDING = java.util.regex.Pattern.compile(
        "(?i)(\\bupicc/cr\\b|\\bgpayref\\b|cash\\s*back|reward\\s*(?:credit|points|redemption)|"
            + "surcharge\\s*(?:waiv|revers|credit)|fee\\s*(?:waiv|revers|credit)|\\bwaiver\\b|"
            + "(?:igst|sgst|cgst|gst|tax)\\s*[-–]?\\s*revers|interest\\s*(?:revers|waiv)|"
            + "statement\\s*credit|credit\\s*adjustment|merchant\\s*credit)");

    /** A CR-marked credit line on a credit card statement (e.g. "197.00 CR" or "+ C 450.00"). */
    private static final java.util.regex.Pattern CARD_CR_MARKER = java.util.regex.Pattern.compile(
        "(?i)(?:\\d[\\d,]*(?:\\.\\d+)?\\s*CR\\b|\\+\\s*C\\s+\\d[\\d,]*(?:\\.\\d+)?)");

    private static final java.util.regex.Pattern SALARY_WORDING = java.util.regex.Pattern.compile(
        "(?i)\\b(salary|payroll|stipend|pension|remuneration)\\b");

    private static final java.util.regex.Pattern CREDIT_CARD_METHOD = java.util.regex.Pattern.compile(
        "(?i)credit\\s*card|\\bcc\\b|regalia|infinia|millennia|diners|amex|wealth\\s+credit|sapphiro|rubyx|coral|magnus|amazon\\s*pay\\s*icici");

    /**
     * Whether a CREDIT line labelled REFUND/REVERSAL/CASHBACK/WAIVER is genuinely a card/merchant
     * credit rather than a mislabelled salary or income credit.
     */
    static boolean isSupportedCreditReversal(String paymentMethod, String evidence, String merchant) {
        String ev = evidence == null ? "" : evidence;
        String combined = (merchant == null ? "" : merchant + " ") + ev;
        if (SALARY_WORDING.matcher(combined).find()) return false;
        if (REFUND_WORDING.matcher(ev).find()) return true;
        if (CARD_CREDIT_WORDING.matcher(combined).find()) return true;
        return paymentMethod != null && CREDIT_CARD_METHOD.matcher(paymentMethod).find()
            && CARD_CR_MARKER.matcher(ev).find();
    }

    static final java.util.Set<String> CORPORATE_ACTIONS = java.util.Set.of("SPLIT", "BONUS", "MERGER", "DEMERGER");

    /**
     * A split, bonus, merger or demerger. No money moves, so there is no amount to verify;
     * instead the ratio must be in the cited line and the date in the document.
     */
    private Extraction toCorporateAction(JsonNode t, String action, LocalDate date, String evidence, String sourceText) {
        String rawSymbol = json.str(t, "symbol");
        String symbol = resolveSymbol(rawSymbol);
        String label = action.charAt(0) + action.substring(1).toLowerCase(Locale.ROOT);
        if (!SpanVerifier.appearsIn(sourceText, evidence)) {
            return Extraction.review("The " + label.toLowerCase(Locale.ROOT) + " line quoted could not be found in the document.");
        }
        if (date == null || (!SpanVerifier.containsDate(evidence, date) && !SpanVerifier.containsDate(sourceText, date))) {
            return Extraction.review(label + (rawSymbol != null ? " of " + rawSymbol : "") + ": the record or allotment date is not stated.");
        }
        if (symbol == null) {
            return Extraction.review(label + " announced, but the stock (" + rawSymbol + ") could not be confirmed.");
        }
        if ("DEMERGER".equals(action)) {
            // The cost of the original shares is divided between the two companies in a ratio the
            // company publishes separately; without it, neither holding's cost can be stated.
            return Extraction.review("Demerger of " + symbol + (json.str(t, "new_symbol") != null ? " into " + json.str(t, "new_symbol") : "")
                + " — record it once the company's cost-apportionment ratio is known, so both holdings carry the right cost.");
        }
        BigDecimal from = json.decimal(t, "ratio_from");
        BigDecimal to = json.decimal(t, "ratio_to");
        Integer credited = json.integer(t, "quantity");
        boolean ratioStated = from != null && to != null && from.signum() > 0 && to.signum() > 0
            && SpanVerifier.containsAmount(evidence, from) && SpanVerifier.containsAmount(evidence, to);
        boolean unitsStated = "BONUS".equals(action) && credited != null && credited > 0
            && SpanVerifier.containsAmount(evidence, BigDecimal.valueOf(credited));
        if (!ratioStated && !unitsStated) {
            return Extraction.review(label + " of " + symbol + ": the ratio could not be read from the cited line.");
        }
        String newSymbol = "MERGER".equals(action) ? resolveSymbol(json.str(t, "new_symbol")) : null;
        if ("MERGER".equals(action) && newSymbol == null) {
            return Extraction.review("Merger of " + symbol + ": the company whose shares replace it could not be confirmed.");
        }
        return Extraction.ok(ParsedEmail.builder()
            .type(ParsedEmail.Type.CORPORATE_ACTION)
            .corporateAction(action)
            .symbol(symbol)
            .newSymbol(newSymbol)
            .ratioFrom(ratioStated ? from : null)
            .ratioTo(ratioStated ? to : null)
            .units(unitsStated ? BigDecimal.valueOf(credited) : null)
            .tradeDate(date)
            .sourceDescription("AI-extracted " + label.toLowerCase(Locale.ROOT) + ": " + symbol
                + (ratioStated ? " " + from.stripTrailingZeros().toPlainString() + ":" + to.stripTrailingZeros().toPlainString() : ""))
            .build());
    }

    // A contract note's futures and options rows: "NSEFO - BT_O OPTIDX NIFTY 27OCT26 22300.00 PE".
    private static final Pattern DERIVATIVE_ROW = Pattern.compile(
        "(?i)\\b(NSEFO|BSEFO|NFO|OPTIDX|OPTSTK|FUTIDX|FUTSTK|OPTCUR|FUTCUR)\\b|\\b\\d+(?:\\.\\d+)?\\s*(CE|PE)\\b");

    /**
     * Why a share purchase or sale the model read must not be booked, or null. A futures or
     * options row is not shares: Nifty puts were booked as Airtel and IndiGo shares, with an ISIN
     * taken from another row of the note. And the ticker must be the company the line prints —
     * the model read "HERO MOTORS LIMITED" as HEROMOTOCO, and its trades were priced at Hero
     * MotoCorp's ₹5,000 for weeks.
     */
    String refuseAsShareTrade(JsonNode t, String transactionType, String evidence) {
        if (!Set.of("BUY", "SELL", "RIGHTS", "BUYBACK").contains(transactionType) || evidence == null) return null;
        if (DERIVATIVE_ROW.matcher(evidence).find()) {
            return "This line is a futures or options trade, not shares, so it was not added to your holdings.";
        }
        String symbol = resolveSymbol(json.str(t, "symbol"), json.str(t, "isin"));
        if (symbol == null) return null;   // the usual "could not be confirmed" review follows
        String company = companyFor(symbol);
        if (company == null || printedAs(evidence, symbol, company)) return null;
        return "The line names " + printedName(evidence) + ", which is not " + company + " (" + symbol
            + "), the stock it was read as — confirm which stock this is before it is added.";
    }

    /** Whether a line names this stock: its ticker as a word, or the start of its company name. */
    static boolean printedAs(String evidence, String symbol, String company) {
        String ev = evidence.toUpperCase(Locale.ROOT);
        String bare = symbol.toUpperCase(Locale.ROOT).replaceAll("\\.(NS|BO)$", "");
        if (Pattern.compile("(?<![A-Z0-9])" + Pattern.quote(bare) + "(?![A-Z0-9])").matcher(ev).find()) return true;
        String key = companyName(company).replaceAll("[^A-Z0-9]", "");
        if (key.length() < 4) return true;   // too short to tell anything apart
        String prefix = key.substring(0, Math.min(12, key.length()));
        return ev.replaceAll("[^A-Z0-9]", "").contains(prefix)
            || com.marketai.gmail.parser.SecurityNames.squashed(evidence).contains(prefix);
    }

    /** The words before BUY/SELL in a contract-note row, for the review's wording. */
    private static String printedName(String evidence) {
        Matcher m = Pattern.compile("(?i)-\\s*[A-Z]\\s+(.+?)\\s+(BUY|SELL)\\b").matcher(evidence);
        return m.find() ? "\"" + m.group(1).trim() + "\"" : "another company";
    }

    /** The company name stored for a ticker, or null when it isn't known. */
    private String companyFor(String symbol) {
        String bare = symbol.toUpperCase(Locale.ROOT).replaceAll("\\.(NS|BO)$", "");
        for (Stock s : searchStocks(bare)) {
            String sym = s.getSymbol() == null ? "" : s.getSymbol().toUpperCase(Locale.ROOT).replaceAll("\\.(NS|BO)$", "");
            if (sym.equals(bare) && s.getName() != null && !s.getName().isBlank()
                    && !s.getName().replaceAll("[^A-Za-z0-9]", "").equalsIgnoreCase(bare)) return s.getName();
        }
        return null;
    }

    private ParsedEmail toEquityParsedEmail(JsonNode t, String transactionType, BigDecimal amount, LocalDate date) {
        String symbol = resolveSymbol(json.str(t, "symbol"), json.str(t, "isin"));
        BigDecimal price = json.decimal(t, "price");
        Integer quantity = json.integer(t, "quantity");

        if ("DIVIDEND".equals(transactionType)) {
            return ParsedEmail.builder()
                .type(ParsedEmail.Type.DIVIDEND)
                .symbol(json.str(t, "symbol"))
                .merchant(json.str(t, "merchant"))
                .amount(amount)
                .tradeDate(date)
                .sourceDescription("AI-extracted DIVIDEND: ₹" + amount)
                .build();
        }

        // Rights shares are bought at the issue price; shares tendered in a buyback are sold to
        // the company. Both move money and units like an ordinary trade.
        ParsedEmail.Type type = "SELL".equals(transactionType) || "BUYBACK".equals(transactionType) ? ParsedEmail.Type.TRADE_SELL
            : "BUY".equals(transactionType) || "RIGHTS".equals(transactionType) ? ParsedEmail.Type.TRADE_BUY : null;
        if (type == null || symbol == null || price == null || quantity == null) return null;
        String tradeNo = json.str(t, "trade_number");

        return ParsedEmail.builder()
            .type(type)
            .symbol(symbol)
            .quantity(quantity)
            .price(price)
            .charges(json.decimal(t, "charges_inr"))
            .tradeReference(tradeNo != null && !tradeNo.isBlank() ? tradeNo.trim() : null)
            .amount(amount)
            .isin(json.str(t, "isin"))
            .dpId(json.str(t, "dp_id"))
            .clientId(json.str(t, "client_id"))
            .tradeDate(date)
            .sourceDescription("AI-extracted " + ("RIGHTS".equals(transactionType) ? "rights allotment"
                : "BUYBACK".equals(transactionType) ? "buyback" : type.toString()) + ": " + symbol + " ₹" + amount)
            .build();
    }

    private static final java.util.regex.Pattern BROKER_CONFIRMATION_SUBJECT = java.util.regex.Pattern.compile(
        "(?i)margin statement|register of (funds|securities)|\\b(rof|ros)\\b|retention statement"
            + "|dp transaction|holding statement|funds statement|ledger statement|demat account statement");

    /** A broker's document that only confirms: never a contract note. */
    static boolean isBrokerConfirmationDocument(String domain, String subject) {
        return subject != null && com.marketai.document.classify.IssuerDomainRegistry.brokerFor(domain).isPresent()
            && !subject.toLowerCase(Locale.ROOT).contains("contract note")
            && BROKER_CONFIRMATION_SUBJECT.matcher(subject).find();
    }

    static final String BROKER_FUNDS_REASON = "A line from the broker's funds statement — money added to or paid "
        + "out of the trading account, not spending or income. The trades are booked from the contract notes.";

    /**
     * A cash line read from a broker's own mail (its funds or retention statement) is the trading
     * account's ledger, never the user's spending or income: m.Stock's statement listed each
     * ₹1 lakh pay-in twice, and both were booked as income.
     */
    static boolean isBrokerFundsLine(String domain, JsonNode t) {
        if (com.marketai.document.classify.IssuerDomainRegistry.brokerFor(domain).isEmpty()) return false;
        String instrument = t.path("instrument_type").asText("").toUpperCase(Locale.ROOT);
        String type = t.path("transaction_type").asText("").toUpperCase(Locale.ROOT);
        if ((instrument.isEmpty() || instrument.equals("BANK") || instrument.equals("UPI"))
                && (type.equals("DEBIT") || type.equals("CREDIT"))) {
            return true;
        }
        // m.Stock's "Fund Transfer" mail names an amount and a status and nothing else: read as a
        // share purchase it has no ticker, quantity or price. A line with none of a trade's own
        // fields is cash moving in the trading account, whatever the model called it.
        boolean noTradeFields = textOf(t, "symbol") == null && textOf(t, "isin") == null
            && !t.hasNonNull("quantity") && !t.hasNonNull("price") && !t.hasNonNull("units")
            && textOf(t, "scheme_name") == null;
        return noTradeFields && (instrument.isEmpty() || instrument.equals("EQUITY"))
            && (type.equals("BUY") || type.equals("SELL") || type.equals("DEBIT") || type.equals("CREDIT"));
    }

    static final String INVESTMENT_MONEY_REASON = "Money paid to or received from a broker or fund house — "
        + "awaiting the matching contract note, fund confirmation or mandate attribution, so it is not counted as spending or income.";

    // Credits that are money you already had moving around, not income. Matched against the
    // transaction's own line only.
    private static final String[][] NON_INCOME_CREDITS = {
        {"refund", "A refund of an earlier purchase — not income."},
        {"reversal", "A reversal of an earlier debit — not income."},
        {"reversed", "A reversal of an earlier debit — not income."},
        {"chargeback", "A chargeback of an earlier debit — not income."},
        {"payment received", "A credit card bill payment received on the card — a transfer, not income."},
        {"thank you for your payment", "A credit card bill payment received on the card — a transfer, not income."},
        {"fixed deposit", "A fixed deposit payout — the principal is not income."},
        {"recurring deposit", "A recurring deposit payout — the principal is not income."},
        {"maturity", "A deposit maturity payout — the principal is not income."},
        {"self transfer", "A transfer between your own accounts — not income."},
        {"own account", "A transfer between your own accounts — not income."},
    };

    /** Government / Income Tax Department refund (excess TDS/advance tax returned — neither taxable income nor a merchant refund). */
    private static final Pattern TAX_REFUND_WORDING = Pattern.compile(
        "(?i)\\b(?:itd\\s*tax\\s*refund|income\\s*tax\\s*refund|itd\\s*refund|cbdt|sbin0000tbu)\\b");

    static boolean isTaxRefund(String text) {
        return text != null && TAX_REFUND_WORDING.matcher(text).find();
    }

    /** "Please collect Rs. 1910.36 from agent": the refund is handed over in person, not credited anywhere. */
    static final Pattern COLLECT_FROM_AGENT = Pattern.compile(
        "(?i)\\bcollect\\b[^\\n]{0,60}\\bfrom\\s+(the\\s+|your\\s+)?agent\\b");

    static final String CARD_PAYMENT_REASON = "A credit card bill payment received on the card — a transfer, not income.";

    /**
     * A credit on a card statement that is the bill being paid. Only when the line itself is about
     * a card payment, so a "payment received" from a client on a bank statement still gets asked.
     */
    static boolean isCardBillPaymentCredit(String lowerLine) {
        return lowerLine.contains("thank you for your payment")
            || (lowerLine.contains("upicc/cr")
                && !lowerLine.contains("refund")
                && !lowerLine.contains("cashback")
                && !lowerLine.contains("waiver")
                && !lowerLine.contains("reversal"))
            || lowerLine.contains("cc payment")
            || (lowerLine.contains("payment received") && (lowerLine.contains("card") || lowerLine.contains("bbps")
                || lowerLine.contains("bill payment") || lowerLine.contains("thank you")));
    }

    private Extraction toBankOrUpiParsedEmail(JsonNode t, String transactionType, BigDecimal amount,
                                              LocalDate date, String evidence) {
        String merchant = json.str(t, "merchant");
        String paymentMethod = json.str(t, "payment_method");
        String subType = up(json.str(t, "sub_type"));
        String utr = json.str(t, "trade_number");
        if (subType != null) {
            Extraction special = bankSubType(subType, transactionType, merchant, paymentMethod, amount, date, evidence, utr);
            if (special != null) return special;
        }
        // Categorised from this transaction's own line, never the whole email: a statement's full
        // text contains every other line's merchants plus boilerplate footers ("mutual fund
        // investments are subject to market risks"), which used to give all 40 lines of a card
        // statement whichever category's keyword happened to appear first anywhere in it.
        String lineText = (merchant != null ? merchant + " " : "") + evidence;

        if ("CREDIT".equals(transactionType) && evidence != null && COLLECT_FROM_AGENT.matcher(evidence).find()) {
            return Extraction.noMoneyMoved("A cancelled ticket whose refund of ₹" + amount.toPlainString()
                + " is collected from the booking agent — no credit reaches your account, so nothing is booked.");
        }
        if ("CREDIT".equals(transactionType)) {
            String lower = lineText.toLowerCase(Locale.ROOT);
            if (lower.contains("opening balance")) {
                return Extraction.noMoneyMoved("An opening balance line — a balance, not money received.");
            }
            if (SpendCategorizer.categorize(lineText) == ExpenseCategory.INVESTMENT) {
                // Sale or redemption proceeds: the contract note or fund confirmation books them.
                return Extraction.noMoneyMoved(INVESTMENT_MONEY_REASON);
            }
            if (isCardBillPaymentCredit(lower)) {
                return Extraction.noMoneyMoved(CARD_PAYMENT_REASON + " (₹" + amount.toPlainString() + ")");
            }
            if (isTaxRefund(lineText)) {
                return Extraction.noMoneyMoved("An income tax refund (₹" + amount.toPlainString()
                    + ") — return of excess tax paid, not new taxable income.");
            }
            if (paymentMethod != null && CREDIT_CARD_METHOD.matcher(paymentMethod).find()
                    && !SALARY_WORDING.matcher(lineText).find()
                    && (CARD_CREDIT_WORDING.matcher(lineText).find() || REFUND_WORDING.matcher(lineText).find())) {
                return Extraction.ok(ParsedEmail.builder()
                    .type(ParsedEmail.Type.REFUND)
                    .merchant(merchant != null ? merchant : SpendCategorizer.extractMerchant(evidence))
                    .paymentMethod(paymentMethod)
                    .amount(amount)
                    .tradeDate(date)
                    .tradeReference(utr)
                    .sourceDescription("AI-extracted card credit: ₹" + amount
                        + (merchant != null ? " from " + merchant : ""))
                    .build());
            }
            if (lower.contains("refund")) {
                return Extraction.ok(ParsedEmail.builder()
                    .type(ParsedEmail.Type.REFUND)
                    .merchant(merchant != null ? merchant : SpendCategorizer.extractMerchant(evidence))
                    .paymentMethod(paymentMethod)
                    .amount(amount)
                    .tradeDate(date)
                    .tradeReference(utr)
                    .sourceDescription("AI-extracted refund: ₹" + amount
                        + (merchant != null ? " from " + merchant : ""))
                    .build());
            }
            for (String[] rule : NON_INCOME_CREDITS) {
                if (!lower.contains(rule[0])) continue;
                return Extraction.review(rule[1] + " (₹" + amount.toPlainString() + ")");
            }
            return Extraction.ok(ParsedEmail.builder()
                .type(ParsedEmail.Type.INCOME)
                .incomeSource("Other")
                .merchant(merchant)
                .paymentMethod(paymentMethod)
                .amount(amount)
                .tradeDate(date)
                .sourceDescription("AI-extracted credit: ₹" + amount + (merchant != null ? " from " + merchant : ""))
                .build());
        }
        if ("DEBIT".equals(transactionType)) {
            ExpenseCategory category = SpendCategorizer.categorize(lineText);
            // The extractor is told to call a card-bill payment "Account Transfer"; trusted when
            // the line itself is about a card, so a payment to a person can't be dropped from spend.
            if (category != ExpenseCategory.INVESTMENT
                    && ExpenseCategory.fromLabel(json.str(t, "category")) == ExpenseCategory.ACCOUNT_TRANSFER
                    && lineText.toLowerCase(Locale.ROOT).contains("card")) {
                category = ExpenseCategory.ACCOUNT_TRANSFER;
            }
            if (category == ExpenseCategory.INVESTMENT) {
                // Booking it as spend would double-count the investment once the AMC/RTA or
                // broker confirmation books the fund/stock side, which is the one booking source
                // for investments. Recorded against the ledger, not queued: asking about every
                // weekly SIP debit filled the review queue with the same question.
                return Extraction.noMoneyMoved(INVESTMENT_MONEY_REASON);
            }
            String resolvedMerchant = merchant != null ? merchant : SpendCategorizer.extractMerchant(lineText);
            // A debit whose payee could not be read and that matched no category could be a
            // transfer to the user's own account, a fund purchase or a card bill. Counting it as
            // spend inflated the month's expenses, so the user is asked instead.
            if (category == ExpenseCategory.UNCATEGORIZED
                    && (resolvedMerchant == null || resolvedMerchant.isBlank())) {
                return Extraction.ok(ParsedEmail.builder()
                    .type(ParsedEmail.Type.EXPENSE)
                    .category(category.getLabel())
                    .merchant("Payee not stated")
                    .paymentMethod(paymentMethod)
                    .amount(amount)
                    .tradeDate(date)
                    .needsCategory(true)
                    .sourceDescription("AI-extracted debit: ₹" + amount + " (the bank gave no payee)")
                    .build());
            }
            return Extraction.ok(ParsedEmail.builder()
                .type(ParsedEmail.Type.EXPENSE)
                .category(category.getLabel())
                .merchant(resolvedMerchant)
                .paymentMethod(paymentMethod)
                .amount(amount)
                .tradeDate(date)
                .sourceDescription("AI-extracted spend: ₹" + amount + (resolvedMerchant != null ? " at " + resolvedMerchant : ""))
                .build());
        }
        return Extraction.review("It was unclear whether this was money in or money out.");
    }

    /**
     * Bank lines that are not ordinary spending or income. Returns null to fall through to the
     * ordinary debit/credit handling.
     */
    private Extraction bankSubType(String subType, String direction, String merchant, String paymentMethod,
                                   BigDecimal amount, LocalDate date, String evidence, String reference) {
        boolean credit = "CREDIT".equals(direction);
        boolean debit = "DEBIT".equals(direction);
        switch (subType) {
            case "REFUND", "REVERSAL", "CASHBACK", "REWARD", "WAIVER" -> {
                if (!credit) return null;
                if (evidence != null && COLLECT_FROM_AGENT.matcher(evidence).find()) {
                    return Extraction.noMoneyMoved("A cancelled ticket whose refund of ₹" + amount.toPlainString()
                        + " is collected from the booking agent — no credit reaches your account, so nothing is booked.");
                }
                String line = ((merchant == null ? "" : merchant + " ") + evidence).toLowerCase(Locale.ROOT);
                if (isCardBillPaymentCredit(line)) {
                    return Extraction.noMoneyMoved(CARD_PAYMENT_REASON + " (₹" + amount.toPlainString() + ")");
                }
                // A refund reduces an earlier purchase instead of counting as income, so the
                // label must come from the line itself (or from a CR-marked credit card statement
                // line): a model calling a bank salary credit a "refund" would otherwise quietly
                // remove it from income.
                if (!isSupportedCreditReversal(paymentMethod, evidence, merchant)) {
                    return Extraction.review("The extractor called this ₹" + amount.toPlainString() + " credit a "
                        + subType.toLowerCase(Locale.ROOT) + ", but the line it quoted does not say so — confirm what it is.");
                }
                // Linked by the importer to the purchase it reverses, reducing that spend (or booked
                // directly as a fee/tax reversal or credit-card statement credit when applicable).
                return Extraction.ok(ParsedEmail.builder()
                    .type(ParsedEmail.Type.REFUND)
                    .merchant(merchant != null ? merchant : SpendCategorizer.extractMerchant(evidence))
                    .paymentMethod(paymentMethod)
                    .amount(amount)
                    .tradeDate(date)
                    .tradeReference(reference)
                    .sourceDescription("AI-extracted " + subType.toLowerCase(Locale.ROOT) + ": ₹" + amount
                        + (merchant != null ? " from " + merchant : ""))
                    .build());
            }
            case "FEE" -> {
                if (!debit) return null;
                return Extraction.ok(ParsedEmail.builder()
                    .type(ParsedEmail.Type.EXPENSE)
                    .category(ExpenseCategory.BANK_CHARGES.getLabel())
                    .merchant(merchant != null ? merchant : paymentMethod)
                    .paymentMethod(paymentMethod)
                    .amount(amount)
                    .tradeDate(date)
                    .sourceDescription("AI-extracted bank/card charge: ₹" + amount)
                    .build());
            }
            case "INTEREST" -> {
                if (!credit) return null;
                return Extraction.ok(ParsedEmail.builder()
                    .type(ParsedEmail.Type.INCOME)
                    .incomeSource("Interest")
                    .merchant(merchant != null ? merchant : paymentMethod)
                    .paymentMethod(paymentMethod)
                    .amount(amount)
                    .tradeDate(date)
                    .sourceDescription("AI-extracted savings interest: ₹" + amount)
                    .build());
            }
            case "EMI" -> {
                if (!debit) return null;
                return Extraction.ok(ParsedEmail.builder()
                    .type(ParsedEmail.Type.EXPENSE)
                    .category(ExpenseCategory.EMI.getLabel())
                    .merchant(merchant)
                    .paymentMethod(paymentMethod)
                    .amount(amount)
                    .tradeDate(date)
                    .sourceDescription("AI-extracted EMI: ₹" + amount + (merchant != null ? " to " + merchant : ""))
                    .build());
            }
            case "EMI_CONVERSION" -> {
                // The purchase was already booked as spend; the EMIs that follow repay it. Booking
                // the conversion, or each EMI as new spend, would count the purchase again.
                return Extraction.review("A purchase of ₹" + amount.toPlainString() + " was converted to EMIs"
                    + (merchant != null ? " (" + merchant + ")" : "") + ". The purchase is already counted as spending; "
                    + "record the loan under Loans if you want its instalments tracked.");
            }
            case "ATM_WITHDRAWAL" -> {
                // Cash leaves the tracked accounts and is spent untracked: counted as spending,
                // as before, so month totals don't silently drop the cash.
                if (!debit) return null;
                return Extraction.ok(ParsedEmail.builder()
                    .type(ParsedEmail.Type.EXPENSE)
                    .category(ExpenseCategory.UNCATEGORIZED.getLabel())
                    .merchant("ATM cash withdrawal")
                    .paymentMethod(paymentMethod)
                    .amount(amount)
                    .tradeDate(date)
                    .sourceDescription("AI-extracted cash withdrawal: ₹" + amount)
                    .build());
            }
            case "OWN_TRANSFER" -> {
                if (!credit && !debit) return null;
                if (credit && isCardBillPaymentCredit(((merchant == null ? "" : merchant + " ") + evidence).toLowerCase(Locale.ROOT))) {
                    return Extraction.noMoneyMoved(CARD_PAYMENT_REASON + " (₹" + amount.toPlainString() + ")");
                }
                return Extraction.ok(ParsedEmail.builder()
                    .type(ParsedEmail.Type.OWN_TRANSFER)
                    .incoming(credit)
                    .merchant(merchant)
                    .paymentMethod(paymentMethod)
                    .amount(amount)
                    .tradeDate(date)
                    .tradeReference(reference)
                    .sourceDescription("AI-extracted own-account transfer " + (credit ? "in" : "out") + ": ₹" + amount)
                    .build());
            }
            default -> { return null; }
        }
    }

    /**
     * Same guarantee as the extractors this replaces: an AI-proposed ticker is confirmed against
     * the real stock master, and an ambiguous one is refused rather than booked.
     */
    private String resolveSymbol(String candidate) {
        return resolveSymbol(candidate, null);
    }

    /**
     * Resolves what the model read as a stock to its listed symbol. Contract notes often give
     * the company name cut off at 20 characters ("HERO MOTOCORP LIMITE") rather than the ticker,
     * so a name is searched with its words kept and the corporate suffix dropped; the ISIN is the
     * last resort, for the live search to resolve.
     */
    private String resolveSymbol(String candidate, String isin) {
        if (candidate != null && !candidate.isBlank() && aliasService != null && READING_USER.get() != null) {
            Optional<com.marketai.learning.InstrumentAlias> alias = aliasService.lookup(READING_USER.get(),
                com.marketai.learning.InstrumentAlias.Kind.EQUITY, candidate, null);
            if (alias.isPresent() && alias.get().getResolvedCode() != null && !hasConflictingIsin(alias.get().getResolvedCode(), isin)) {
                return alias.get().getResolvedCode();
            }
        }
        if (candidate != null && !candidate.isBlank()) {
            String upper = candidate.trim().toUpperCase(Locale.ROOT).replaceAll("[^A-Z0-9&-]", "");
            if (!upper.isEmpty()) {
                List<Stock> hits = searchStocks(upper);
                for (Stock s : hits) {
                    if (upper.equalsIgnoreCase(s.getSymbol())) return s.getSymbol();
                }
                if (hits.size() == 1) return hits.get(0).getSymbol();
            }
            // A one-word company ("BSE LIMITED" → "BSE") is a name too, but is only taken when the
            // stock master's own name or ticker is that word exactly — never on a partial hit.
            String name = companyName(candidate);
            if (name.contains(" ")) {
                String byName = pickByName(searchStocks(name), name);
                if (byName != null) return byName;
            } else if (name.length() >= 2) {
                String single = exactSingleWord(searchStocks(name), name);
                if (single != null) return single;
            }
            String abbreviated = byAbbreviatedTicker(name);
            if (abbreviated != null && !hasConflictingIsin(abbreviated, isin)) return abbreviated;
        }
        String stated = isin == null ? null : isin.trim().toUpperCase(Locale.ROOT);
        if (stated != null && ISIN.matcher(stated).matches()) {
            // The ISIN names exactly one security. A contract note prints a company's name cut off
            // or in an old form ("ATHER ENERGY LIMITED", "GMR INFRASTR"), but the position the
            // user already holds carries its ISIN, which is the surest way to the ticker.
            String held = heldSymbolForIsin(stated);
            if (held != null) return held;
            List<Stock> hits = searchStocks(stated);
            if (hits.size() == 1) return hits.get(0).getSymbol();
        }
        return null;
    }

    /**
     * A ticker that is the company's name with some letters dropped ("PACEDIGITK" for "Pace Digitek
     * Limited"): the ticker must be at least six characters, start like the name, and be a
     * subsequence of it, and exactly one listed stock found by the name's first word may qualify.
     */
    private String byAbbreviatedTicker(String name) {
        String squashed = name == null ? "" : name.replaceAll("[^A-Z0-9]", "");
        String firstWord = name == null || name.isBlank() ? "" : name.trim().split("\\s+")[0];
        if (squashed.length() < 8 || firstWord.length() < 4) return null;
        List<Stock> fits = new ArrayList<>();
        for (Stock s : searchStocks(firstWord)) {
            String sym = s.getSymbol() == null ? "" : s.getSymbol().toUpperCase(Locale.ROOT).replaceAll("\\.(NS|BO)$", "");
            if (sym.length() >= 6 && sym.length() < squashed.length() && sym.regionMatches(0, squashed, 0, 4)
                    && isSubsequence(sym, squashed)) fits.add(s);
        }
        return fits.size() == 1 ? fits.get(0).getSymbol() : null;
    }

    private static boolean isSubsequence(String small, String large) {
        int at = 0;
        for (int i = 0; i < large.length() && at < small.length(); i++) if (large.charAt(i) == small.charAt(at)) at++;
        return at == small.length();
    }

    /** Whether the holdings already tie this ISIN to a different ticker than the one a name suggested. */
    private boolean hasConflictingIsin(String symbol, String isin) {
        String stated = isin == null ? null : isin.trim().toUpperCase(Locale.ROOT);
        if (stated == null || !ISIN.matcher(stated).matches()) return false;
        String held = heldSymbolForIsin(stated);
        return held != null && !held.replaceAll("\\.(NS|BO)$", "").equalsIgnoreCase(symbol.replaceAll("\\.(NS|BO)$", ""));
    }

    /** The one ticker holdings carry for this ISIN (".NS"/".BO" variants of it count as one), else null. */
    private String heldSymbolForIsin(String isin) {
        if (holdingRepository == null) return null;
        try {
            java.util.Map<String, String> byBare = new java.util.LinkedHashMap<>();
            for (String sym : holdingRepository.findEquitySymbolsByIsin(isin)) {
                if (sym == null || sym.isBlank()) continue;
                byBare.putIfAbsent(sym.toUpperCase(Locale.ROOT).replaceAll("\\.(NS|BO)$", ""), sym);
            }
            return byBare.size() == 1 ? byBare.values().iterator().next() : null;
        } catch (RuntimeException e) {
            log.debug("Holding lookup by ISIN {} failed: {}", isin, e.getMessage());
            return null;
        }
    }

    private static String exactSingleWord(List<Stock> hits, String word) {
        List<Stock> exact = hits.stream()
            .filter(s -> word.equalsIgnoreCase(s.getSymbol()) || (s.getName() != null && companyName(s.getName()).equals(word)))
            .toList();
        return exact.size() == 1 ? exact.get(0).getSymbol() : null;
    }

    private static final Pattern ISIN = Pattern.compile("IN[A-Z0-9]{9}[0-9]");
    // "LIMITED" and every cut-off form of it, plus the usual short forms.
    private static final Pattern CORPORATE_SUFFIX =
        Pattern.compile("(\\s+(LIMITED|LIMITE|LIMIT|LIMI|LIM|LTD|LT|PVT|PRIVATE|CO|CORP|INC))+\\.?$");

    /** "Hero MotoCorp Limite" → "HERO MOTOCORP": upper-cased, punctuation dropped, suffix removed. */
    static String companyName(String raw) {
        String s = raw.trim().toUpperCase(Locale.ROOT).replaceAll("[^A-Z0-9& ]", " ").replaceAll("\\s+", " ").trim();
        String stripped = CORPORATE_SUFFIX.matcher(s).replaceAll("").trim();
        String canonical = com.marketai.gmail.parser.SecurityNames.canonical(stripped);
        return canonical.isEmpty() ? stripped : canonical;
    }

    /** The one hit whose name is, or starts with, the given company name — else none. */
    private static String pickByName(List<Stock> hits, String name) {
        List<Stock> exact = hits.stream().filter(s -> s.getName() != null && companyName(s.getName()).equals(name)).toList();
        if (exact.size() == 1) return exact.get(0).getSymbol();
        List<Stock> prefix = hits.stream().filter(s -> s.getName() != null && companyName(s.getName()).startsWith(name)).toList();
        if (prefix.size() == 1) return prefix.get(0).getSymbol();
        return hits.size() == 1 ? hits.get(0).getSymbol() : null;
    }

    private List<Stock> searchStocks(String query) {
        try {
            return marketDataService.searchStocks(query);
        } catch (Exception e) {
            log.debug("Stock search failed while resolving '{}': {}", query, e.getMessage());
            return List.of();
        }
    }

    private static String up(String s) {
        return s == null ? null : s.trim().toUpperCase(Locale.ROOT);
    }

    private static LocalDate parseDate(String s) {
        if (s == null) return null;
        try {
            return LocalDate.parse(s.trim(), DateTimeFormatter.ISO_LOCAL_DATE);
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * A bank or UPI payment to or from the account holder themself ("Transferred to Mr. PRITAM
     * KUMARSI", "VPA x@ybl (PRITAM KUMAR SINGH)") is money moved between their own accounts:
     * neither spending nor income.
     */
    static void markOwnTransfer(JsonNode t, String holderName) {
        if (!(t instanceof com.fasterxml.jackson.databind.node.ObjectNode o) || holderName == null) return;
        String instrument = o.path("instrument_type").asText("");
        if (!"BANK".equalsIgnoreCase(instrument) && !"UPI".equalsIgnoreCase(instrument)) return;
        JsonNode sub = o.get("sub_type");
        if (sub != null && !sub.isNull() && !sub.asText().isBlank()) return;
        JsonNode merchant = o.get("merchant");
        if (merchant != null && !merchant.isNull() && BankAlertParsers.isHolder(merchant.asText(), holderName)) {
            o.put("sub_type", "OWN_TRANSFER");
        }
    }

    static final String EXCHANGE_ALERT_REASON = "An exchange's trade alert — the same trades are booked from your "
        + "broker's contract note, which carries the trade date and charges this alert leaves out.";

    /**
     * The exchange's "Trades executed" alert, sent for every trade a broker reports. It repeats
     * the contract note without the trade date, so booking from it as well would double-count.
     */
    static boolean isDepositoryMovementNotice(String domain, String subject) {
        if (domain == null || subject == null) return false;
        String d = domain.toLowerCase(Locale.ROOT);
        String s = subject.toLowerCase(Locale.ROOT);
        // Full monthly NSDL/CDSL Consolidated Account Statements carry holdings/MF summaries and
        // must still flow through CAS parsing — never suppress them as movement-only alerts.
        if (s.contains("consolidated account statement") || s.matches(".*\\be?-?cas\\b.*")) {
            return false;
        }
        boolean isCdsl = d.equals("cdslindia.co.in") || d.endsWith(".cdslindia.co.in")
            || d.equals("cdslindia.com") || d.endsWith(".cdslindia.com");
        if (isCdsl) {
            return s.contains("transactions in your demat account")
                || s.contains("statement of transactions")
                || (s.contains("demat") && (s.contains("transaction") || s.contains("debit") || s.contains("credit") || s.contains("alert")));
        }
        boolean isNsdl = d.equals("nsdl.co.in") || d.endsWith(".nsdl.co.in")
            || d.equals("nsdl.com") || d.endsWith(".nsdl.com");
        if (isNsdl) {
            return (s.contains("demat") && (s.contains("transaction") || s.contains("debit") || s.contains("credit")
                    || s.contains("movement") || s.contains("alert")))
                || s.contains("statement of transactions")
                || s.contains("nsdl sms alert")
                || s.contains("speed-e");
        }
        return false;
    }

    static boolean isExchangeTradeAlert(String domain, String subject) {
        if (domain == null || subject == null) return false;
        String d = domain.toLowerCase(Locale.ROOT);
        return (d.equals("nse.co.in") || d.endsWith(".nse.co.in") || d.equals("bseindia.com") || d.endsWith(".bseindia.com"))
            && subject.toLowerCase(Locale.ROOT).contains("trades executed");
    }

    /**
     * Settles one attachment of an exchange's trade alert from its sender and subject alone: the
     * questions an earlier read left about it, and about the alert email itself, are cleared and
     * their events closed. Returns the number of review items cleared.
     */
    public int settleExchangeAlertAttachment(Long userId, String gmailMessageId, String filename) {
        int base = attachmentItemIndexBase(filename);
        int whole = EmailReviewService.WHOLE_EMAIL_ITEM_INDEX;
        ledger.resolveItemRange(userId, gmailMessageId, base - 1, base + 999, EXCHANGE_ALERT_REASON);
        ledger.resolveItemRange(userId, gmailMessageId, whole, whole + 1, EXCHANGE_ALERT_REASON);
        return emailReviewService.clearAttachmentItems(userId, gmailMessageId, base - 1, base + 999)
            + emailReviewService.clearAttachmentItems(userId, gmailMessageId, whole, whole + 1);
    }

    static final String SENDER_BLOCK_PREFIX = "Sender could not be verified — ";

    /**
     * True when every question left about this attachment is the sender check refusing a domain
     * it now accepts: those lines were set aside unread, so only a fresh read brings them back.
     * Only the header check's refusals count; the model naming another issuer can recur on a re-read.
     */
    public boolean heldOnlyByStaleSenderCheck(Long userId, String gmailMessageId, String filename, String sender) {
        if (gmailMessageId == null || filename == null || !senderTrustEvaluator.evaluate(sender).permitsAutoImport()) return false;
        int base = attachmentItemIndexBase(filename);
        List<com.marketai.ai.review.entity.EmailReviewItem> items =
            emailReviewService.pendingInRange(userId, gmailMessageId, base - 1, base + 999);
        return !items.isEmpty() && items.stream().allMatch(i -> i.getReviewReason() != null
            && i.getReviewReason().startsWith(SENDER_BLOCK_PREFIX + "Display name claims"));
    }

    /** True when a claimed issuer isn't among the domains {@link IssuerDomainRegistry} lists for it. */
    boolean issuerNotSupportedByDomain(String claimedIssuer, String domain) {
        if (claimedIssuer == null || claimedIssuer.isBlank() || domain == null) return false;
        // The classifier answers from a fixed list; OTHER means none of those, not a claim to be
        // someone else. Counted as a mismatch, it held every ICICI Prudential, SBI MF, Axis MF and
        // Nippon email for review as "sender could not be verified".
        if (claimedIssuer.equalsIgnoreCase("OTHER") || claimedIssuer.equalsIgnoreCase("null")) return false;
        Optional<String> verified = IssuerDomainRegistry.issuerFor(domain);
        if (verified.isEmpty()) return false; // unknown domain — not evidence of spoofing on its own
        // Registrars send on behalf of AMCs and listed companies (an SBI Mutual Fund purchase
        // confirmation or a PFC dividend notice both arrive from CAMS/KFintech), so a different
        // named issuer there is the normal case, not impersonation.
        if (Set.of("CAMS", "KFintech", "MF Central").contains(verified.get())) return false;
        String v = brand(verified.get());
        String c = brand(claimedIssuer);
        if (v.isEmpty() || c.isEmpty()) return false;
        return !v.contains(c) && !c.contains(v);
    }

    /**
     * The issuer's brand without what kind of business it is: the classifier's HDFC_AMC and
     * AXIS_BANK name the same houses as the registry's "HDFC Mutual Fund" and "Axis Mutual Fund".
     */
    static String brand(String issuer) {
        String s = issuer.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", "");
        return s.replaceAll("(mutualfund|assetmanagement|amc|mf|bank|securities|capital|broking|ltd|limited|india)+$", "");
    }
}
