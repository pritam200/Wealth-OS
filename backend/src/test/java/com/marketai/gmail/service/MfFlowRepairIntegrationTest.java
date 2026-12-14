package com.marketai.gmail.service;

import com.marketai.ai.review.entity.EmailReviewItem;
import com.marketai.ai.review.entity.ReviewStatus;
import com.marketai.ai.review.repository.EmailReviewItemRepository;
import com.marketai.auth.entity.User;
import com.marketai.auth.repository.UserRepository;
import com.marketai.common.ledger.Provenance;
import com.marketai.gmail.ledger.EmailFinancialEvent;
import com.marketai.gmail.ledger.EmailFinancialEventRepository;
import com.marketai.gmail.ledger.EventState;
import com.marketai.mf.entity.MfNavHistory;
import com.marketai.mf.repository.MfNavHistoryRepository;
import com.marketai.portfolio.dto.AddHoldingRequest;
import com.marketai.portfolio.entity.Holding;
import com.marketai.portfolio.entity.Portfolio;
import com.marketai.portfolio.entity.Transaction;
import com.marketai.portfolio.repository.HoldingRepository;
import com.marketai.portfolio.repository.PortfolioRepository;
import com.marketai.portfolio.repository.TransactionRepository;
import com.marketai.portfolio.service.PortfolioService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The HDFC Flexi Cap case end to end, built from redacted real rows: ₹3,28,797.46 credited on 11 Nov for a
 * redemption requested on 6 Nov, the CAS opening lot of 133.081 units, weekly ₹5,000 debits to the fund house, and
 * published NAVs. The dry run must write nothing; the apply must book the sale once and nothing the second time.
 */
@SpringBootTest
@ActiveProfiles("test")
@Transactional
class MfFlowRepairIntegrationTest {

    static final String FLEXI = "HDFC Flexi Cap Fund - Direct Plan - Growth Option";
    static final String OPENING_NOTE = "Imported from CAS summary (cost value only); buy date unknown";

    @Autowired private UserRepository users;
    @Autowired private PortfolioRepository portfolios;
    @Autowired private HoldingRepository holdings;
    @Autowired private TransactionRepository txns;
    @Autowired private PortfolioService portfolioService;
    @Autowired private EmailFinancialEventRepository events;
    @Autowired private EmailReviewItemRepository items;
    @Autowired private MfNavHistoryRepository navs;
    @Autowired private MfFlowRepairService repair;
    @Autowired private MfRedemptionRequests requests;

    private User user;
    private Portfolio portfolio;
    private Holding flexi;
    private Holding smallCapRegular;

    private void nav(String code, String date, String nav) {
        navs.save(MfNavHistory.builder().schemeCode(code).date(LocalDate.parse(date)).nav(new BigDecimal(nav)).build());
    }

    private AddHoldingRequest buy(String symbol, String name, String isin, String units, String price, String date, String notes) {
        AddHoldingRequest r = new AddHoldingRequest();
        r.setSymbol(symbol);
        r.setName(name);
        r.setIsin(isin);
        r.setFolio("XXXX6883/01");
        r.setQuantity(new BigDecimal(units));
        r.setPrice(new BigDecimal(price));
        r.setTransactionDate(LocalDate.parse(date));
        r.setCharges(BigDecimal.ZERO);
        r.setNotes(notes);
        r.setProvenance(Provenance.manual());
        return r;
    }

    private EmailFinancialEvent event(String msg, String type, EventState state, String date, String amount, String instrument,
                                      String merchant, String account, String provider, String evidence, String reason) {
        return events.save(EmailFinancialEvent.builder().userId(user.getId()).gmailMessageId(msg).eventKey(msg + ":" + type + ":" + date)
            .itemIndex(0).sourceKind("BODY").eventType(type).state(state).eventDate(LocalDate.parse(date))
            .amount(amount == null ? null : new BigDecimal(amount)).instrument(instrument).merchant(merchant).account(account)
            .statementProvider(provider).evidence(evidence).reason(reason).extractionMethod("EMAIL_LLM").build());
    }

