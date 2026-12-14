package com.marketai.gmail.service;

import com.marketai.ai.audit.entity.AiAuditTrail;
import com.marketai.ai.audit.repository.AiAuditTrailRepository;
import com.marketai.ai.review.entity.EmailReviewItem;
import com.marketai.ai.review.entity.ReviewGroup;
import com.marketai.ai.review.entity.ReviewStatus;
import com.marketai.ai.review.repository.EmailReviewItemRepository;
import com.marketai.ai.review.service.ReviewReasonCode;
import com.marketai.auth.entity.User;
import com.marketai.auth.repository.UserRepository;
import com.marketai.common.ledger.Provenance;
import com.marketai.expense.entity.Expense;
import com.marketai.expense.entity.ExpenseCategory;
import com.marketai.expense.repository.ExpenseRepository;
import com.marketai.gmail.entity.ImportedTransactionFingerprint;
import com.marketai.gmail.ledger.EmailFinancialEvent;
import com.marketai.gmail.ledger.EmailFinancialEventRepository;
import com.marketai.gmail.ledger.EventState;
import com.marketai.gmail.parser.ParsedEmail;
import com.marketai.gmail.repository.ImportedTransactionFingerprintRepository;
import com.marketai.learning.LearningStatus;
import com.marketai.learning.SipMandateRule;
import com.marketai.learning.SipMandateRuleRepository;
import com.marketai.income.entity.Income;
import com.marketai.income.entity.IncomeSource;
import com.marketai.income.repository.IncomeRepository;
import com.marketai.portfolio.dto.AddHoldingRequest;
import com.marketai.portfolio.entity.Holding;
import com.marketai.portfolio.entity.Portfolio;
import com.marketai.portfolio.entity.Transaction;
import com.marketai.portfolio.repository.HoldingRepository;
import com.marketai.portfolio.repository.PortfolioRepository;
import com.marketai.portfolio.repository.TransactionRepository;
import com.marketai.portfolio.service.PortfolioService;
import com.marketai.statement.domain.ProcessingStatus;
import com.marketai.statement.domain.Statement;
import com.marketai.statement.domain.StatementFormat;
import com.marketai.statement.domain.StatementSourceKind;
import com.marketai.statement.domain.StatementType;
import com.marketai.statement.repo.StatementRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * End-to-end verification for all 7 review-queue auto-resolution buckets so re-evaluation drives
 * "To review" down to 0 and parks auto-waiting parser gaps in "Waiting / auto-retry" (RETRY_PENDING).
 */
@SpringBootTest
@ActiveProfiles("test")
@Transactional
class ReviewQueueAutoResolutionIntegrationTest {

    @Autowired private UserRepository users;
    @Autowired private ExpenseRepository expenses;
    @Autowired private IncomeRepository incomes;
    @Autowired private EmailReviewItemRepository reviewItems;
    @Autowired private AiAuditTrailRepository auditRepo;
    @Autowired private EmailFinancialEventRepository events;
    @Autowired private PortfolioRepository portfolios;
    @Autowired private HoldingRepository holdings;
    @Autowired private TransactionRepository transactions;
    @Autowired private PortfolioService portfolioService;
    @Autowired private StatementRepository statements;
    @Autowired private ImportedTransactionFingerprintRepository fingerprints;
    @Autowired private SipMandateRuleRepository mandateRules;
    @Autowired private ParsedEmailImporter importer;
    @Autowired private ReviewReevaluationService reevaluation;

    private User user;

    @BeforeEach
    void setUp() {
        user = users.save(User.builder()
            .email("auto-resolve-" + System.nanoTime() + "@example.com")
            .name("Test User")
            .password("x")
            .build());
    }

    // ── Bucket 1: Monthly bank/card statement duplicates ──────────────────────

    @Test
    @DisplayName("Bucket 1: statement-sourced duplicates auto-reconcile silently on import (±2 days) and existing open items close immediately")
    void monthlyStatementDuplicatesAutoReconcileAndClose() throws Exception {
        // Daily alerts already booked these transactions.
        Expense e1 = expenses.save(Expense.builder()
            .userId(user.getId()).description("Flipkart Internet Private").merchant("Flipkart Internet Private")
            .amount(new BigDecimal("1889.00")).category(ExpenseCategory.SHOPPING)
            .expenseDate(LocalDate.of(2026, 10, 31)).sourceEmailId("alert-flipkart").build());
        Income inc1 = incomes.save(Income.builder()
            .userId(user.getId()).source(IncomeSource.OTHER).description("Salary credit")
            .amount(new BigDecimal("219859.00")).incomeDate(LocalDate.of(2026, 11, 30))
            .sourceEmailId("alert-salary").build());

        // Monthly statement repeats the expense (+1 day posting lag) and credit: silently DUPLICATE, no exception.
        var stmtExp = importer.importParsedEmail(user.getId(), user, ParsedEmail.builder()
            .type(ParsedEmail.Type.EXPENSE).merchant("Flipkart Internet Private")
            .amount(new BigDecimal("1889.00")).tradeDate(LocalDate.of(2026, 11, 1))
            .sourceAttachmentId("att-regalia-nov").extractionMethod(Provenance.PDF_LLM)
            .sourceDescription("AI-extracted spend: ₹1889.0 at Flipkart Internet Private").build(), "stmt-regalia-nov");
        var stmtInc = importer.importParsedEmail(user.getId(), user, ParsedEmail.builder()
            .type(ParsedEmail.Type.INCOME).merchant("ACME")
            .amount(new BigDecimal("219859.00")).tradeDate(LocalDate.of(2026, 11, 30))
            .sourceAttachmentId("att-hdfc-nov").extractionMethod(Provenance.PDF_LLM)
            .sourceDescription("AI-extracted credit: ₹219859.0").build(), "stmt-hdfc-nov");

        assertThat(stmtExp).isEqualTo(ParsedEmailImporter.ImportOutcome.DUPLICATE);
        assertThat(stmtInc).isEqualTo(ParsedEmailImporter.ImportOutcome.DUPLICATE);

        // Existing open statement-duplicate review items created just now (within grace window) close immediately.
        reviewItems.save(EmailReviewItem.builder()
            .userId(user.getId()).gmailMessageId("stmt-regalia-nov").itemIndex(1031000)
            .sender("Emailstatements.cards@hdfcbank.net")
            .subject("Your HDFC Bank - Regalia Gold Credit Card Statement - November-2026")
            .proposedType("OTHER_EXPENSE").amount(new BigDecimal("1889.00")).transactionDate(LocalDate.of(2026, 10, 31))
            .reviewReason("A ₹1889.0 expense (Flipkart Internet Private) on 2026-10-31 is already recorded from another source (expense #" + e1.getId() + ") — accept only if this is a separate payment.")
            .status(ReviewStatus.PENDING).build());
        reviewItems.save(EmailReviewItem.builder()
            .userId(user.getId()).gmailMessageId("stmt-hdfc-nov").itemIndex(1390010)
            .sender("hdfcbanksmartstatement@hdfcbank.net")
            .subject("HDFC Bank Combined Email Statement for November-2026")
            .proposedType("OTHER_EXPENSE").amount(new BigDecimal("122847.00")).transactionDate(LocalDate.of(2026, 11, 20))
            .reviewReason("An identical transaction (AI-extracted EMI: ₹122847.0 to CRED Club, 2026-11-20) was already recorded from another email — accept only if this is a separate one.")
            .status(ReviewStatus.PENDING).build());
        reviewItems.save(EmailReviewItem.builder()
            .userId(user.getId()).gmailMessageId("stmt-hdfc-nov").itemIndex(1390017)
            .sender("hdfcbanksmartstatement@hdfcbank.net")
            .subject("HDFC Bank Combined Email Statement for November-2026")
            .proposedType("OTHER_INCOME").amount(new BigDecimal("219859.00")).transactionDate(LocalDate.of(2026, 11, 30))
            .reviewReason("A ₹219859.0 credit (AI-extracted credit: ₹219859.0) on 2026-11-30 is already recorded from another source (income #" + inc1.getId() + ") — accept only if this is a separate credit.")
            .status(ReviewStatus.PENDING).build());

        var result = reevaluation.run(user);

        assertThat(result.ignored()).isEqualTo(3);
        assertThat(reviewItems.findByUserIdAndStatusOrderByCreatedAtDesc(user.getId(), ReviewStatus.PENDING)).isEmpty();
    }

