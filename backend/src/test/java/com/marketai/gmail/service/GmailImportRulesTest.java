package com.marketai.gmail.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.marketai.ai.audit.service.AiAuditService;
import com.marketai.ai.llm.LlmCompletion;
import com.marketai.ai.llm.LlmJsonParser;
import com.marketai.ai.llm.LlmService;
import com.marketai.ai.review.service.EmailReviewService;
import com.marketai.auth.entity.User;
import com.marketai.document.classify.SenderTrustEvaluator;
import com.marketai.gmail.parser.ParsedEmail;
import com.marketai.market.service.MarketDataService;
import com.marketai.mf.repository.CasBalanceSnapshotRepository;
import com.marketai.mf.service.MfSchemeLinkService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.TransactionSystemException;

import java.time.LocalDate;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

/**
 * The rules that keep mail out of the review queue: mail that is plainly not a transaction, a
 * domain deciding who the sender is, a date the email itself supplies, invented figures, card bill
 * payments and a storage error that is not the line's fault.
 */
class GmailImportRulesTest {

    private static final Long USER_ID = 7L;
    private static final String MSG_ID = "m-1";

    private LlmService llm;
    private MfSchemeLinkService mfSchemeLinkService;
    private EmailReviewService emailReviewService;
    private ParsedEmailImporter importer;
    private EmailLLMParserService service;
    private User user;

    @BeforeEach
    void setUp() {
        llm = mock(LlmService.class);
        mfSchemeLinkService = mock(MfSchemeLinkService.class);
        emailReviewService = mock(EmailReviewService.class);
        importer = mock(ParsedEmailImporter.class);
        service = new EmailLLMParserService(llm, new LlmJsonParser(new ObjectMapper()), mock(AiAuditService.class),
            mock(MarketDataService.class), mfSchemeLinkService, new SenderTrustEvaluator(), emailReviewService, importer,
            mock(CasBalanceSnapshotRepository.class), mock(com.marketai.gmail.ledger.FinancialEventLedger.class));
        ReflectionTestUtils.setField(service, "minConfidence", 0.85);
        user = new User();
        user.setId(USER_ID);
    }

    private LlmCompletion completion(String text) {
        return LlmCompletion.builder().text(text).provider("test").model("m").build();
    }

    private String txn(String type, String instrument, String date, String amount, String evidence, String extra) {
        return "{\"transactions\":[{\"instrument_type\":\"" + instrument + "\",\"transaction_type\":\"" + type + "\","
            + (date == null ? "" : "\"transaction_date\":\"" + date + "\",") + "\"amount_inr\":" + amount
            + ",\"evidence\":\"" + evidence + "\"" + extra + "}],\"confidence\":0.95}";
    }

    @Test
    @DisplayName("a promotion is skipped as not a transaction — no model call, nothing queued")
    void promotionIsSkippedWithoutAModelCall() throws Exception {
        EmailLLMParserService.Result r = service.process(USER_ID, user, "noreply@swiggy.in", "Only ₹49 for sweets!",
            "Treat yourself — sweets at just ₹49.", MSG_ID, null);

        assertThat(r.getOutcome()).isEqualTo(EmailLLMParserService.Outcome.NOT_FINANCIAL);
        assertThat(r.getDetail()).contains("marketing or promotional");
        verifyNoInteractions(llm);
        verify(emailReviewService, never()).enqueue(any(), any(), anyInt(), any(), any(), any());
        assertThat(service.readsWithoutModel(USER_ID, user, "noreply@swiggy.in", "Only ₹49 for sweets!", "sweets at ₹49")).isTrue();
    }

    @Test
    void securityJobAndDisputeMailIsSkipped() throws Exception {
        for (String subject : new String[] {"New sign-in to your OpenAI account", "New SAP Jobs Posted",
            "RE: Formal Escalation", "Dispute Regarding Membership Fee", "Sharing of Financial Results for Q2 FY27"}) {
            EmailLLMParserService.Result r = service.process(USER_ID, user, "someone@example.com", subject,
                "Reference Rs 100 payment account", MSG_ID, null);
            assertThat(r.getOutcome()).as(subject).isEqualTo(EmailLLMParserService.Outcome.NOT_FINANCIAL);
        }
        verifyNoInteractions(llm);
        verify(emailReviewService, never()).enqueue(any(), any(), anyInt(), any(), any(), any());
    }

