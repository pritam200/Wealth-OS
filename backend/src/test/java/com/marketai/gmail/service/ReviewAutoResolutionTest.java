package com.marketai.gmail.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.marketai.ai.audit.service.AiAuditService;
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

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The cases the review queue used to hold for a person, from the real wording of the emails (identifiers cut
 * to their last four digits): each is now booked, or closed as informational, by a stated policy.
 */
class ReviewAutoResolutionTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private LlmService llm;
    private ParsedEmailImporter importer;
    private EmailLLMParserService service;

    @BeforeEach
    void setUp() {
        llm = mock(LlmService.class);
        importer = mock(ParsedEmailImporter.class);
        MarketDataService market = mock(MarketDataService.class);
        when(market.searchStocks(anyString())).thenReturn(List.of());
        service = new EmailLLMParserService(llm, new LlmJsonParser(MAPPER), mock(AiAuditService.class), market,
            mock(MfSchemeLinkService.class), new SenderTrustEvaluator(), mock(EmailReviewService.class), importer,
            mock(CasBalanceSnapshotRepository.class), mock(com.marketai.gmail.ledger.FinancialEventLedger.class));
        ReflectionTestUtils.setField(service, "minConfidence", 0.85);
    }

    private static JsonNode node(String json) throws Exception {
        return MAPPER.readTree(json);
    }

    private static final String SBI_DEBIT = "Dear Customer, Your A/C XXXXXXX3054 has a debit by transfer of Rs 4,000.00 on 18/11/2026. "
        + "If this transaction was not done by you, please report immediately.";

    @Test
    @DisplayName("a debit with no payee is booked as an uncategorised outflow tagged needs_category, not asked about")
    void noPayeeDebitIsBookedAndTagged() throws Exception {
        var out = service.toParsedEmail(node("{\"instrument_type\":\"BANK\",\"transaction_type\":\"DEBIT\",\"amount_inr\":4000,"
            + "\"transaction_date\":\"2026-11-18\",\"merchant\":null,\"status\":\"SUCCESS\",\"currency\":\"INR\","
            + "\"evidence\":\"has a debit by transfer of Rs 4,000.00 on 18/11/2026\"}"), SBI_DEBIT);

        assertThat(out.reason()).isNull();
        ParsedEmail pe = out.parsed();
        assertThat(pe.getType()).isEqualTo(ParsedEmail.Type.EXPENSE);
        assertThat(pe.isNeedsCategory()).isTrue();
        assertThat(pe.getAmount()).isEqualByComparingTo("4000");
        assertThat(pe.getMerchant()).isEqualTo("Payee not stated");
    }

    @Test
    @DisplayName("a payment still pending is informational: nothing booked, and the debit alert books it later")
    void pendingPaymentIsInformational() throws Exception {
        String text = "Your payment of Rs 294.00 towards BESCOM bill on 26/10/2026 is pending. We will update you once it is processed.";
        var out = service.toParsedEmail(node("{\"instrument_type\":\"UPI\",\"transaction_type\":\"DEBIT\",\"amount_inr\":294,"
            + "\"transaction_date\":\"2026-10-26\",\"merchant\":\"BESCOM\",\"status\":\"PENDING\",\"currency\":\"INR\","
            + "\"evidence\":\"payment of Rs 294.00 towards BESCOM bill on 26/10/2026 is pending\"}"), text);

        assertThat(out.parsed()).isNull();
        assertThat(out.resolved()).isTrue();
        assertThat(out.reason()).contains("still pending").contains("nothing was booked");
    }

    @Test
    @DisplayName("a deposit listed without its rate is informational; the deposit advice that states the rate creates it")
    void ratelessDepositIsInformational() throws Exception {
        String row = "10/11/2026 FD Booked - XXXXXXXX7376 : NAME Value Dt 10/11/2026 1,00,000.00 0.00 8,63,008.11";
        var out = service.toParsedEmail(node("{\"instrument_type\":\"FD\",\"transaction_type\":\"OPEN\",\"bank\":\"HDFC Bank\","
            + "\"amount_inr\":100000,\"transaction_date\":\"2026-11-10\",\"status\":\"SUCCESS\",\"currency\":\"INR\","
            + "\"evidence\":\"" + row + "\"}"), "HDFC Bank Combined Email Statement\n" + row);

        assertThat(out.parsed()).isNull();
        assertThat(out.resolved()).isTrue();
        assertThat(out.reason()).contains("without its interest rate");
    }

    @Test
    @DisplayName("an earlier reading is replayed from the audit trail: no model call, same checks, and it books")
    void storedReplayBooksWithoutAModel() throws Exception {
        String from = "HDFC Bank InstaAlerts <alerts@hdfcbank.bank.in>";
        String subject = "UPI txn alert";
        String body = "Dear Customer, Rs.250.00 has been debited from account XX3054 to VPA cafe@ybl CAFE POINT on 18-11-2026.";
        String prompt = "From: " + from + "\nSubject: " + subject + "\n\n" + body;
        String answer = "{\"transactions\":[{\"instrument_type\":\"UPI\",\"transaction_type\":\"DEBIT\",\"amount_inr\":250,"
            + "\"transaction_date\":\"2026-11-18\",\"merchant\":\"CAFE POINT\",\"payment_method\":\"UPI\",\"status\":\"SUCCESS\","
            + "\"currency\":\"INR\",\"evidence\":\"Rs.250.00 has been debited from account XX3054 to VPA cafe@ybl CAFE POINT on 18-11-2026\"}],"
            + "\"closing_balances\":[],\"confidence\":0.95}";
        when(importer.importParsedEmail(anyLong(), any(), any(), any(), any())).thenReturn(ParsedEmailImporter.ImportOutcome.IMPORTED);
        User user = new User();
        user.setId(5L);

        var result = service.reprocessStored(5L, user, from, subject, "m-1", 0, null,
            new EmailLLMParserService.StoredRead(List.of(body), Map.of(prompt, answer)));

        verify(llm, never()).complete(any(), any(), anyString());
        assertThat(result.isIncomplete()).isFalse();
        ArgumentCaptor<ParsedEmail> booked = ArgumentCaptor.forClass(ParsedEmail.class);
        verify(importer).importParsedEmail(eq(5L), eq(user), booked.capture(), eq("m-1"), any());
        assertThat(booked.getValue().getType()).isEqualTo(ParsedEmail.Type.EXPENSE);
        assertThat(booked.getValue().getAmount()).isEqualByComparingTo("250");
    }

    @Test
    @DisplayName("a chunk with no stored answer is left unread and the result is incomplete, so nothing is cleared on its account")
    void missingStoredAnswerIsIncomplete() throws Exception {
        User user = new User();
        user.setId(5L);
        var result = service.reprocessStored(5L, user, "HDFC Bank InstaAlerts <alerts@hdfcbank.bank.in>", "UPI txn alert", "m-2", 0,
            null, new EmailLLMParserService.StoredRead(List.of("Dear Customer, Rs.250.00 has been debited on 18-11-2026."), Map.of()));

        verify(llm, never()).complete(any(), any(), anyString());
        assertThat(result.isIncomplete()).isTrue();
    }
}