    // ── Bucket 2: ICICI statement chunk-split + shifted-row stale items ───────

    @Test
    @DisplayName("Bucket 2: ICICI split-chunk row repairs date/span, shifted rows clear via resolveSuperseded even when part 1 is unavailable")
    void iciciStatementSplitChunkAndShiftedRowsAutoResolve() {
        String msgId = "msg-icici-1528";
        String from = "Estatement <estatement@icici.bank.in>";
        String subj = "ICICI Bank Statement from November 01, 2026 to November 30, 2026 for XXXXXXXX1528";

        // Part 1 ends right after the date + merchant of the ₹2,800 row (no raw_output — simulated token truncation).
        String part1Body = """
            23-11-2026
            Indian Railways
            UPI/Indian Rai/XX15ER@sbi/Payment fr/State
            10.00 31,628.36
            23-11-2026
            HOTEL ALPHA
            """;
        String part2Body = """
            UPI/HOTEL ALPH/XXpay@icici/Payment fr/ICICI
            Bank/000000001727/IBL0e8ee1695
            78
            2,800.00 28,828.36
            24-11-2026
            MERCHANT BETA
            UPI/MERCHANT B/XX01@okaxis/Payment fr/INDUSIND
            B/000000003126/IBL7c2f0019aa
            127.00 28,701.36
            """;

        auditRepo.save(AiAuditTrail.builder()
            .userId(user.getId()).task("EMAIL_LLM_EXTRACT").referenceId(msgId)
            .prompt("From: " + from + "\nSubject: " + subj + " (part 1 of 2)\n\n" + part1Body)
            .rawOutput(null).status("UNAVAILABLE").build());
        String part2Output = """
            {
              "transactions": [
                {
                  "instrument_type": "UPI", "transaction_type": "DEBIT",
                  "transaction_date": "2026-11-24", "amount_inr": 2800.00,
                  "merchant": "HOTEL ALPHA", "payment_method": "ICICI Bank UPI", "status": "SUCCESS",
                  "evidence": "24-11-2026 HOTEL ALPHA UPI/HOTEL ALPH/XXpay@icici/Payment fr/ICICI Bank/000000001727/IBL0e8ee1695 78 2,800.00 28,828.36"
                },
                {
                  "instrument_type": "UPI", "transaction_type": "DEBIT",
                  "transaction_date": "2026-11-24", "amount_inr": 77.00,
                  "merchant": "MERCHANT BETA", "payment_method": "ICICI Bank UPI", "status": "SUCCESS",
                  "evidence": "24-11-2026 MERCHANT BETA UPI/MERCHANT B/XX01@okaxis/Payment fr/INDUSIND B/000000003126/IBL7c2f0019aa 127.00 28,701.36"
                }
              ],
              "confidence": 0.95
            }
            """;
        auditRepo.save(AiAuditTrail.builder()
            .userId(user.getId()).task("EMAIL_LLM_EXTRACT").referenceId(msgId)
            .prompt("From: " + from + "\nSubject: " + subj + " (part 2 of 2)\n\n" + part2Body)
            .rawOutput(part2Output).status("ACCEPTED").build());

        // Ledger attachment rows so StoredEmailRereader knows these belong to the PDF attachment (base 1770000).
        events.save(EmailFinancialEvent.builder()
            .userId(user.getId()).gmailMessageId(msgId).eventKey("d1770000:e0").itemIndex(1770000)
            .attachmentId("att-icici").attachmentName("icici.pdf").documentHash("h-icici").extractionMethod(Provenance.PDF_LLM)
            .eventType("UPI/DEBIT").state(EventState.REQUIRES_REVIEW).build());
        events.save(EmailFinancialEvent.builder()
            .userId(user.getId()).gmailMessageId(msgId).eventKey("d1770000:e1").itemIndex(1770001)
            .attachmentId("att-icici").attachmentName("icici.pdf").documentHash("h-icici").extractionMethod(Provenance.PDF_LLM)
            .eventType("UPI/DEBIT").state(EventState.REQUIRES_REVIEW).build());

        // Second row was already imported on an earlier pass; both stale review items carry masked •••• digits.
        expenses.save(Expense.builder()
            .userId(user.getId()).description("MERCHANT BETA").merchant("MERCHANT BETA")
            .amount(new BigDecimal("127.00")).category(ExpenseCategory.UNCATEGORIZED)
            .expenseDate(LocalDate.of(2026, 11, 24)).sourceEmailId(msgId).build());

        reviewItems.save(EmailReviewItem.builder()
            .userId(user.getId()).gmailMessageId(msgId).itemIndex(1770000)
            .sender(from).subject(subj).proposedType("UNKNOWN")
            .reviewReason("The figures for [amount_inr, transaction_date] could not be found in the email text, so they were not trusted.")
            .evidence("24-11-2026 HOTEL ALPHA UPI/HOTEL ALPH/XXpay@icici/Payment fr/ICICI Bank/••••1727/IBL0e8ee1695 78 2,800.00 28,828.36")
            .status(ReviewStatus.PENDING).build());
        reviewItems.save(EmailReviewItem.builder()
            .userId(user.getId()).gmailMessageId(msgId).itemIndex(1770001)
            .sender(from).subject(subj).proposedType("UNKNOWN")
            .reviewReason("The amount ₹77.0 does not appear in the line it was read from, so it was not trusted.")
            .evidence("24-11-2026\nMERCHANT BETA\nUPI/MERCHANT B/XX01@okaxis/Payment fr/INDUSIND\nB/••••3126/IBL7c2f0019aa\n127.00 28,701.36")
            .status(ReviewStatus.PENDING).build());

        var report = reevaluation.reevaluate(user, true);

        assertThat(report.stillOpen()).isZero();
        assertThat(reviewItems.findByUserIdAndStatusOrderByCreatedAtDesc(user.getId(), ReviewStatus.PENDING)).isEmpty();
        assertThat(expenses.findByUserIdAndExpenseDateBetweenOrderByExpenseDateDesc(
            user.getId(), LocalDate.of(2026, 11, 23), LocalDate.of(2026, 11, 23)))
            .anyMatch(e -> e.getAmount().compareTo(new BigDecimal("2800.00")) == 0);
    }