    @Test
    @DisplayName("the sending domain decides the issuer: an LLM guess of another AMC is re-attributed, not held for review")
    void modelClaimConflictingWithTheDomainIsReattributed() throws Exception {
        String body = "Dear investor, Rs 5000 invested in ICICI Prudential Bluechip Fund on 15-Jan-2026.";
        when(llm.complete(any(), any(), anyString())).thenReturn(completion(txn("PURCHASE", "MF", "2026-01-15", "5000",
            "Rs 5000 invested in ICICI Prudential Bluechip Fund",
            ",\"scheme_name\":\"ICICI Prudential Bluechip Fund - Direct Plan - Growth\",\"nav\":100,\"units\":50")));
        when(mfSchemeLinkService.resolveSchemeCodeByFundName(anyString())).thenReturn(Optional.of("IC1"));

        EmailLLMParserService.Result r = service.process(USER_ID, user, "noreply@icicipruamc.com", "Purchase confirmation",
            body, MSG_ID, new EmailLLMParserService.Classification(true, "HDFC_AMC", null));

        assertThat(r.getOutcome()).isEqualTo(EmailLLMParserService.Outcome.IMPORTED);
        verify(importer).importParsedEmail(eq(USER_ID), eq(user), any(), eq(MSG_ID), any());
        verify(emailReviewService, never()).enqueue(any(), any(), anyInt(), any(), any(), any());
    }

    @Test
    @DisplayName("an alert that states no date is dated by the day the email arrived, and marked so")
    void alertWithoutADateTakesTheReceivedDate() throws Exception {
        String body = "Dear Customer, Rs 250.00 was spent on your HDFC Bank Credit Card at ZOMATO.";
        when(llm.complete(any(), any(), anyString())).thenReturn(completion(txn("DEBIT", "BANK", null, "250.00",
            "Rs 250.00 was spent on your HDFC Bank Credit Card at ZOMATO", ",\"merchant\":\"ZOMATO\"")));

        service.processBody(USER_ID, user, "alerts@hdfcbank.net", "Transaction alert", body, MSG_ID, null,
            LocalDate.of(2026, 11, 19));

        ArgumentCaptor<ParsedEmail> booked = ArgumentCaptor.forClass(ParsedEmail.class);
        verify(importer).importParsedEmail(eq(USER_ID), eq(user), booked.capture(), eq(MSG_ID), any());
        assertThat(booked.getValue().getTradeDate()).isEqualTo(LocalDate.of(2026, 11, 19));
        assertThat(booked.getValue().getSourceDescription()).contains("received date");
        verify(emailReviewService, never()).enqueue(any(), any(), anyInt(), any(), any(), any());
    }

    @Test
    void withoutAReceivedDateAMissingDateStillGoesToReview() throws Exception {
        String body = "Dear Customer, Rs 250.00 was spent on your HDFC Bank Credit Card at ZOMATO.";
        when(llm.complete(any(), any(), anyString())).thenReturn(completion(txn("DEBIT", "BANK", null, "250.00",
            "Rs 250.00 was spent on your HDFC Bank Credit Card at ZOMATO", ",\"merchant\":\"ZOMATO\"")));

        service.process(USER_ID, user, "alerts@hdfcbank.net", "Transaction alert", body, MSG_ID, null);

        verify(importer, never()).importParsedEmail(any(), any(), any(), any(), any());
        verify(emailReviewService).enqueue(eq(USER_ID), eq(MSG_ID), eq(0), anyString(), anyString(), any());
    }

    @Test
    @DisplayName("a dividend intimation is dated by its stated payment date when the model's date is not in the text")
    void dividendUsesTheDateTheNoticeStates() throws Exception {
        String body = "Intimation of dividend: Rs 1,200.00 dividend on INFY shares. Date of payment: 19-Nov-2026.";
        when(llm.complete(any(), any(), anyString())).thenReturn(completion(txn("DIVIDEND", "EQUITY", "2026-11-20", "1200.00",
            "Rs 1,200.00 dividend on INFY shares", ",\"symbol\":\"INFY\"")));

        service.processBody(USER_ID, user, "noreply@kfintech.com", "Dividend intimation", body, MSG_ID, null,
            LocalDate.of(2026, 11, 25));

        ArgumentCaptor<ParsedEmail> booked = ArgumentCaptor.forClass(ParsedEmail.class);
        verify(importer).importParsedEmail(eq(USER_ID), eq(user), booked.capture(), eq(MSG_ID), any());
        assertThat(booked.getValue().getTradeDate()).isEqualTo(LocalDate.of(2026, 11, 19));
        assertThat(booked.getValue().getSourceDescription()).doesNotContain("received date");
    }