    @AfterEach
    void switchApplyBackOff() {
        ReflectionTestUtils.setField(repair, "allowApply", false);
    }

    @BeforeEach
    void fixture() {
        user = users.save(User.builder().email("mfflow-" + System.nanoTime() + "@test.local").password("h").name("T").build());
        portfolio = portfolios.save(Portfolio.builder().user(user).name("Mutual Funds").build());

        flexi = portfolioService.addHolding(portfolio.getId(), user.getId(),
            buy("HDFCFLEXICAPFUNDDIRECTPLANGROW.MF", FLEXI, "INF179K01UT0", "133.0810", "2194.1524", "2026-10-14", OPENING_NOTE));
        flexi.setAmfiSchemeCode("118955");
        flexi.applyPrice(new BigDecimal("2456.3770"), LocalDate.parse("2026-12-07"));
        holdings.save(flexi);
        // The 2 Dec purchase the user accepted from the HDFC order confirmation.
        portfolioService.addHolding(portfolio.getId(), user.getId(),
            buy("HDFCFLEXICAPFUNDDIRECTPLANGROW.MF", FLEXI, "INF179K01UT0", "16.4889", "2425.8770", "2026-12-02", "Units estimated from the AMFI NAV of 2026-12-02"));

        smallCapRegular = portfolioService.addHolding(portfolio.getId(), user.getId(),
            buy("ICICIPRUDENTIALSMALLCAPFUNDGRO.MF", "ICICI Prudential Small Cap Fund - Growth (formerly ICICI Prudential Smallcap Fund)",
                "INF109K01BI0", "470.0830", "89.3447", "2026-10-14", OPENING_NOTE));
        smallCapRegular.setAmfiSchemeCode("106823");
        holdings.save(smallCapRegular);
        portfolioService.addHolding(portfolio.getId(), user.getId(),
            buy("ICICIPRUDENTIALSMALLCAPFUNDDIR.MF", "ICICI Prudential Small Cap Fund - Direct Plan - Growth", "INF109K015M0", "299.2730", "93.5601",
                "2026-10-14", OPENING_NOTE));

        nav("118955", "2026-11-05", "2305.346");
        nav("118955", "2026-11-06", "2335.942");
        nav("118955", "2026-11-12", "2374.132");
        nav("118955", "2026-11-19", "2395.847");
        nav("118955", "2026-11-26", "2429.142");
        nav("118955", "2026-12-03", "2430.899");

        // The 6 Nov request email, closed because it states neither units nor an amount.
        event("req6nov", "MF/REDEMPTION", EventState.RESOLVED, "2026-11-06", null, "HDFC Flexi Cap Fund Direct Plan Growth(02T)", null,
            "XXXX6883", "hdfcmf.com", "Transaction Initiated Date 06-Nov-2026 10:18:09 AM",
            "A redemption request or processing notice that states neither units nor an amount — the fund house's statement of account books the units and proceeds.");
        // The credit on the HDFC Bank statement, and its parked review item.
        EmailFinancialEvent credit = event("stmt", "MF/REDEMPTION", EventState.REQUIRES_REVIEW, "2026-11-11", "328797.46",
            "HDFC Flexi Cap Fund DP Growth", null, "HDFC Bank", "hdfcbank.bank.in",
            "11/11/2026 FT- HDFC MUTUAL FUND REDEMPTION NEW A/C - HDFC Flexi Cap Fund DP Growth Value Dt 11/11/2026 Ref ••••3655 0.00 3,28,797.46 4,91,805.57",
            "The mutual fund scheme could not be matched to an AMFI scheme, or the transaction type was unclear.");
        credit.setItemIndex(1390007);
        events.save(credit);
        items.save(EmailReviewItem.builder().userId(user.getId()).gmailMessageId("stmt").itemIndex(1390007)
            .subject("HDFC Bank Combined Email Statement for November-2026").proposedType("UNKNOWN").status(ReviewStatus.PENDING)
            .reviewReason("The mutual fund scheme could not be matched to an AMFI scheme, or the transaction type was unclear.").build());

        // Weekly ₹5,000 debits to the fund house: the alert email, and for some the statement line of the same debit.
        for (String d : List.of("2026-11-05", "2026-11-12", "2026-11-19", "2026-11-26", "2026-12-03")) {
            event("alert" + d, "BANK/DEBIT", EventState.RESOLVED, d, "5000.00", null, "HDFC Mutual Fund", "HDFC Bank 2548", "hdfcbank.bank.in",
                "Rs.5000.00 has been debited from HDFC Bank Account Number XXXXXXXXXX2548 towards HDFC Mutual Fund OTM/••••0633 on " + d,
                EmailLLMParserService.INVESTMENT_MONEY_REASON);
        }
        // The fund house's own debit alerts for the first three Thursdays name the scheme and plan; they teach the mandate.
        for (String d : List.of("2026-11-05", "2026-11-12", "2026-11-19")) {
            event("camsalert" + d, "MF/SIP", EventState.REQUIRES_REVIEW, d, "5000.00", FLEXI, null, "23326883", "CAMS",
                "Installment Amount (Rs.)\n:5000", "Units for '" + FLEXI + "' could not be determined (units=null, nav=null, amount=5000).");
        }
        event("stmt12", "BANK/DEBIT", EventState.RESOLVED, "2026-11-12", "5000.00", null, "HDFC Mutual Fund", "HDFC Bank", "hdfcbank.bank.in",
            "12/11/2026 ACH D- BD_HDFCMF-TJOK13124526 Value Dt 12/11/2026 Ref ••••9180 5,000.00 0.00 4,86,805.57",
            EmailLLMParserService.INVESTMENT_MONEY_REASON);
        // Axis-account debits that name the scheme but not its plan; one has its own purchase confirmation.
        event("axis23", "BANK/DEBIT", EventState.RESOLVED, "2026-11-23", "5000.00", null, "HDFC Flexi Cap F", "Axis Bank XX3054", "axis.bank.in",
            "A/c no. XX3054 has been debited with INR 5000.00 on 23-11-2026 12:11:45 IST by HDFC Flexi Cap F/••••5230.",
            EmailLLMParserService.INVESTMENT_MONEY_REASON);
        event("axis23c", "MF/SIP", EventState.REQUIRES_REVIEW, "2026-11-23", "5000.00", "HDFC Flexi Cap Fund - Regular Plan - Growth", null, null,
            null, "Amount: INR 5000.0", "Units could not be determined");

        // ICICI Small Cap SIP of 4 Nov, stated in full but parked because the name carried no plan.
        items.save(EmailReviewItem.builder().userId(user.getId()).gmailMessageId("icici4nov").itemIndex(0)
            .subject("Folio XXXX3217 - Processing of systematic Purchase in ICICI Prudential Mutual Fund").proposedType("UNKNOWN")
            .status(ReviewStatus.PENDING).reviewReason("The mutual fund scheme could not be matched to an AMFI scheme, or the transaction type was unclear.")
            .extractedFields("{\"instrument_type\":\"MF\",\"transaction_type\":\"SIP\",\"scheme_name\":\"ICICI Prudential Small Cap Fund - Growth\","
                + "\"folio_number\":\"XXXX3217\",\"transaction_date\":\"2026-11-04\",\"amount_inr\":11000.0,\"units\":126.678,\"nav\":86.83}").build());
    }