    @Test
    @DisplayName("Bucket 2b: chunking splits multi-line bank statements on date boundaries, never mid-row")
    void chunkingSplitsOnDateRowBoundaries() {
        StringBuilder sb = new StringBuilder();
        for (int i = 1; i <= 25; i++) {
            sb.append(String.format("%02d-11-2026\nMERCHANT %02d\nUPI/MERCHANT/XX@bank/ref%02d\n%d.00 %d.00\n",
                i, i, i, i * 10, 50000 - i * 10));
        }
        List<String> chunks = EmailLLMParserService.chunk(sb.toString(), 400);
        assertThat(chunks.size()).isGreaterThan(2);
        for (int i = 1; i < chunks.size(); i++) {
            assertThat(chunks.get(i)).matches("(?s)^\\d{2}-11-2026\\b.*");
        }
    }

    // ── Bucket 3: NATCO & Emami dividend intimations ─────────────────────────

    @Test
    @DisplayName("Bucket 3: NATCO (27 th November, 20266) and Emami (19/ 11/ 2026) dividends auto-import on re-evaluation")
    void dividendIntimationsWithQuirkyDatesAutoImport() {
        // NATCO
        String natcoMsg = "msg-natco-div";
        String natcoFrom = "enotices@nsdl.com";
        String natcoSubj = "NATCO Pharma Limited - Intimation regarding Payment of 2nd Interim dividend";
        String natcoPrompt = "From: " + natcoFrom + "\nSubject: " + natcoSubj + "\n\n"
            + "09.\nDate of Remittance\n27 th November, 20266\n13. Net Dividend Amount (Rs.) 12.50\n";
        String natcoOut = """
            {"transactions":[{"instrument_type":"EQUITY","transaction_type":"DIVIDEND","symbol":"NATCOPHARM",
              "transaction_date":"2026-11-27","amount_inr":12.50,"merchant":"NATCO Pharma Limited",
              "status":"SUCCESS","evidence":"13. Net Dividend Amount (Rs.) 12.50"}],"confidence":0.95}
            """;
        auditRepo.save(AiAuditTrail.builder().userId(user.getId()).task("EMAIL_LLM_EXTRACT").referenceId(natcoMsg)
            .prompt(natcoPrompt).rawOutput(natcoOut).status("REVIEW_REQUIRED").build());
        reviewItems.save(EmailReviewItem.builder().userId(user.getId()).gmailMessageId(natcoMsg).itemIndex(0)
            .sender(natcoFrom).subject(natcoSubj).proposedType("UNKNOWN")
            .reviewReason("The date 2026-11-27 is not stated in the document, so it was not trusted.")
            .evidence("13. Net Dividend Amount (Rs.) 12.50").status(ReviewStatus.PENDING).build());

        // Emami
        String emamiMsg = "msg-emami-div";
        String emamiFrom = "Emami Limited <gogreen@cdslindia.co.in>";
        String emamiSubj = "Emami Limited Intimation regarding payment of 1st Interim dividend";
        String emamiPrompt = "From: " + emamiFrom + "\nSubject: " + emamiSubj + "\n\n"
            + "12.\nDate of credit\n19/ 11/ 2026\nNet Dividend Rs. 1000 /-\n";
        String emamiOut = """
            {"transactions":[{"instrument_type":"EQUITY","transaction_type":"DIVIDEND","symbol":null,
              "transaction_date":"2026-11-19","amount_inr":1000,"merchant":"Emami Limited",
              "status":"SUCCESS","evidence":"Net Dividend Rs. 1000 /-"}],"confidence":1.0}
            """;
        auditRepo.save(AiAuditTrail.builder().userId(user.getId()).task("EMAIL_LLM_EXTRACT").referenceId(emamiMsg)
            .prompt(emamiPrompt).rawOutput(emamiOut).status("REVIEW_REQUIRED").build());
        reviewItems.save(EmailReviewItem.builder().userId(user.getId()).gmailMessageId(emamiMsg).itemIndex(0)
            .sender(emamiFrom).subject(emamiSubj).proposedType("UNKNOWN")
            .reviewReason("The date 2026-11-19 is not stated in the document, so it was not trusted.")
            .evidence("Net Dividend Rs. 1000 /-").status(ReviewStatus.PENDING).build());

        var report = reevaluation.reevaluate(user, true);

        assertThat(report.stillOpen()).isZero();
        List<Income> saved = incomes.findByUserIdAndIncomeDateBetweenOrderByIncomeDateDesc(
            user.getId(), LocalDate.of(2026, 11, 1), LocalDate.of(2026, 11, 30));
        assertThat(saved).extracting(Income::getAmount)
            .usingElementComparator(BigDecimal::compareTo)
            .containsExactlyInAnyOrder(new BigDecimal("12.50"), new BigDecimal("1000.00"));
    }