    @Test
    void dividendWithNoStatedDateFallsBackToTheReceivedDateWhenPaymentIsClear() throws Exception {
        String body = "The dividend of Rs 1,200.00 on INFY shares has been credited to your bank account.";
        when(llm.complete(any(), any(), anyString())).thenReturn(completion(txn("DIVIDEND", "EQUITY", "2026-11-20", "1200.00",
            "dividend of Rs 1,200.00 on INFY shares has been credited", ",\"symbol\":\"INFY\"")));

        service.processBody(USER_ID, user, "noreply@kfintech.com", "Dividend credit", body, MSG_ID, null,
            LocalDate.of(2026, 11, 25));

        ArgumentCaptor<ParsedEmail> booked = ArgumentCaptor.forClass(ParsedEmail.class);
        verify(importer).importParsedEmail(eq(USER_ID), eq(user), booked.capture(), eq(MSG_ID), any());
        assertThat(booked.getValue().getTradeDate()).isEqualTo(LocalDate.of(2026, 11, 25));
    }

    @Test
    @DisplayName("a figure no line of the email states, in an email with no amounts, is dropped rather than queued")
    void inventedAmountWithNoOtherFiguresIsDismissed() throws Exception {
        String body = "Your statement is ready. Please log in to view your transactions.";
        when(llm.complete(any(), any(), anyString())).thenReturn(completion(txn("DEBIT", "BANK", "2026-11-19", "123456.78",
            "Your statement is ready", "")));

        EmailLLMParserService.Result r = service.process(USER_ID, user, "alerts@hdfcbank.net", "Statement ready", body, MSG_ID, null);

        verify(emailReviewService, never()).enqueue(any(), any(), anyInt(), any(), any(), any());
        verify(importer, never()).importParsedEmail(any(), any(), any(), any(), any());
        assertThat(r.getQueuedForReview()).isZero();
    }

    @Test
    @DisplayName("a card bill payment shown as a credit on the card is a transfer, handled without review")
    void cardBillPaymentCreditIsATransfer() throws Exception {
        String body = "Statement: 12-11-2026 PAYMENT RECEIVED - THANK YOU Rs 100.00 CR";
        when(llm.complete(any(), any(), anyString())).thenReturn(completion(txn("CREDIT", "BANK", "2026-11-12", "100.00",
            "12-11-2026 PAYMENT RECEIVED - THANK YOU Rs 100.00 CR", "")));

        EmailLLMParserService.Result r = service.process(USER_ID, user, "alerts@hdfcbank.net", "Credit card statement", body, MSG_ID, null);

        verify(emailReviewService, never()).enqueue(any(), any(), anyInt(), any(), any(), any());
        verify(importer, never()).importParsedEmail(any(), any(), any(), any(), any());
        assertThat(r.getSummaries()).anyMatch(s -> s.contains("credit card bill payment"));
    }

    @Test
    void aPaymentReceivedFromAClientOnABankStatementStillGoesToReview() throws Exception {
        String body = "Statement: 12-11-2026 payment received from ACME CLIENT Rs 50000.00 CR";
        when(llm.complete(any(), any(), anyString())).thenReturn(completion(txn("CREDIT", "BANK", "2026-11-12", "50000.00",
            "12-11-2026 payment received from ACME CLIENT Rs 50000.00 CR", "")));

        service.process(USER_ID, user, "alerts@hdfcbank.net", "Account statement", body, MSG_ID, null);

        verify(emailReviewService).enqueue(eq(USER_ID), eq(MSG_ID), eq(0), anyString(), anyString(), any());
    }

    @Test
    @DisplayName("a dropped connection while saving is retried inline instead of failing the line")
    void transientStorageErrorIsRetried() throws Exception {
        String body = "Rs 5000 invested in HDFC Small Cap Fund on 15-Jan-2026.";
        when(llm.complete(any(), any(), anyString())).thenReturn(completion(txn("PURCHASE", "MF", "2026-01-15", "5000",
            "Rs 5000 invested in HDFC Small Cap Fund on 15-Jan-2026",
            ",\"scheme_name\":\"HDFC Small Cap Fund - Direct Plan - Growth\",\"nav\":100,\"units\":50")));
        when(mfSchemeLinkService.resolveSchemeCodeByFundName(anyString())).thenReturn(Optional.of("H1"));
        when(importer.importParsedEmail(any(), any(), any(), any(), any()))
            .thenThrow(new TransactionSystemException("Unable to rollback against JDBC Connection"))
            .thenReturn(ParsedEmailImporter.ImportOutcome.IMPORTED);

        EmailLLMParserService.Result r = service.process(USER_ID, user, "noreply@hdfcfund.com", "Purchase", body, MSG_ID, null);

        assertThat(r.getOutcome()).isEqualTo(EmailLLMParserService.Outcome.IMPORTED);
        verify(importer, times(2)).importParsedEmail(any(), any(), any(), any(), any());
        verify(emailReviewService, never()).enqueue(any(), any(), anyInt(), any(), any(), any());
    }