    private static final MfFlowRepairService.Options OPTIONS = MfFlowRepairService.Options.from(LocalDate.parse("2026-11-06"));

    @Test
    @DisplayName("the dry run lists every row it would write, changes nothing, and shows the totals before and after")
    void dryRunWritesNothing() {
        long txnsBefore = txns.count();
        long itemsBefore = items.findByUserIdAndStatusOrderByCreatedAtDesc(user.getId(), ReviewStatus.PENDING).size();
        BigDecimal unitsBefore = holdings.findById(flexi.getId()).orElseThrow().getQuantity();

        MfFlowRepairService.Report report = repair.dryRun(user, OPTIONS);

        report.actions().forEach(a -> System.out.println("DRYRUN " + a));
        report.funds().forEach(f -> System.out.println("DRYRUN-FUND " + f));
        System.out.println("DRYRUN-TOTAL before=" + report.mfValueBefore() + " after=" + report.mfValueAfter());

        assertThat(report.dryRun()).isTrue();
        assertThat(txns.count()).isEqualTo(txnsBefore);
        assertThat(items.findByUserIdAndStatusOrderByCreatedAtDesc(user.getId(), ReviewStatus.PENDING)).hasSize((int) itemsBefore);
        assertThat(holdings.findById(flexi.getId()).orElseThrow().getQuantity()).isEqualByComparingTo(unitsBefore);

        MfFlowRepairService.Action sale = report.actions().stream().filter(a -> a.kind().equals("REDEMPTION")).findFirst().orElseThrow();
        assertThat(sale.status()).isEqualTo("BOOK");
        assertThat(sale.date()).isEqualTo(LocalDate.parse("2026-11-06"));
        assertThat(sale.units()).isEqualByComparingTo("133.0810");
        assertThat(sale.units().multiply(sale.price())).isCloseTo(new BigDecimal("328797.46"), org.assertj.core.data.Offset.offset(new BigDecimal("0.05")));
        assertThat(sale.symbol()).isEqualTo(flexi.getSymbol());
        assertThat(sale.reviewItemId()).isNotNull();

        List<MfFlowRepairService.Action> sips = report.actions().stream().filter(a -> a.kind().equals("SIP_DEBIT") && a.status().equals("BOOK")).toList();
        assertThat(sips).extracting(MfFlowRepairService.Action::date)
            .containsExactly(LocalDate.parse("2026-11-12"), LocalDate.parse("2026-11-19"), LocalDate.parse("2026-11-26"), LocalDate.parse("2026-12-03"));
        assertThat(sips.get(0).units()).isEqualByComparingTo(new BigDecimal("5000").divide(new BigDecimal("2374.132"), 4, java.math.RoundingMode.HALF_UP));
        assertThat(report.actions()).anyMatch(a -> a.eventId() != null && a.note() != null && a.note().contains("not its plan"));

        MfFlowRepairService.Action allotment = report.actions().stream().filter(a -> a.kind().equals("ALLOTMENT")).findFirst().orElseThrow();
        assertThat(allotment.status()).isEqualTo("BOOK");
        assertThat(allotment.symbol()).isEqualTo("ICICIPRUDENTIALSMALLCAPFUNDGRO.MF");
        assertThat(allotment.units()).isEqualByComparingTo("126.678");

        assertThat(report.mfValueAfter()).isLessThan(report.mfValueBefore().add(new BigDecimal("0.01")));
        MfFlowRepairService.FundTotals flexiTotals = report.funds().stream().filter(f -> f.symbol().equals(flexi.getSymbol())).findFirst().orElseThrow();
        assertThat(flexiTotals.unitsBefore()).isEqualByComparingTo("149.5699");
    }