    // ── Bucket 4: IDFC FIRST Wealth Credit Card UPICC/CR credits ─────────────

    @Test
    @DisplayName("Bucket 4: IDFC FIRST Wealth UPICC/CR credits (masked evidence) auto-resolve and CR-marked cashback/waiver/merchant credits auto-import")
    void idfcCardStatementCreditsAutoImport() {
        String msgId = "msg-idfc-stmt";
        String from = "IDFC FIRST Bank <statement@idfcfirst.bank.in>";
        String subj = "Your FIRST Wealth Credit Card Statement";
        String body = """
            Payments & Other Credits
            23 Sep 26
            UPICC/CR/000000002666/Google
            /utib/gpayref/UPI 197.00 CR
            30 Sep 26
            UPICC/CR/000000002736/Google
            /utib/gpayref/UPI 149.00 CR
            02 Oct 26
            FUEL SURCHARGE WAIVER 45.00 CR
            03 Oct 26
            CASHBACK CREDIT 120.00 CR
            """;
        String out = """
            {"transactions":[
              {"instrument_type":"UPI","transaction_type":"CREDIT","sub_type":"REFUND",
               "transaction_date":"2026-09-23","amount_inr":197.0,"merchant":"Google",
               "payment_method":"IDFC FIRST Wealth Credit Card XXXX 4502","status":"SUCCESS",
               "evidence":"23 Sep 26 UPICC/CR/000000002666/Google /utib/gpayref/UPI 197.00 CR"},
              {"instrument_type":"UPI","transaction_type":"CREDIT","sub_type":"REFUND",
               "transaction_date":"2026-09-30","amount_inr":149.0,"merchant":"Google",
               "payment_method":"IDFC FIRST Wealth Credit Card XXXX 4502","status":"SUCCESS",
               "evidence":"30 Sep 26 UPICC/CR/000000002736/Google /utib/gpayref/UPI 149.00 CR"},
              {"instrument_type":"BANK","transaction_type":"CREDIT","sub_type":"WAIVER",
               "transaction_date":"2026-10-02","amount_inr":45.0,"merchant":"FUEL SURCHARGE WAIVER",
               "payment_method":"IDFC FIRST Wealth Credit Card XXXX 4502","status":"SUCCESS",
               "evidence":"02 Oct 26 FUEL SURCHARGE WAIVER 45.00 CR"},
              {"instrument_type":"BANK","transaction_type":"CREDIT","sub_type":"CASHBACK",
               "transaction_date":"2026-10-03","amount_inr":120.0,"merchant":"CASHBACK CREDIT",
               "payment_method":"IDFC FIRST Wealth Credit Card XXXX 4502","status":"SUCCESS",
               "evidence":"03 Oct 26 CASHBACK CREDIT 120.00 CR"}
            ],"confidence":0.95}
            """;
        auditRepo.save(AiAuditTrail.builder().userId(user.getId()).task("EMAIL_LLM_EXTRACT").referenceId(msgId)
            .prompt("From: " + from + "\nSubject: " + subj + "\n\n" + body).rawOutput(out).status("REVIEW_REQUIRED").build());
        events.save(EmailFinancialEvent.builder().userId(user.getId()).gmailMessageId(msgId).eventKey("d1090000:e0")
            .itemIndex(1090000).attachmentId("att-idfc").attachmentName("idfc.pdf").documentHash("h-idfc")
            .extractionMethod(Provenance.PDF_LLM).eventType("UPI/CREDIT/REFUND").state(EventState.REQUIRES_REVIEW).build());
        events.save(EmailFinancialEvent.builder().userId(user.getId()).gmailMessageId(msgId).eventKey("d1090000:e1")
            .itemIndex(1090001).attachmentId("att-idfc").attachmentName("idfc.pdf").documentHash("h-idfc")
            .extractionMethod(Provenance.PDF_LLM).eventType("UPI/CREDIT/REFUND").state(EventState.REQUIRES_REVIEW).build());

        reviewItems.save(EmailReviewItem.builder().userId(user.getId()).gmailMessageId(msgId).itemIndex(1090000)
            .sender(from).subject(subj).proposedType("UNKNOWN")
            .reviewReason("The extractor called this ₹197.0 credit a refund, but the line it quoted does not say so — confirm what it is.")
            .evidence("23 Sep 26 UPICC/CR/••••2666/Google /utib/gpayref/UPI 197.00 CR").status(ReviewStatus.PENDING).build());
        reviewItems.save(EmailReviewItem.builder().userId(user.getId()).gmailMessageId(msgId).itemIndex(1090001)
            .sender(from).subject(subj).proposedType("UNKNOWN")
            .reviewReason("The extractor called this ₹149.0 credit a refund, but the line it quoted does not say so — confirm what it is.")
            .evidence("30 Sep 26 UPICC/CR/••••2736/Google /utib/gpayref/UPI 149.00 CR").status(ReviewStatus.PENDING).build());

        var report = reevaluation.reevaluate(user, true);

        assertThat(report.stillOpen()).isZero();
        List<Expense> credits = expenses.findByUserIdAndExpenseDateBetweenOrderByExpenseDateDesc(
            user.getId(), LocalDate.of(2026, 10, 1), LocalDate.of(2026, 10, 5));
        assertThat(credits).extracting(Expense::getAmount)
            .usingElementComparator(BigDecimal::compareTo)
            .containsExactlyInAnyOrder(new BigDecimal("-45.00"), new BigDecimal("-120.00"));
    }

