package com.marketai.gmail.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.marketai.ai.audit.service.AiAuditService;
import com.marketai.ai.llm.LlmCompletion;
import com.marketai.ai.llm.LlmJsonParser;
import com.marketai.ai.llm.LlmService;
import com.marketai.ai.review.service.EmailReviewService;
import com.marketai.auth.entity.User;
import com.marketai.document.classify.SenderTrustEvaluator;
import com.marketai.market.service.MarketDataService;
import com.marketai.mf.entity.CasBalanceSnapshot;
import com.marketai.mf.repository.CasBalanceSnapshotRepository;
import com.marketai.mf.service.MfSchemeLinkService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * Statements are records of what other emails already booked: SBI's Statement of Account for folio …953 (a SIP row that
 * the debit alert booked, and the closing units the unit check compares against) and the HDFC Bank Combined Email
 * Statement (a standing instruction to the fund house, a deposit listed without its rate). Neither asks for a person.
 */
class StatementDocumentsClosureTest {

    static final Long USER = 11L;
    static final String SOA_FROM = "SBI Funds Management <donotreply@camsonline.com>";
    static final String SOA = "SBI Mutual Fund - Statement of Account for the period 01-Oct-2026 to 31-Oct-2026. Folio No: XXXX5953. "
        + "SBI Equity Hybrid Fund - Direct Plan - Growth. "
        + "07-Oct-2026 Systematic Investment Plan - Purchase 5,000.00 12.345 405.0200 "
        + "Closing Unit Balance: 120.4560 as of 31-Oct-2026 NAV on 31-Oct-2026: Rs. 410.5000";

    private LlmService llm;
    private ParsedEmailImporter importer;
    private EmailReviewService review;
    private CasBalanceSnapshotRepository snapshots;
    private MfSchemeLinkService schemeLinks;
    private EmailLLMParserService service;
    private User user;

    @BeforeEach
    void setUp() {
        llm = mock(LlmService.class);
        importer = mock(ParsedEmailImporter.class);
        review = mock(EmailReviewService.class);
        snapshots = mock(CasBalanceSnapshotRepository.class);
        schemeLinks = mock(MfSchemeLinkService.class);
        MarketDataService market = mock(MarketDataService.class);
        when(market.searchStocks(anyString())).thenReturn(List.of());
        service = new EmailLLMParserService(llm, new LlmJsonParser(new ObjectMapper()), mock(AiAuditService.class), market, schemeLinks,
            new SenderTrustEvaluator(), review, importer, snapshots, mock(com.marketai.gmail.ledger.FinancialEventLedger.class));
        ReflectionTestUtils.setField(service, "minConfidence", 0.85);
        user = new User();
        user.setId(USER);
    }

    private static JsonNode node(String json) throws Exception {
        return new ObjectMapper().readTree(json);
    }

    @Test
    @DisplayName("the SBI Statement of Account: its SIP row, already booked from the debit alert, is a duplicate, not a question; its closing units are kept for the unit check")
    void statementOfAccountClosesAndFeedsTheUnitCheck() throws Exception {
        String answer = "{\"transactions\":[{\"instrument_type\":\"MF\",\"transaction_type\":\"SIP\",\"scheme_name\":\"SBI Equity Hybrid Fund - Direct Plan - Growth\","
            + "\"plan_type\":\"Direct\",\"option_type\":\"Growth\",\"folio_number\":\"XXXX5953\",\"transaction_date\":\"2026-10-07\",\"amount_inr\":5000,"
            + "\"units\":12.345,\"nav\":405.02,\"evidence\":\"07-Oct-2026 Systematic Investment Plan - Purchase 5,000.00 12.345 405.0200\"}],"
            + "\"closing_balances\":[{\"folio\":\"XXXX5953\",\"scheme_name\":\"SBI Equity Hybrid Fund - Direct Plan - Growth\",\"as_of_date\":\"2026-10-31\","
            + "\"units\":120.4560,\"evidence\":\"Closing Unit Balance: 120.4560 as of 31-Oct-2026\"}],\"confidence\":0.95}";
        when(llm.complete(any(), any(), anyString())).thenReturn(LlmCompletion.builder().text(answer).provider("test").model("m").build());
        when(schemeLinks.resolveSchemeCodeByFundName(contains("SBI Equity Hybrid"))).thenReturn(Optional.of("119609"));
        when(importer.importParsedEmail(any(), any(), any(), any(), any())).thenReturn(ParsedEmailImporter.ImportOutcome.DUPLICATE);

        var result = service.process(USER, user, SOA_FROM, "SBI Mutual Fund - Statement of Account", SOA, "soa-1", null);

        assertThat(result.getQueuedForReview()).isZero();
        assertThat(result.isIncomplete()).isFalse();
        verify(review, never()).enqueue(any(), any(), anyInt(), any(), any(), any());
        verify(snapshots).save(argThat((CasBalanceSnapshot s) -> s.getFolio().equals("XXXX5953") && s.getSchemeCode().equals("119609")
            && s.getStatedUnits().compareTo(new BigDecimal("120.4560")) == 0 && s.getAsOfDate().equals(LocalDate.of(2026, 10, 31))
            && "soa-1".equals(s.getSourceEmailId())));
    }

    @Test
    @DisplayName("the HDFC Combined Email Statement: a standing-instruction debit to the fund house books no expense and asks nothing")
    void standingInstructionDebitIsInformational() throws Exception {
        String row = "12/11/2026 ACH D- BD_HDFCMF-TJOK13124526 Value Dt 12/11/2026 Ref ••••9180 5,000.00 0.00 4,86,805.57";
        var out = service.toParsedEmail(node("{\"instrument_type\":\"BANK\",\"transaction_type\":\"DEBIT\",\"bank\":\"HDFC Bank\",\"amount_inr\":5000,"
            + "\"transaction_date\":\"2026-11-12\",\"merchant\":\"HDFC Mutual Fund\",\"status\":\"SUCCESS\",\"currency\":\"INR\","
            + "\"evidence\":\"" + row + "\"}"), "HDFC Bank Combined Email Statement for November-2026\n" + row);

        assertThat(out.parsed()).isNull();
        assertThat(out.resolved()).isTrue();
        assertThat(out.reason()).isEqualTo(EmailLLMParserService.INVESTMENT_MONEY_REASON);
    }
}