    @Test
    @DisplayName("apply refuses to write until it is switched on deliberately")
    void applyIsOffByDefault() {
        assertThatThrownBy(() -> repair.apply(user, OPTIONS)).hasMessageContaining("allow-apply");
    }

    @Test
    @DisplayName("apply books the sale against the held lot once, closes its request, event and item, and a second apply books nothing")
    void applyIsIdempotent() {
        ReflectionTestUtils.setField(repair, "allowApply", true);

        MfFlowRepairService.Report first = repair.apply(user, OPTIONS);
        assertThat(first.dryRun()).isFalse();
        assertThat(first.toBook()).isEqualTo(6);

        List<Transaction> ledger = txns.findByHoldingIdOrderByTransactionDateAscIdAsc(flexi.getId());
        Transaction sale = ledger.stream().filter(t -> t.getType() == Transaction.TransactionType.SELL).findFirst().orElseThrow();
        assertThat(sale.getQuantity()).isEqualByComparingTo("133.0810");
        assertThat(sale.getTransactionDate()).isEqualTo(LocalDate.parse("2026-11-06"));
        assertThat(sale.getNotes()).contains("read as the whole holding being redeemed");
        assertThat(ledger.stream().filter(t -> t.getType() == Transaction.TransactionType.BUY && t.getNotes() != null
            && t.getNotes().contains("SIP debit"))).hasSize(4);

        EmailFinancialEvent credit = events.findByUserIdAndGmailMessageIdOrderByIdAsc(user.getId(), "stmt").get(0);
        assertThat(credit.getState()).isEqualTo(EventState.IMPORTED);
        assertThat(credit.getReason()).contains("not income");
        assertThat(items.findByUserIdAndGmailMessageIdAndItemIndex(user.getId(), "stmt", 1390007).orElseThrow().getStatus()).isEqualTo(ReviewStatus.ACCEPTED);
        assertThat(requests.openRequests(user.getId())).isEmpty();
        assertThat(items.findByUserIdAndGmailMessageIdAndItemIndex(user.getId(), "icici4nov", 0).orElseThrow().getStatus()).isEqualTo(ReviewStatus.ACCEPTED);

        long txnsAfterFirst = txns.count();
        MfFlowRepairService.Report second = repair.apply(user, OPTIONS);
        assertThat(second.toBook()).isZero();
        assertThat(txns.count()).isEqualTo(txnsAfterFirst);

        Holding after = holdings.findById(flexi.getId()).orElseThrow();
        BigDecimal sipUnits = first.actions().stream().filter(a -> a.kind().equals("SIP_DEBIT") && a.status().equals("BOOK"))
            .map(MfFlowRepairService.Action::units).reduce(BigDecimal.ZERO, BigDecimal::add);
        assertThat(after.getQuantity()).isEqualByComparingTo(new BigDecimal("16.4889").add(sipUnits));
    }