    // ── Bucket 5: Regalia Gold IGST/SGST/CGST TAX - REVERSED ─────────────────

    @Test
    @DisplayName("Bucket 5: IGST/SGST/CGST TAX - REVERSED exempts from 120-day purchase check and auto-imports on re-evaluation")
    void gstTaxReversalAutoImportsWithoutPriorPurchase() {
        String payload = """
            {"type":"REFUND","merchant":"IGST/SGST/CGST TAX - REVERSED","paymentMethod":"HDFC Regalia Gold Credit Card 4932",
             "amount":450.0,"tradeDate":[2026,10,12],"sourceAttachmentId":"att-regalia-oct","extractionMethod":"PDF_LLM",
             "sourceDescription":"AI-extracted reversal: ₹450.0 from IGST/SGST/CGST TAX - REVERSED"}
            """;
        reviewItems.save(EmailReviewItem.builder()
            .userId(user.getId()).gmailMessageId("msg-regalia-oct").itemIndex(1143003)
            .sender("Emailstatements.cards@hdfcbank.net")
            .subject("Your HDFC Bank - Regalia Gold Credit Card Statement - October-2026")
            .proposedType("REFUND").amount(new BigDecimal("450.00")).transactionDate(LocalDate.of(2026, 10, 12))
            .counterparty("IGST/SGST/CGST TAX - REVERSED").parsedPayload(payload)
            .reviewReason("A refund of ₹450.0 from IGST/SGST/CGST TAX - REVERSED on 2026-10-12 matches no purchase from IGST/SGST/CGST TAX - REVERSED of at least that amount in the previous 120 days, so it was not booked.")
            .status(ReviewStatus.PENDING).build());

        var result = reevaluation.run(user);

        assertThat(result.booked()).isEqualTo(1);
        assertThat(reviewItems.findByUserIdAndStatusOrderByCreatedAtDesc(user.getId(), ReviewStatus.PENDING)).isEmpty();
        List<Expense> saved = expenses.findByUserIdAndExpenseDateBetweenOrderByExpenseDateDesc(
            user.getId(), LocalDate.of(2026, 10, 12), LocalDate.of(2026, 10, 12));
        assertThat(saved).hasSize(1);
        assertThat(saved.get(0).getAmount()).isEqualByComparingTo("-450.00");
        assertThat(saved.get(0).getCategory()).isEqualTo(ExpenseCategory.BANK_CHARGES);
    }

    // ── Bucket 6: m.Stock contract notes with small shortfall ────────────────

    @Test
    @DisplayName("Bucket 6: official m.Stock contract note with small shortfall books assumed opening immediately when no locked broker statement exists")
    void mstockContractNoteShortfallBooksAssumedOpeningImmediately() {
        Portfolio p = portfolios.save(Portfolio.builder().user(user).name("Mirae Asset").build());
        AddHoldingRequest req = new AddHoldingRequest();
        req.setSymbol("TITAN");
        req.setName("Titan Company");
        req.setQuantity(new BigDecimal("15"));
        req.setPrice(new BigDecimal("4700"));
        req.setTransactionDate(LocalDate.of(2026, 11, 18));
        req.setBroker("Mirae Asset");
        req.setIsin("INE280A01028");
        portfolioService.addHolding(p.getId(), user.getId(), req);

        String payload = """
            {"type":"TRADE_SELL","symbol":"TITAN","broker":"Mirae Asset","quantity":17,"price":4750.8,
             "tradeDate":[2026,12,8],"amount":80763.6,"isin":"INE280A01028","charges":9.39,"tradeReference":"602183255",
             "sourceAttachmentId":"att-cn-dec08","extractionMethod":"PDF_LLM","extractionConfidence":1.0,
             "extractionVersion":"rules:mstock-contract-note/v1","sourceDescription":"AI-extracted TRADE_SELL: TITAN ₹80763.6"}
            """;
        reviewItems.save(EmailReviewItem.builder()
            .userId(user.getId()).gmailMessageId("msg-cn-dec08").itemIndex(1833000)
            .sender("info@mstock.com").subject("Contract Note as on Dec 08 2026 Ref No.:(5023808) of MA0008533")
            .proposedType("STOCK_SELL").amount(new BigDecimal("80763.60")).transactionDate(LocalDate.of(2026, 12, 8))
            .parsedPayload(payload)
            .reviewReason("Cannot sell 17 units of TITAN: only 15 are held. A purchase is probably missing from the history.")
            .status(ReviewStatus.PENDING).build());

        var result = reevaluation.run(user);

        assertThat(result.booked()).isEqualTo(1);
        assertThat(reviewItems.findByUserIdAndStatusOrderByCreatedAtDesc(user.getId(), ReviewStatus.PENDING)).isEmpty();
        Holding titan = holdings.findByPortfolioIdAndSymbol(p.getId(), "TITAN").orElseThrow();
        assertThat(titan.getQuantity()).isEqualByComparingTo("0");
        List<Transaction> txns = transactions.findByHoldingIdOrderByTransactionDateAscIdAsc(titan.getId());
        assertThat(txns).anyMatch(t -> t.getType() == Transaction.TransactionType.BUY
            && t.isAcquisitionDateUnknown() && t.getQuantity().compareTo(new BigDecimal("2")) == 0);
        assertThat(txns).anyMatch(t -> t.getType() == Transaction.TransactionType.SELL
            && t.getQuantity().compareTo(new BigDecimal("17")) == 0);
    }