    @Test
    void aStorageErrorThatKeepsHappeningIsQueuedAsRetriedAutomatically() throws Exception {
        String body = "Rs 5000 invested in HDFC Small Cap Fund on 15-Jan-2026.";
        when(llm.complete(any(), any(), anyString())).thenReturn(completion(txn("PURCHASE", "MF", "2026-01-15", "5000",
            "Rs 5000 invested in HDFC Small Cap Fund on 15-Jan-2026",
            ",\"scheme_name\":\"HDFC Small Cap Fund - Direct Plan - Growth\",\"nav\":100,\"units\":50")));
        when(mfSchemeLinkService.resolveSchemeCodeByFundName(anyString())).thenReturn(Optional.of("H1"));
        when(importer.importParsedEmail(any(), any(), any(), any(), any()))
            .thenThrow(new TransactionSystemException("Unable to rollback against JDBC Connection"));

        service.process(USER_ID, user, "noreply@hdfcfund.com", "Purchase", body, MSG_ID, null);

        verify(importer, times(3)).importParsedEmail(any(), any(), any(), any(), any());
        ArgumentCaptor<com.marketai.ai.intel.EmailIntelResult> queued = ArgumentCaptor.forClass(com.marketai.ai.intel.EmailIntelResult.class);
        verify(emailReviewService).enqueue(eq(USER_ID), eq(MSG_ID), eq(0), anyString(), anyString(), queued.capture());
        assertThat(queued.getValue().getReviewReason()).contains("retried automatically").doesNotContain("accept to retry");
        assertThat(com.marketai.ai.review.entity.ReviewGroup.of(queued.getValue().getReviewReason()))
            .isEqualTo(com.marketai.ai.review.entity.ReviewGroup.RETRY_PENDING);
    }

    @Test
    void aLineThatIsRejectedIsNeverRetried() throws Exception {
        String body = "Rs 5000 invested in HDFC Small Cap Fund on 15-Jan-2026.";
        when(llm.complete(any(), any(), anyString())).thenReturn(completion(txn("PURCHASE", "MF", "2026-01-15", "5000",
            "Rs 5000 invested in HDFC Small Cap Fund on 15-Jan-2026",
            ",\"scheme_name\":\"HDFC Small Cap Fund - Direct Plan - Growth\",\"nav\":100,\"units\":50")));
        when(mfSchemeLinkService.resolveSchemeCodeByFundName(anyString())).thenReturn(Optional.of("H1"));
        when(importer.importParsedEmail(any(), any(), any(), any(), any())).thenThrow(new ImportRejectedException("looks like a duplicate"));

        service.process(USER_ID, user, "noreply@hdfcfund.com", "Purchase", body, MSG_ID, null);

        verify(importer, times(1)).importParsedEmail(any(), any(), any(), any(), any());
    }

    @Test
    void storageFailureClassification() {
        assertThat(EmailLLMParserService.isTransientStorageFailure(new RuntimeException("x",
            new TransactionSystemException("Unable to rollback against JDBC Connection")))).isTrue();
        assertThat(EmailLLMParserService.isTransientStorageFailure(new java.sql.SQLTransientConnectionException("closed"))).isTrue();
        assertThat(EmailLLMParserService.isTransientStorageFailure(new IllegalStateException("HikariPool: Connection is not available"))).isTrue();
        assertThat(EmailLLMParserService.isTransientStorageFailure(new NullPointerException("price"))).isFalse();
    }

    @Test
    void sharesTradeNamedByAnAbbreviationIsRecognisedAsTheListedCompany() {
        assertThat(EmailLLMParserService.printedAs(
            "NSE - EQ - POWER FIN CORP LTD. BUY 100 @ 450.00", "PFC.NS", "Power Finance Corporation Limited")).isTrue();
        assertThat(EmailLLMParserService.printedAs(
            "NSE - EQ - HERO MOTORS LIMITED BUY 10 @ 5000.00", "HEROMOTOCO.NS", "Hero MotoCorp Limited")).isFalse();
    }
}