    @Test
    @DisplayName("the weekly debits are attributed by the fund house's alerts, never by an assumed fund; the 26 Nov and 3 Dec debits follow the learned mandate")
    void debitsAreAttributedByEvidence() {
        MfFlowRepairService.Report report = repair.dryRun(user, OPTIONS);
        List<MfFlowRepairService.Action> sips = report.actions().stream().filter(a -> a.kind().equals("SIP_DEBIT") && a.status().equals("BOOK")).toList();
        assertThat(sips).extracting(MfFlowRepairService.Action::note).anyMatch(n -> n.startsWith("Verified")).anyMatch(n -> n.startsWith("Inferred from the mandate"));
        assertThat(sips).extracting(MfFlowRepairService.Action::symbol).containsOnly(flexi.getSymbol());
        assertThat(report.unverifiedDebits()).isZero();
        assertThat(report.mfValueAfterWithoutSips()).isNotNull().isLessThan(report.mfValueAfter());
    }

    @Test
    @DisplayName("with no alert naming the scheme, the debits are listed and counted as cash in transit but booked to no fund")
    void debitsWithoutEvidenceAreNotAttributed() {
        events.deleteAll(events.findByUserIdAndEventTypeOrderByEventDateDescIdDesc(user.getId(), "MF/SIP").stream()
            .filter(e -> e.getGmailMessageId().startsWith("camsalert")).toList());
        MfFlowRepairService.Report report = repair.dryRun(user, OPTIONS);
        assertThat(report.actions().stream().filter(a -> a.kind().equals("SIP_DEBIT") && a.status().equals("BOOK"))).isEmpty();
        assertThat(report.actions()).anyMatch(a -> a.kind().equals("SIP_DEBIT") && a.status().equals("UNVERIFIED")
            && a.note().contains("no alert or rule names the scheme"));
        assertThat(report.unverifiedDebits()).isPositive();
        assertThat(report.unverifiedAmount()).isPositive();
        assertThat(report.actions().stream().filter(a -> a.kind().equals("REDEMPTION")).findFirst().orElseThrow().status()).isEqualTo("BOOK");
    }
}