    @Test
    @DisplayName("Bucket 6b: when a LOCKED m.Stock broker statement is waiting to be unlocked, short sale waits instead of assuming")
    void mstockContractNoteWaitsWhenLockedBrokerStatementExists() {
        Portfolio p = portfolios.save(Portfolio.builder().user(user).name("Mirae Asset").build());
        AddHoldingRequest req = new AddHoldingRequest();
        req.setSymbol("HDFCAMC");
        req.setName("HDFCAMC");
        req.setQuantity(new BigDecimal("7"));
        req.setPrice(new BigDecimal("2600"));
        req.setTransactionDate(LocalDate.of(2026, 12, 2));
        req.setBroker("Mirae Asset");
        portfolioService.addHolding(p.getId(), user.getId(), req);

        statements.save(Statement.builder()
            .userId(user.getId()).fileId(9001L).statementType(StatementType.BROKER)
            .fileFormat(StatementFormat.PDF).institution("m.Stock").sourceKind(StatementSourceKind.GMAIL)
            .processingStatus(ProcessingStatus.LOCKED).passwordProtected(true).build());

        String payload = """
            {"type":"TRADE_SELL","symbol":"HDFCAMC","broker":"Mirae Asset","quantity":8,"price":2679.2,
             "tradeDate":[2026,12,9],"amount":21433.6,"tradeReference":"207305663",
             "sourceAttachmentId":"att-cn-dec09","extractionMethod":"PDF_RULES","extractionConfidence":1.0,
             "extractionVersion":"rules:mstock-contract-note/v1","sourceDescription":"AI-extracted TRADE_SELL: HDFCAMC ₹21433.6"}
            """;
        reviewItems.save(EmailReviewItem.builder()
            .userId(user.getId()).gmailMessageId("msg-cn-dec09").itemIndex(1192006)
            .sender("info@mstock.com").subject("Contract Note as on Dec 09 2026 Ref No.:(5050569) of MA0008533")
            .proposedType("STOCK_SELL").amount(new BigDecimal("21433.60")).transactionDate(LocalDate.of(2026, 12, 9))
            .parsedPayload(payload)
            .reviewReason("Cannot sell 8 units of HDFCAMC: only 7 are held. A purchase is probably missing from the history.")
            .status(ReviewStatus.PENDING).build());

        var result = reevaluation.run(user);

        assertThat(result.booked()).isZero();
        assertThat(reviewItems.findByUserIdAndStatusOrderByCreatedAtDesc(user.getId(), ReviewStatus.PENDING)).hasSize(1);
    }

    // ── Bucket 7: Unverified SIP mandate gap stays in Waiting / auto-retry ───

    @Test
    @DisplayName("Bucket 7: HDFC unverified SIP parser-gap item is grouped into RETRY_PENDING (Waiting), not To review, and never auto-closed prematurely")
    void unverifiedSipMandateGapLivesInWaitingTab() {
        String reason = "HDFC MF SIP — scheme unverified: 3 debits (₹25000 in all) from bank account ending 2548 "
            + "went to the fund house with no scheme named. They are counted as invested cash in transit and close "
            + "by themselves when a CAS or allotment names the scheme.";
        EmailReviewItem gap = reviewItems.save(EmailReviewItem.builder()
            .userId(user.getId()).gmailMessageId("mandate-gap:2c8de0b9").itemIndex(0)
            .sender("HDFC mandate").subject("SIP debits whose scheme is unverified")
            .proposedType("MF_SIP").amount(new BigDecimal("25000.00")).transactionDate(LocalDate.of(2026, 10, 1))
            .counterparty("HDFC Mutual Fund").reviewReason(reason).status(ReviewStatus.PENDING)
            .createdAt(LocalDateTime.now().minusDays(30)).build());

        assertThat(ReviewGroup.of(gap.getReviewReason())).isEqualTo(ReviewGroup.RETRY_PENDING);
        assertThat(gap.getReviewGroup()).isEqualTo("RETRY_PENDING");
        assertThat(ReviewReasonCode.of(gap.getReviewReason())).isEqualTo("SIP_SCHEME_UNVERIFIED");

        var result = reevaluation.run(user);

        assertThat(result.ignored()).isZero();
        assertThat(reevaluation.pendingRereadIds(user.getId())).isEmpty();
        List<EmailReviewItem> open = reviewItems.findByUserIdAndStatusOrderByCreatedAtDesc(user.getId(), ReviewStatus.PENDING);
        assertThat(open).hasSize(1);
        long toReviewCount = open.stream().filter(i -> !"RETRY_PENDING".equals(i.getReviewGroup())).count();
        long waitingCount = open.stream().filter(i -> "RETRY_PENDING".equals(i.getReviewGroup())).count();
        assertThat(toReviewCount).isZero();
        assertThat(waitingCount).isEqualTo(1);
    }

    @Test
    @DisplayName("Bucket 7b: null-scheme MF_SIP resolves scheme name from active SipMandateRule instead of printing 'null'")
    void mfSipNullSchemeFallsBackToActiveMandateRule() {
        mandateRules.save(SipMandateRule.builder()
            .userId(user.getId()).bankLast4("2548").mandateKey("0633|2408").payeeKey("hdfcmutualfund")
            .amount(new BigDecimal("5000.00")).folioTail("6883").schemeCode("118955").isin("INF179K01UT0")
            .schemeName("HDFC Flexi Cap Fund - Direct Plan - Growth Option")
            .status(LearningStatus.ACTIVE).createdAt(LocalDateTime.now()).updatedAt(LocalDateTime.now()).build());

        ParsedEmail sipWithoutScheme = ParsedEmail.builder()
            .type(ParsedEmail.Type.MF_SIP).merchant("HDFC Mutual Fund").fundName(null)
            .amount(new BigDecimal("25000.00")).tradeDate(LocalDate.of(2026, 10, 1))
            .sourceDescription("Human-reviewed: MF_SIP").userConfirmed(true).build();

        try {
            importer.importParsedEmail(user.getId(), user, sipWithoutScheme, "mandate-gap:2c8de0b9");
        } catch (ImportRejectedException e) {
            assertThat(e.getMessage()).doesNotContain("'null'")
                .contains("HDFC Flexi Cap Fund - Direct Plan - Growth Option");
        } catch (Exception e) {
            throw new AssertionError("Unexpected exception", e);
        }
    }

    // ── Bucket 8: SBI ₹56 different-model re-read (#975) ─────────────────────

