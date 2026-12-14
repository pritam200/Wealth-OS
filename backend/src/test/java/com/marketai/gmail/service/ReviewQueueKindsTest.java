package com.marketai.gmail.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.marketai.ai.audit.service.AiAuditService;
import com.marketai.ai.llm.LlmJsonParser;
import com.marketai.ai.llm.LlmService;
import com.marketai.ai.review.service.EmailReviewService;
import com.marketai.document.classify.SenderTrustEvaluator;
import com.marketai.gmail.parser.ParsedEmail;
import com.marketai.market.entity.Stock;
import com.marketai.market.service.MarketDataService;
import com.marketai.mf.repository.CasBalanceSnapshotRepository;
import com.marketai.mf.service.MfSchemeLinkService;
import com.marketai.portfolio.repository.HoldingRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * The kinds of mail that used to sit in the Needs Review queue, each built from the real text of
 * the email (identifiers cut to their last four digits): every one is now booked, closed with a
 * reason, or kept for a person with a clear question.
 */
class ReviewQueueKindsTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private MarketDataService market;
    private MfSchemeLinkService schemes;
    private HoldingRepository holdings;
    private EmailLLMParserService service;

    @BeforeEach
    void setUp() {
        market = mock(MarketDataService.class);
        schemes = mock(MfSchemeLinkService.class);
        holdings = mock(HoldingRepository.class);
        when(market.searchStocks(anyString())).thenReturn(List.of());
        service = new EmailLLMParserService(mock(LlmService.class), new LlmJsonParser(MAPPER), mock(AiAuditService.class),
            market, schemes, new SenderTrustEvaluator(), mock(EmailReviewService.class), mock(ParsedEmailImporter.class),
            mock(CasBalanceSnapshotRepository.class), mock(com.marketai.gmail.ledger.FinancialEventLedger.class));
        ReflectionTestUtils.setField(service, "minConfidence", 0.85);
        ReflectionTestUtils.setField(service, "holdingRepository", holdings);
    }

    private static JsonNode node(String json) throws Exception {
        return MAPPER.readTree(json);
    }

    private static Stock stock(String symbol, String name) {
        Stock s = new Stock();
        s.setSymbol(symbol);
        s.setName(name);
        return s;
    }

    private static String trade(String side, String name, String isin, int qty, String price, String evidence) {
        return "{\"instrument_type\":\"EQUITY\",\"transaction_type\":\"" + side + "\",\"symbol\":\"" + name + "\",\"isin\":"
            + (isin == null ? "null" : "\"" + isin + "\"") + ",\"quantity\":" + qty + ",\"price\":" + price
            + ",\"amount_inr\":" + new BigDecimal(price).multiply(BigDecimal.valueOf(qty)).toPlainString()
            + ",\"transaction_date\":\"2026-10-28\",\"evidence\":\"" + evidence + "\"}";
    }

    private static final String NOTE = "Contract Note as on Oct 28 2026 Ref No.:(4251272)\n";

    // ---- Contract notes: the stock a row names --------------------------------------------------

    @Test
    @DisplayName("a company the master only knows by a cut-off name is found from the ISIN of a position already held")
    void issuedSymbolFromHeldIsin() throws Exception {
        when(holdings.findEquitySymbolsByIsin("INE0LEZ01016")).thenReturn(List.of("ATHERENERG.NS"));
        String row = "28-10-2026 ATHER ENERGY LIMITED BUY 2 1646.8000 0.0000 1646.8000 0.0000 -3293.6000";
        var out = service.toParsedEmail(node(trade("BUY", "ATHER ENERGY LIMITED", "INE0LEZ01016", 2, "1646.8",
            row)), NOTE + row);

        assertThat(out.reason()).isNull();
        assertThat(out.parsed().getType()).isEqualTo(ParsedEmail.Type.TRADE_BUY);
        assertThat(out.parsed().getSymbol()).isEqualTo("ATHERENERG.NS");
    }

    @Test
    @DisplayName("a one-word company ('BSE LIMITED') is taken when the master's own name is exactly that word")
    void singleWordCompany() throws Exception {
        when(market.searchStocks("BSE")).thenReturn(List.of(stock("BSE", "BSE")));
        String row = "28-10-2026 BSE LIMITED BUY 5 3447.0000 0.0000 3447.0000 0.0000 -17235.0000";
        var out = service.toParsedEmail(node(trade("BUY", "BSE LIMITED", "INE118H01025", 5, "3447.0",
            row)), NOTE + row);

        assertThat(out.parsed()).isNotNull();
        assertThat(out.parsed().getSymbol()).isEqualTo("BSE");
    }

    @Test
    @DisplayName("a ticker that is the company name with letters dropped is taken only when it is the one fit")
    void abbreviatedTicker() throws Exception {
        when(market.searchStocks("Pace")).thenReturn(List.of(stock("PACEDIGITK", "PACEDIGITK")));
        when(market.searchStocks("PACE")).thenReturn(List.of(stock("PACEDIGITK", "PACEDIGITK")));
        String row = "28-10-2026 BSE - RD Pace Digitek Limited BUY 2 157.9000 0.0000 157.9000 0.0000 -315.8000";
        var out = service.toParsedEmail(node(trade("BUY", "Pace Digitek Limited", "INE0S3G01027", 2, "157.9",
            row)), NOTE + row);

        assertThat(out.parsed()).isNotNull();
        assertThat(out.parsed().getSymbol()).isEqualTo("PACEDIGITK");
    }

    @Test
    @DisplayName("an ISIN that holdings tie to a different ticker than the name suggested is not overridden by a fuzzy name")
    void conflictingIsinBlocksTheAbbreviatedMatch() throws Exception {
        when(market.searchStocks("PACE")).thenReturn(List.of(stock("PACEDIGITK", "PACEDIGITK")));
        when(holdings.findEquitySymbolsByIsin("INE0S3G01027")).thenReturn(List.of("PACEOTHER"));
        String row = "28-10-2026 BSE - RD Pace Digitek Limited BUY 2 157.9000 0.0000 157.9000 0.0000 -315.8000";
        var out = service.toParsedEmail(node(trade("BUY", "Pace Digitek Limited", "INE0S3G01027", 2, "157.9",
            row)), NOTE + row);

        assertThat(out.parsed() == null || "PACEOTHER".equals(out.parsed().getSymbol())).isTrue();
    }

    @Test
    @DisplayName("a stock nothing can name still waits with the usual question")
    void unknownStockStillAsks() throws Exception {
        String row = "28-10-2026 MYSTERY CO LIMITED BUY 2 100.0000 0.0000 100.0000 0.0000 -200.0000";
        var out = service.toParsedEmail(node(trade("BUY", "MYSTERY CO LIMITED", null, 2, "100.0",
            row)), NOTE + row);

        assertThat(out.parsed()).isNull();
        assertThat(out.reason()).contains("could not be confirmed");
    }

    // ---- Contract notes: same-day purchase after sale ------------------------------------------

    @Test
    @DisplayName("a sale listed before a later purchase of the same share that day is booked after it")
    void salesFollowSameDayPurchases() throws Exception {
        JsonNode rows = node("[" + trade("SELL", "HINDUSTAN AERONAUTIC", "INE066F01020", 12, "4882.0", "x") + ","
            + trade("SELL", "LARSEN & TOUBRO LTD.", "INE018A01030", 10, "3700.1", "x") + ","
            + trade("BUY", "HINDUSTAN AERONAUTIC", "INE066F01020", 10, "4814.0", "x") + ","
            + trade("BUY", "HINDUSTAN AERONAUTIC", "INE066F01020", 2, "4814.4", "x") + "]");

        List<JsonNode> ordered = EmailLLMParserService.buysBeforeSells(rows);

        assertThat(ordered).extracting(n -> n.get("transaction_type").asText() + " " + n.get("quantity").asInt())
            .containsExactly("SELL 10", "BUY 10", "BUY 2", "SELL 12");
    }

    @Test
    @DisplayName("rows with no same-day purchase of the same share keep the document's order")
    void otherRowsKeepTheirOrder() throws Exception {
        JsonNode rows = node("[" + trade("SELL", "A LTD", "INE000A01011", 1, "10.0", "x") + ","
            + trade("BUY", "B LTD", "INE000B01011", 1, "10.0", "x") + ","
            + trade("SELL", "C LTD", "INE000C01011", 1, "10.0", "x") + "]");

        assertThat(EmailLLMParserService.buysBeforeSells(rows)).extracting(n -> n.get("symbol").asText())
            .containsExactly("A LTD", "B LTD", "C LTD");
    }

    // ---- Broker cash lines -----------------------------------------------------------------------

    @Test
    @DisplayName("m.Stock's 'Fund Transfer' mail, read as a share purchase with no stock, is a cash line")
    void fundTransferIsABrokerFundsLine() throws Exception {
        JsonNode t = node("{\"instrument_type\":\"EQUITY\",\"transaction_type\":\"BUY\",\"symbol\":null,\"isin\":null,"
            + "\"quantity\":null,\"price\":null,\"amount_inr\":100000.00,\"evidence\":\"Amount: 100000.00\"}");

        assertThat(EmailLLMParserService.isBrokerFundsLine("mstock.com", t)).isTrue();
        assertThat(EmailLLMParserService.isBrokerFundsLine("hdfcbank.bank.in", t)).isFalse();
    }

    @Test
    @DisplayName("a real trade from a broker is never mistaken for a cash line")
    void aTradeIsNotAFundsLine() throws Exception {
        JsonNode t = node(trade("BUY", "BSE LIMITED", "INE118H01025", 5, "3447.0", "x"));

        assertThat(EmailLLMParserService.isBrokerFundsLine("mstock.com", t)).isFalse();
    }

    // ---- Credit card statement credits -----------------------------------------------------------

    private static String credit(String subType, String merchant, String amount, String evidence) {
        return "{\"instrument_type\":\"UPI\",\"transaction_type\":\"CREDIT\",\"sub_type\":" + (subType == null ? "null" : "\"" + subType + "\"")
            + ",\"merchant\":" + (merchant == null ? "null" : "\"" + merchant + "\"") + ",\"amount_inr\":" + amount
            + ",\"transaction_date\":\"2026-09-22\",\"status\":\"SUCCESS\",\"evidence\":\"" + evidence + "\"}";
    }

    private static final String CARD_STATEMENT = "Your FIRST Wealth Credit Card Statement\n22 Sep 26 UPICC/CR/2656/Google /utib/gpayref/UPI 130.00 CR\n"
        + "20-09-2026 PAYMENT RECEIVED THROUGH BBPS 7,600.00 Cr\n23 Sep 26 BillDesk BBPS CC Payment 3,441.00 CR\n";

    @Test
    @DisplayName("a UPI credit on a card statement labelled a refund is the bill being paid, not a refund")
    void upiCardCreditIsABillPayment() throws Exception {
        var out = service.toParsedEmail(node(credit("REFUND", null, "130.00", "22 Sep 26 UPICC/CR/2656/Google /utib/gpayref/UPI 130.00 CR")),
            CARD_STATEMENT);

        assertThat(out.resolved()).isTrue();
        assertThat(out.reason()).contains("credit card bill payment");
    }

    @Test
    @DisplayName("'PAYMENT RECEIVED THROUGH BBPS' labelled an own-account transfer is closed, not left to wait for an outgoing leg")
    void bbpsCardCreditLabelledOwnTransfer() throws Exception {
        var out = service.toParsedEmail(node(credit("OWN_TRANSFER", "PAYMENT RECEIVED THROUGH BBPS", "7600.00",
            "20-09-2026 PAYMENT RECEIVED THROUGH BBPS 7,600.00 Cr").replace("2026-09-22", "2026-09-20")), CARD_STATEMENT);

        assertThat(out.resolved()).isTrue();
    }

    @Test
    @DisplayName("a 'CC Payment' credit is no longer booked as income")
    void ccPaymentIsNotIncome() throws Exception {
        var out = service.toParsedEmail(node(credit(null, "BillDesk BBPS CC Payment", "3441.00",
            "23 Sep 26 BillDesk BBPS CC Payment 3,441.00 CR").replace("2026-09-22", "2026-09-23")), CARD_STATEMENT);

        assertThat(out.resolved()).isTrue();
        assertThat(out.parsed()).isNull();
    }

    @Test
    @DisplayName("a refund that says it is a refund is still booked as one")
    void realRefundStillBooked() throws Exception {
        var out = service.toParsedEmail(node(credit("REFUND", "ZEPTO", "240.00", "Refund of order from ZEPTO 240.00 CR")
            .replace("2026-09-22", "2026-09-12")), "Refund of order from ZEPTO 240.00 CR 12 Sep 2026");

        assertThat(out.parsed()).isNotNull();
        assertThat(out.parsed().getType()).isEqualTo(ParsedEmail.Type.REFUND);
    }

    // ---- IRCTC -----------------------------------------------------------------------------------

    @Test
    @DisplayName("an IRCTC cancellation whose refund is collected from the agent moves no money to any account")
    void irctcAgentRefund() throws Exception {
        String evidence = "We wish to inform you that your ticket against PNR Number: 1659 has been cancelled successfully as per your request. "
            + "Please collect Rs. 1910.36 from agent";
        var out = service.toParsedEmail(node("{\"instrument_type\":\"UPI\",\"transaction_type\":\"CREDIT\",\"sub_type\":\"REFUND\","
            + "\"merchant\":\"IRCTC\",\"amount_inr\":1910.36,\"transaction_date\":\"2026-11-20\",\"status\":\"SUCCESS\","
            + "\"evidence\":\"" + evidence + "\"}"), "Subject: Cancel Ticket 20 Nov 2026\n" + evidence);

        assertThat(out.resolved()).isTrue();
        assertThat(out.reason()).contains("collected from the booking agent");
    }

    @Test
    @DisplayName("an IRCTC refund that goes back to the account is still a refund")
    void irctcAccountRefundStillARefund() throws Exception {
        String evidence = "The refund amount of Rs. 2375.0 will be refunded back to your respective account shortly.";
        var out = service.toParsedEmail(node("{\"instrument_type\":\"UPI\",\"transaction_type\":\"CREDIT\",\"sub_type\":\"REFUND\","
            + "\"merchant\":\"IRCTC\",\"amount_inr\":2375.0,\"transaction_date\":\"2026-11-20\",\"status\":\"SUCCESS\","
            + "\"evidence\":\"" + evidence + "\"}"), "Cancel Ticket 20 Nov 2026 " + evidence);

        assertThat(out.parsed()).isNotNull();
        assertThat(out.parsed().getType()).isEqualTo(ParsedEmail.Type.REFUND);
    }

    // ---- Mutual funds ----------------------------------------------------------------------------

    private static final String HDFC_REDEMPTION = "HDFCMFOnline – Confirmation of REDEMPTION request\nTransaction Type\nRedemption\nUnits\nAll Free Units\n"
        + "Transaction Initiated Date\n06-Nov-2026 10:18:09 AM\n";

    @Test
    @DisplayName("a redemption request for 'all units' states nothing to book: it is closed with the reason")
    void redemptionRequestForAllUnits() throws Exception {
        when(schemes.resolveSchemeCodeByFundName(anyString())).thenReturn(Optional.of("118955"));
        var out = service.toParsedEmail(node("{\"instrument_type\":\"MF\",\"transaction_type\":\"REDEMPTION\","
            + "\"scheme_name\":\"HDFC Flexi Cap Fund Direct Plan Growth(02T)\",\"transaction_date\":\"2026-11-06\","
            + "\"evidence\":\"Transaction Initiated Date 06-Nov-2026 10:18:09 AM\"}"), HDFC_REDEMPTION);

        assertThat(out.resolved()).isTrue();
        assertThat(out.reason()).contains("neither units nor an amount");
    }

    @Test
    @DisplayName("a scheduled redemption of stated units is kept, with no invented amount, to be valued at the published NAV")
    void redemptionOfStatedUnits() throws Exception {
        when(schemes.resolveSchemeCodeByFundName(anyString())).thenReturn(Optional.of("119"));
        String source = "SBI Mutual Fund Scheduled Redemption\nSBI Focused Fund - Direct Plan - Growth\nScheduled Date\n:\n17 November 2026\n"
            + "Transaction Type\n:\nRedemption\nUnits\n:\n73.307\n";
        var out = service.toParsedEmail(node("{\"instrument_type\":\"MF\",\"transaction_type\":\"REDEMPTION\","
            + "\"scheme_name\":\"SBI Focused Fund - Direct Plan - Growth\",\"units\":73.307,\"transaction_date\":\"2026-11-17\","
            + "\"evidence\":\"Scheduled Date 17 November 2026\"}"), source);

        assertThat(out.parsed()).isNotNull();
        assertThat(out.parsed().getType()).isEqualTo(ParsedEmail.Type.MF_REDEEM);
        assertThat(out.parsed().getUnits()).isEqualByComparingTo("73.307");
        assertThat(out.parsed().getAmount()).isNull();
    }

    @Test
    @DisplayName("units the email never states are not trusted")
    void unitsNotInTheEmail() throws Exception {
        when(schemes.resolveSchemeCodeByFundName(anyString())).thenReturn(Optional.of("119"));
        var out = service.toParsedEmail(node("{\"instrument_type\":\"MF\",\"transaction_type\":\"REDEMPTION\","
            + "\"scheme_name\":\"SBI Focused Fund - Direct Plan - Growth\",\"units\":99.5,\"transaction_date\":\"2026-11-17\","
            + "\"evidence\":\"Scheduled Date 17 November 2026\"}"), "Scheduled Date 17 November 2026 Units 73.307");

        assertThat(out.parsed()).isNull();
        assertThat(out.reason()).contains("not stated in the email");
    }

    @Test
    @DisplayName("a registrar's separate plan and option are put back on the scheme name before it is matched to AMFI")
    void planAndOptionRestored() throws Exception {
        when(schemes.resolveSchemeCodeByFundName("SBI Aggressive Hybrid Fund")).thenReturn(Optional.empty());
        when(schemes.resolveSchemeCodeByFundName("SBI Aggressive Hybrid Fund Direct Plan Growth")).thenReturn(Optional.of("119609"));
        String evidence = "17-Nov-2026 Purchase - Systematic-Normal - Instalment 262/1303 499.98 361.3961 361.3961 1.383 382.544";
        var out = service.toParsedEmail(node("{\"instrument_type\":\"MF\",\"transaction_type\":\"SIP\","
            + "\"scheme_name\":\"SBI Aggressive Hybrid Fund\",\"plan_type\":\"Direct\",\"option_type\":\"Growth\","
            + "\"isin\":\"INF200K01RY0\",\"transaction_date\":\"2026-11-17\",\"amount_inr\":499.98,\"nav\":361.3961,\"units\":1.383,"
            + "\"evidence\":\"" + evidence + "\"}"), evidence);

        assertThat(out.parsed()).isNotNull();
        assertThat(out.parsed().getFundName()).isEqualTo("SBI Aggressive Hybrid Fund Direct Plan Growth");
    }

    @Test
    @DisplayName("withPlanAndOption adds only what the name lacks")
    void withPlanAndOption() {
        assertThat(EmailLLMParserService.withPlanAndOption("X Fund", "Direct", "Growth")).isEqualTo("X Fund Direct Plan Growth");
        assertThat(EmailLLMParserService.withPlanAndOption("X Fund - Regular Plan", "Regular", "Growth")).isEqualTo("X Fund - Regular Plan Growth");
        assertThat(EmailLLMParserService.withPlanAndOption("X Fund Direct Growth", "Direct", "Growth")).isEqualTo("X Fund Direct Growth");
        assertThat(EmailLLMParserService.withPlanAndOption("X Fund", null, null)).isEqualTo("X Fund");
    }
}