    @Test
    @DisplayName("Bucket 8: different-model re-read matching existing amount/date returns DUPLICATE and existing review item closes")
    void differentModelRereadMatchingExistingRecordAutoCloses() throws Exception {
        String msgId = "msg-sbi-stmt";
        incomes.save(Income.builder()
            .userId(user.getId()).source(IncomeSource.OTHER).description("AI-extracted credit: ₹56.0 from MRS BECFIN DIV 25 26")
            .amount(new BigDecimal("56.00")).incomeDate(LocalDate.of(2026, 9, 29)).sourceEmailId(msgId).build());
        fingerprints.save(ImportedTransactionFingerprint.builder()
            .userId(user.getId()).fingerprint("fp-old-model-56").gmailMessageId(msgId)
            .type("INCOME").amount(new BigDecimal("56.00")).transactionDate(LocalDate.of(2026, 9, 29))
            .extractionVersion("gemini:old-model/v3").build());

        // Re-importing under a newer model version with slightly different merchant text returns DUPLICATE (not review).
        var outcome = importer.importParsedEmail(user.getId(), user, ParsedEmail.builder()
            .type(ParsedEmail.Type.INCOME).incomeSource("Other").merchant("MRS BECFIN")
            .amount(new BigDecimal("56.00")).tradeDate(LocalDate.of(2026, 9, 29))
            .sourceAttachmentId("att-sbi").extractionMethod(Provenance.PDF_LLM)
            .extractionVersion("gemini:new-model/v4").readStartedAt(LocalDateTime.now())
            .sourceDescription("AI-extracted credit: ₹56.0 from MRS BECFIN").build(), msgId);
        assertThat(outcome).isEqualTo(ParsedEmailImporter.ImportOutcome.DUPLICATE);

        // Existing open #975 review item auto-closes immediately on re-evaluation.
        reviewItems.save(EmailReviewItem.builder()
            .userId(user.getId()).gmailMessageId(msgId).itemIndex(1009000)
            .sender("sbi@sbi.co.in").subject("E-account statement for your SBI account(s).")
            .proposedType("OTHER_INCOME").amount(new BigDecimal("56.00")).transactionDate(LocalDate.of(2026, 9, 29))
            .counterparty("MRS BECFIN")
            .reviewReason("This email was read before by a different model or prompt, and this line differs from what that read recorded. Check it against the existing records before accepting.")
            .status(ReviewStatus.PENDING).build());

        var result = reevaluation.run(user);

        assertThat(result.ignored()).isEqualTo(1);
        assertThat(reviewItems.findByUserIdAndStatusOrderByCreatedAtDesc(user.getId(), ReviewStatus.PENDING)).isEmpty();
    }

    // ── Bucket 9: Oct HDFC ₹44,570 ITDTAX REFUND & generic purchase refunds (#976) ──

    @Test
    @DisplayName("Bucket 9: ITDTAX REFUND and matched purchase refunds auto-close; unmatched purchase refunds move to Waiting (RETRY_PENDING)")
    void taxRefundAndPurchaseRefundsAutoResolveOrWait() {
        // 1) Income tax refund (#976) auto-closes.
        reviewItems.save(EmailReviewItem.builder()
            .userId(user.getId()).gmailMessageId("msg-hdfc-oct").itemIndex(1789011)
            .sender("hdfcbanksmartstatement@hdfcbank.net")
            .subject("HDFC Bank Combined Email Statement for October-2026")
            .proposedType("UNKNOWN")
            .evidence("29/10/2026 NEFT Cr-SBIN0000TBU-ITDTAX REFUND 2026-27 ••••-TEST USER-SBIN••••7256 Value Dt 29/10/2026 Ref SBIN••••7256 0.00 44,570.00 59,743.61")
            .reviewReason("A refund of an earlier purchase — not income. (₹44570.0)")
            .status(ReviewStatus.PENDING).build());

        // 2) Generic purchase refund matching an existing purchase closes.
        expenses.save(Expense.builder()
            .userId(user.getId()).description("Order at ShopBeta").merchant("ShopBeta")
            .amount(new BigDecimal("1299.00")).category(ExpenseCategory.SHOPPING)
            .expenseDate(LocalDate.of(2026, 10, 10)).sourceEmailId("alert-shopbeta").build());
        reviewItems.save(EmailReviewItem.builder()
            .userId(user.getId()).gmailMessageId("msg-hdfc-oct").itemIndex(1789012)
            .sender("hdfcbanksmartstatement@hdfcbank.net")
            .subject("HDFC Bank Combined Email Statement for October-2026")
            .proposedType("UNKNOWN").amount(new BigDecimal("1299.00")).transactionDate(LocalDate.of(2026, 10, 15))
            .counterparty("ShopBeta")
            .evidence("15/10/2026 UPI-SHOPBETA REFUND 1,299.00 40,000.00")
            .reviewReason("A refund of an earlier purchase — not income. (₹1299.0)")
            .status(ReviewStatus.PENDING).build());

        // 3) Unmatched purchase refund stays open in RETRY_PENDING (Waiting), NOT in To review.
        EmailReviewItem unmatched = reviewItems.save(EmailReviewItem.builder()
            .userId(user.getId()).gmailMessageId("msg-hdfc-oct").itemIndex(1789013)
            .sender("hdfcbanksmartstatement@hdfcbank.net")
            .subject("HDFC Bank Combined Email Statement for October-2026")
            .proposedType("UNKNOWN").amount(new BigDecimal("2500.00")).transactionDate(LocalDate.of(2026, 10, 20))
            .counterparty("UnknownStore")
            .evidence("20/10/2026 UPI-UNKNOWNSTORE REFUND 2,500.00 42,500.00")
            .reviewReason("A refund of an earlier purchase — not income. (₹2500.0)")
            .status(ReviewStatus.PENDING).build());

        var result = reevaluation.run(user);

        assertThat(result.ignored()).isEqualTo(2);
        List<EmailReviewItem> open = reviewItems.findByUserIdAndStatusOrderByCreatedAtDesc(user.getId(), ReviewStatus.PENDING);
        assertThat(open).hasSize(1);
        assertThat(open.get(0).getId()).isEqualTo(unmatched.getId());
        assertThat(open.get(0).getReviewGroup()).isEqualTo("RETRY_PENDING");
    }

    // ── Bucket 10: SBI YONO inverted row (#981) + HDFC Nov 3× statement duplicates (#978–#980) ─

    @Test
    @DisplayName("Bucket 10a: SBI YONO 6-part statement with inverted date line repairs and resolves via stored re-read")
    void sbiYonoInvertedRowRepairsAndClearsViaStoredReread() {
        String msgId = "msg-sbi-yono-981";
        String from = "yonobysbi@alerts.sbi.bank.in";
        String subj = "Email Statement";
        String part6Body = """
            09/11/2026 09/11/2026
            WDL TFR
            UPI/DR/000000000145/SBI
            MUTU/ICIC/sbimf.sbic/Mand
            000000002095 AT 00001
            BRANCH A
            - 500.00 - 1,65,541.85
            21Page no.
            Balance
            09/11/2026 09/11/2026
            WDL TFR
            UPI/DR/000000000146/SBI
            MUTU/ICIC/sbimf.sbic/Mand
            000000002095 AT 00001
            BRANCH A
            - 500.00 - 1,65,041.85
            """;
        String part6Out = """
            {"transactions":[
              {"instrument_type":"UPI","transaction_type":"DEBIT","transaction_date":"2026-11-09",
               "amount_inr":500.0,"merchant":"SBI MUTUAL FUND","status":"SUCCESS",
               "evidence":"MUTU/ICIC/sbimf.sbic/Mand\\n000000002095 AT 00001\\nBRANCH A\\n- 500.00 - 1,65,041.85\\n09/11/2026 09/11/2026\\nWDL TFR"}
            ],"confidence":0.9}
            """;
        // Parts 1–5 have no stored output (as in production); part 6 has the stored output.
        for (int p = 1; p <= 5; p++) {
            auditRepo.save(AiAuditTrail.builder().userId(user.getId()).task("EMAIL_LLM_EXTRACT").referenceId(msgId)
                .prompt("From: " + from + "\nSubject: " + subj + " (part " + p + " of 6)\n\npart " + p)
                .rawOutput(null).status("FAILED").build());
        }
        auditRepo.save(AiAuditTrail.builder().userId(user.getId()).task("EMAIL_LLM_EXTRACT").referenceId(msgId)
            .prompt("From: " + from + "\nSubject: " + subj + " (part 6 of 6)\n\n" + part6Body)
            .rawOutput(part6Out).status("REVIEW_REQUIRED").build());
        events.save(EmailFinancialEvent.builder().userId(user.getId()).gmailMessageId(msgId).eventKey("d1258000:e0")
            .itemIndex(1258000).attachmentId("att-sbi-yono").attachmentName("sbi_yono.pdf").documentHash("h-sbi-yono")
            .extractionMethod(Provenance.PDF_LLM).eventType("UPI/DEBIT").state(EventState.REQUIRES_REVIEW).build());
        reviewItems.save(EmailReviewItem.builder().userId(user.getId()).gmailMessageId(msgId).itemIndex(1258000)
            .sender(from).subject(subj).proposedType("UNKNOWN")
            .reviewReason("The figures for [amount_inr, transaction_date] could not be found in the email text, so they were not trusted.")
            .evidence("MUTU/ICIC/sbimf.sbic/Mand\n••••2095 AT ••••\nBRANCH A\n- 500.00 - 1,65,041.85\n09/11/2026 09/11/2026\nWDL TFR")
            .status(ReviewStatus.PENDING).build());

        var report = reevaluation.reevaluate(user, true);

        assertThat(report.stillOpen()).isZero();
        assertThat(reviewItems.findByUserIdAndStatusOrderByCreatedAtDesc(user.getId(), ReviewStatus.PENDING)).isEmpty();
    }

    @Test
    @DisplayName("Bucket 10b: all three HDFC Nov statement-duplicate items (₹366.67 + two ₹33.00) close on re-evaluation while keeping both booked ₹33 expenses")
    void allThreeStatementDuplicatesAutoClose() {
        expenses.save(Expense.builder().userId(user.getId()).description("HDFC Bank").merchant("HDFC Bank")
            .amount(new BigDecimal("366.67")).category(ExpenseCategory.BANK_CHARGES)
            .expenseDate(LocalDate.of(2026, 11, 22)).sourceEmailId("alert-366").build());
        expenses.save(Expense.builder().userId(user.getId()).description("HDFC Bank").merchant("HDFC Bank")
            .amount(new BigDecimal("33.00")).category(ExpenseCategory.BANK_CHARGES)
            .expenseDate(LocalDate.of(2026, 11, 22)).sourceEmailId("alert-33").build());
        expenses.save(Expense.builder().userId(user.getId()).description("HDFC Bank").merchant("HDFC Bank")
            .amount(new BigDecimal("33.00")).category(ExpenseCategory.BANK_CHARGES)
            .expenseDate(LocalDate.of(2026, 11, 22)).sourceEmailId("alert-33").build());

        for (int i = 0; i < 3; i++) {
            BigDecimal amt = i == 0 ? new BigDecimal("366.67") : new BigDecimal("33.00");
            reviewItems.save(EmailReviewItem.builder()
                .userId(user.getId()).gmailMessageId("msg-hdfc-nov-dup").itemIndex(1390012 + i)
                .sender("hdfcbanksmartstatement@hdfcbank.net")
                .subject("HDFC Bank Combined Email Statement for November-2026")
                .proposedType("OTHER_EXPENSE").amount(amt).transactionDate(LocalDate.of(2026, 11, 22))
                .reviewReason("An identical transaction (AI-extracted bank/card charge: ₹" + amt.stripTrailingZeros().toPlainString()
                    + ", 2026-11-22) was already recorded from another email — accept only if this is a separate one.")
                .status(ReviewStatus.PENDING).build());
        }

        var result = reevaluation.run(user);

        assertThat(result.ignored()).isEqualTo(3);
        assertThat(reviewItems.findByUserIdAndStatusOrderByCreatedAtDesc(user.getId(), ReviewStatus.PENDING)).isEmpty();
        assertThat(expenses.findByUserIdAndExpenseDateBetweenOrderByExpenseDateDesc(
            user.getId(), LocalDate.of(2026, 11, 22), LocalDate.of(2026, 11, 22))).hasSize(3);
    }
}
