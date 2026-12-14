package com.marketai.gmail.service;

import com.marketai.ai.review.entity.EmailReviewItem;
import com.marketai.ai.review.entity.ReviewStatus;
import com.marketai.ai.review.repository.EmailReviewItemRepository;
import com.marketai.auth.entity.User;
import com.marketai.auth.repository.UserRepository;
import com.marketai.common.ledger.Provenance;
import com.marketai.gmail.entity.ExcludedSender;
import com.marketai.gmail.ledger.EmailFinancialEvent;
import com.marketai.gmail.ledger.EmailFinancialEventRepository;
import com.marketai.gmail.ledger.EventState;
import com.marketai.gmail.repository.ExcludedSenderRepository;
import com.marketai.learning.LearningStatus;
import com.marketai.learning.ParserGap;
import com.marketai.learning.ParserGapRepository;
import com.marketai.learning.SipMandateRule;
import com.marketai.learning.SipMandateRuleRepository;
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
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The HDFC Bank …2548 weekly ₹5,000 mandate end to end, from redacted copies of what is stored: Thursday debits from 24 Sep,
 * three extra debits on 1 Oct, only two fund-house debit alerts (15 and 22 Oct), the CAS summary of 14 Oct, the 6 Nov
 * "All Free Units" request and its ₹3,28,797.46 credit, three 9 Dec requests with no proceeds, and a family member's Axis
 * accounts that are excluded from sync.
 */
@SpringBootTest
@ActiveProfiles("test")
@Transactional
class SipMandateIntegrationTest {

    static final String FLEXI = "HDFC Flexi Cap Fund - Direct Plan - Growth Option";
    static final String MID_CAP = "HDFC Mid Cap Fund - Direct Plan - Growth Option";
    static final String OPENING_NOTE = "Imported from CAS summary (cost value only); buy date unknown (import date used)";

    @Autowired private UserRepository users;
    @Autowired private PortfolioRepository portfolios;
    @Autowired private HoldingRepository holdings;
    @Autowired private TransactionRepository txns;
    @Autowired private PortfolioService portfolioService;
    @Autowired private EmailFinancialEventRepository events;
    @Autowired private EmailReviewItemRepository items;
    @Autowired private MfNavHistoryRepository navs;
    @Autowired private MfFlowRepairService repair;
    @Autowired private SipMandateService mandates;
    @Autowired private SipMandateRuleRepository rules;
    @Autowired private ParserGapRepository gaps;
    @Autowired private ExcludedSenderRepository excludedSenders;
    @Autowired private com.marketai.learning.LearningController learningController;

    private User user;
    private Portfolio portfolio;
    private Holding flexi;
    private final Map<String, String> navByDate = new LinkedHashMap<>();

    private static final MfFlowRepairService.Options ALL = MfFlowRepairService.Options.none();

    private void nav(String date, String nav) {
        navByDate.put(date, nav);
        navs.save(MfNavHistory.builder().schemeCode("118955").date(LocalDate.parse(date)).nav(new BigDecimal(nav)).build());
    }

    private AddHoldingRequest buy(String units, String price, String date, String notes) {
        AddHoldingRequest r = new AddHoldingRequest();
        r.setSymbol("HDFCFLEXICAPFUNDDIRECTPLANGROW.MF");
        r.setName(FLEXI);
        r.setIsin("INF179K01UT0");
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

    private EmailFinancialEvent debit(String msg, String date, String amount) {
        return event(msg, "BANK/DEBIT", EventState.RESOLVED, date, amount, null, "HDFC Mutual Fund", "HDFC Bank 2548", "hdfcbank.bank.in",
            "Rs." + amount + " has been debited from HDFC Bank Account Number XXXXXXXXXX2548 towards HDFC Mutual Fund OTM/••••0633 "
                + "with UMRN HDFC••••2408 on " + date, EmailLLMParserService.INVESTMENT_MONEY_REASON);
    }

    private EmailFinancialEvent alert(String msg, String date, String amount, String instrument) {
        return event(msg, "MF/SIP", EventState.REQUIRES_REVIEW, date, amount, instrument, null, "23326883", "CAMS",
            "Installment Amount (Rs.)\n:" + amount, "Units for '" + instrument + "' could not be determined (units=null, nav=null, amount=" + amount + ").");
    }

    private EmailFinancialEvent pendingRequest(String msg, String date, String instrument) {
        return event(msg, "MF/REDEMPTION", EventState.RESOLVED, date, null, instrument, null, "23326883", "mailer-mf.hdfcfund.com",
            "Transaction Initiated Date " + date + " All Free Units",
            MfRedemptionRequests.pendingReason("a request for " + instrument + " that states neither units nor an amount.", "Redeem All Free Units"));
    }

    @AfterEach
    void switchApplyBackOff() {
        ReflectionTestUtils.setField(repair, "allowApply", false);
    }

    @BeforeEach
    void fixture() {
        user = users.save(User.builder().email("sipmandate-" + System.nanoTime() + "@test.local").password("h").name("T").build());
        portfolio = portfolios.save(Portfolio.builder().user(user).name("Mutual Funds").build());

        flexi = portfolioService.addHolding(portfolio.getId(), user.getId(), buy("133.0810", "2194.1524", "2026-10-14", OPENING_NOTE));
        flexi.setAmfiSchemeCode("118955");
        flexi.applyPrice(new BigDecimal("2456.3770"), LocalDate.parse("2026-12-07"));
        holdings.save(flexi);
        portfolioService.addHolding(portfolio.getId(), user.getId(), buy("16.4889", "2425.8770", "2026-12-02", "Units estimated from the AMFI NAV of 2026-12-02"));

        nav("2026-10-15", "2290.110");
        nav("2026-10-22", "2301.220");
        nav("2026-10-29", "2310.330");
        nav("2026-11-05", "2305.346");
        nav("2026-11-06", "2335.942");
        nav("2026-11-12", "2374.132");
        nav("2026-11-19", "2395.847");
        nav("2026-11-26", "2429.142");
        nav("2026-12-03", "2430.899");

        for (String d : List.of("2026-09-24", "2026-10-01", "2026-10-08", "2026-10-15", "2026-10-22", "2026-10-29", "2026-11-05",
                "2026-11-12", "2026-11-19", "2026-11-26", "2026-12-03")) {
            debit("thu-" + d, d, "5000.00");
        }
        debit("extra-a", "2026-10-01", "5000.00");
        debit("extra-b", "2026-10-01", "5000.00");
        debit("extra-c", "2026-10-01", "15000.00");

        alert("cams-15oct", "2026-10-15", "5000.00", FLEXI);
        alert("cams-22oct", "2026-10-22", "5000.00", FLEXI);

        event("req6nov", "MF/REDEMPTION", EventState.RESOLVED, "2026-11-06", null, "HDFC Flexi Cap Fund Direct Plan Growth(02T)", null,
            "23326883", "mailer-mf.hdfcfund.com", "Transaction Initiated Date 06-Nov-2026 10:18:09 AM All Free Units",
            MfRedemptionRequests.pendingReason("a request for HDFC Flexi Cap Fund dated 2026-11-06 that states neither units nor an amount.",
                "Redeem All Free Units"));
        event("credit11nov", "MF/REDEMPTION", EventState.REQUIRES_REVIEW, "2026-11-11", "328797.46", "HDFC Flexi Cap Fund DP Growth", null,
            "HDFC Bank", "hdfcbank.bank.in",
            "11/11/2026 FT- HDFC MUTUAL FUND REDEMPTION NEW A/C - HDFC Flexi Cap Fund DP Growth Value Dt 11/11/2026 Ref ••••3655 0.00 3,28,797.46 4,91,805.57",
            "The mutual fund scheme could not be matched to an AMFI scheme, or the transaction type was unclear.");
        pendingRequest("req9dec-small", "2026-12-09", "HDFC Small Cap Fund - Direct Plan - Growth Option");
        pendingRequest("req9dec-mid", "2026-12-09", MID_CAP);
        pendingRequest("req9dec-bfsi", "2026-12-09", "HDFC Banking and Financial Services Fund - Direct Plan - Growth Option");

        excludedSenders.save(ExcludedSender.builder().userId(user.getId()).pattern("alerts@axis.bank.in").label("Family Axis accounts").build());
        event("axis-debit-3054", "BANK/DEBIT", EventState.RESOLVED, "2026-10-15", "5000.00", null, "HDFC Flexi Cap F", "Axis Bank XX3054",
            "axis.bank.in", "A/c no. XX3054 has been debited with INR 5000.00 on 15-10-2026 by HDFC Flexi Cap F/••••5230.",
            EmailLLMParserService.INVESTMENT_MONEY_REASON);
        event("axis-debit-6248", "BANK/DEBIT", EventState.RESOLVED, "2026-10-22", "5000.00", null, "HDFC Flexi Cap F", "Axis Bank XX6248",
            "AXIS_BANK", "A/c no. XX6248 has been debited with INR 5000.00 on 22-10-2026 by HDFC Flexi Cap F/••••6778.",
            EmailLLMParserService.INVESTMENT_MONEY_REASON);
        event("axis-misread", "MF/REDEMPTION", EventState.REQUIRES_REVIEW, "2026-10-01", "5000.00", "HDFC Flexi Cap F/172176778", null, null,
            "AXIS_BANK", "Your A/c no. XX6248 has been debited with INR 5000.00 on 01-10-2026 00:27:52 IST by HDFC Flexi Cap F/••••6778.",
            "The figures for [amount_inr, transaction_date] could not be found in the email text, so they were not trusted.");
        event("axis-credit-6248", "MF/REDEMPTION", EventState.REQUIRES_REVIEW, "2026-11-13", "140000.00", "HDFC Flexi Cap Fund Direct Plan Growth",
            null, "Axis Bank XX6248", "axis.bank.in", "A/c no. XX6248 has been credited with INR 140000.00 on 13-11-2026 towards redemption proceeds.",
            "The mutual fund scheme could not be matched to an AMFI scheme, or the transaction type was unclear.");
        event("axis-regular-sip", "MF/SIP", EventState.REQUIRES_REVIEW, "2026-10-16", "5000.00", "HDFC Flexi Cap Fund - Regular Plan - Growth",
            null, "Axis Bank", "AXIS_BANK", "Amount: INR 5000.0", "Units could not be determined");
    }

    private static List<MfFlowRepairService.Action> sips(MfFlowRepairService.Report r, String status) {
        return r.actions().stream().filter(a -> a.kind().equals("SIP_DEBIT") && a.status().equals(status)).toList();
    }

    private BigDecimal sipUnits(String date) {
        return new BigDecimal("5000").divide(new BigDecimal(navByDate.get(date)), 4, RoundingMode.HALF_UP);
    }

    // --- items 1 and 2: the mandate is learned from alerts, and only what the evidence covers is attributed ------------------------

    @Test
    @DisplayName("the dry run learns the mandate from the two alerts, books the 8 debits after the 14 Oct summary, only attributes the 3 before it, and leaves the 3 extras unverified")
    void dryRunClassifiesEveryDebit() {
        long txnsBefore = txns.count();
        MfFlowRepairService.Report report = repair.dryRun(user, ALL);
        report.actions().forEach(a -> System.out.println("MANDATE-DRYRUN " + a.kind() + " " + a.status() + " " + a.date() + " " + a.amount() + " " + a.units()));

        assertThat(sips(report, "BOOK")).extracting(MfFlowRepairService.Action::date).containsExactly(
            LocalDate.parse("2026-10-15"), LocalDate.parse("2026-10-22"), LocalDate.parse("2026-10-29"), LocalDate.parse("2026-11-05"),
            LocalDate.parse("2026-11-12"), LocalDate.parse("2026-11-19"), LocalDate.parse("2026-11-26"), LocalDate.parse("2026-12-03"));
        assertThat(sips(report, "BOOK")).extracting(MfFlowRepairService.Action::symbol).containsOnly(flexi.getSymbol());
        assertThat(sips(report, "BOOK").get(0).note()).startsWith("Verified");
        assertThat(sips(report, "BOOK").get(1).note()).startsWith("Verified");
        assertThat(sips(report, "BOOK").get(2).note()).startsWith("Inferred from the mandate").contains("revocable");

        assertThat(sips(report, "ATTRIBUTED_ONLY")).extracting(MfFlowRepairService.Action::date).containsExactly(
            LocalDate.parse("2026-09-24"), LocalDate.parse("2026-10-01"), LocalDate.parse("2026-10-08"));
        assertThat(sips(report, "ATTRIBUTED_ONLY")).allSatisfy(a -> {
            assertThat(a.units()).as("units already inside the 14 Oct summary are not added again").isNull();
            assertThat(a.note()).contains("CAS summary of 2026-10-14");
        });

        assertThat(sips(report, "UNVERIFIED")).hasSize(3);
        assertThat(sips(report, "UNVERIFIED")).extracting(MfFlowRepairService.Action::amount)
            .containsExactlyInAnyOrder(new BigDecimal("5000.00"), new BigDecimal("5000.00"), new BigDecimal("15000.00"));
        assertThat(sips(report, "UNVERIFIED")).allSatisfy(a -> {
            assertThat(a.date()).isEqualTo(LocalDate.parse("2026-10-01"));
            assertThat(a.fund()).isEqualTo("HDFC MF SIP — scheme unverified");
            assertThat(a.symbol()).isNull();
        });
        assertThat(report.unverifiedDebits()).isEqualTo(3);
        assertThat(report.unverifiedAmount()).isEqualByComparingTo("25000");
        assertThat(report.attributedOnly()).isEqualTo(3);

        assertThat(txns.count()).as("a dry run writes nothing").isEqualTo(txnsBefore);
        assertThat(rules.findByUserIdOrderByUpdatedAtDesc(user.getId())).isEmpty();
        assertThat(gaps.findByUserIdOrderByLastSeenDesc(user.getId())).isEmpty();
        assertThat(items.findByUserIdAndStatusOrderByCreatedAtDesc(user.getId(), ReviewStatus.PENDING)).isEmpty();
    }

    @Test
    @DisplayName("apply stores the rule with its evidence, books each debit once, files ONE gap and ONE item for the unverified three, and is idempotent")
    void applyLearnsBooksAndFilesOneGap() {
        ReflectionTestUtils.setField(repair, "allowApply", true);
        MfFlowRepairService.Report first = repair.apply(user, ALL);
        assertThat(first.dryRun()).isFalse();

        List<SipMandateRule> learned = rules.findByUserIdOrderByUpdatedAtDesc(user.getId());
        assertThat(learned).singleElement().satisfies(r -> {
            assertThat(r.getStatus()).isEqualTo(LearningStatus.ACTIVE);
            assertThat(r.getBankLast4()).isEqualTo("2548");
            assertThat(r.getMandateKey()).isEqualTo("0633|2408");
            assertThat(r.getPayeeKey()).isEqualTo("hdfcmutualfund");
            assertThat(r.getAmount()).isEqualByComparingTo("5000");
            assertThat(r.getFolioTail()).isEqualTo("6883");
            assertThat(r.getSchemeName()).isEqualTo(FLEXI);
            assertThat(r.getEvidenceCount()).isEqualTo(2);
            assertThat(r.getEvidenceNote()).contains("2 fund-house alerts matched 2 debits").contains("15 Oct 2026").contains("22 Oct 2026");
        });

        List<EmailReviewItem> waiting = items.findByUserIdAndStatusOrderByCreatedAtDesc(user.getId(), ReviewStatus.PENDING);
        assertThat(waiting).singleElement().satisfies(i -> {
            assertThat(i.getGmailMessageId()).startsWith(SipMandateService.GAP_MESSAGE_PREFIX);
            assertThat(i.getReviewReason()).contains("HDFC MF SIP — scheme unverified").contains("3 debits");
        });
        assertThat(gaps.findByUserIdOrderByLastSeenDesc(user.getId())).singleElement().satisfies(g -> {
            assertThat(g.getReasonCode()).isEqualTo("SIP_SCHEME_UNVERIFIED");
            assertThat(g.getOpenCount()).isEqualTo(3);
            assertThat(g.getStatus()).isEqualTo(ParserGap.Status.OPEN);
        });
        for (String id : List.of("extra-a", "extra-b", "extra-c")) {
            EmailFinancialEvent e = events.findByUserIdAndGmailMessageIdOrderByIdAsc(user.getId(), id).get(0);
            assertThat(e.getState()).isEqualTo(EventState.RESOLVED);
            assertThat(e.getReason()).contains("HDFC MF SIP — scheme unverified").contains("cash invested and in transit");
        }
        EmailFinancialEvent alert15 = events.findByUserIdAndGmailMessageIdOrderByIdAsc(user.getId(), "cams-15oct").get(0);
        assertThat(alert15.getState()).isEqualTo(EventState.IMPORTED);
        assertThat(alert15.getReason()).startsWith(SipMandateService.MATCHED_ALERT_PREFIX);

        long txnsAfterFirst = txns.count();
        MfFlowRepairService.Report second = repair.apply(user, ALL);
        assertThat(second.toBook()).isZero();
        assertThat(txns.count()).isEqualTo(txnsAfterFirst);
        assertThat(rules.findByUserIdOrderByUpdatedAtDesc(user.getId())).hasSize(1);
        assertThat(items.findByUserIdAndStatusOrderByCreatedAtDesc(user.getId(), ReviewStatus.PENDING)).hasSize(1);
        assertThat(gaps.findByUserIdOrderByLastSeenDesc(user.getId())).hasSize(1);
    }

    // --- item 3: no double counting ----------------------------------------------------------------------------------------------

    @Test
    @DisplayName("nothing dated on or before the 14 Oct summary adds units, the 2 Dec ₹40,000 purchase is not a Thursday debit, and the 6 Nov request leaves no residue")
    void noDoubleCountAndNoResidue() {
        ReflectionTestUtils.setField(repair, "allowApply", true);
        repair.apply(user, ALL);

        List<Transaction> ledger = txns.findByHoldingIdOrderByTransactionDateAscIdAsc(flexi.getId());
        assertThat(ledger.stream().filter(t -> t.getType() == Transaction.TransactionType.BUY && t.getNotes() != null && t.getNotes().contains("SIP debit")))
            .hasSize(8).allSatisfy(t -> assertThat(t.getTransactionDate()).isAfter(LocalDate.parse("2026-10-14")));
        assertThat(ledger.stream().filter(t -> t.getType() == Transaction.TransactionType.BUY && t.getTransactionDate().equals(LocalDate.parse("2026-12-02"))))
            .as("the user's own ₹40,000 purchase of 2 Dec stays one purchase").hasSize(1);

        Transaction sale = ledger.stream().filter(t -> t.getType() == Transaction.TransactionType.SELL).findFirst().orElseThrow();
        assertThat(sale.getTransactionDate()).isEqualTo(LocalDate.parse("2026-11-06"));
        BigDecimal heldOn6Nov = new BigDecimal("133.0810").add(sipUnits("2026-10-15")).add(sipUnits("2026-10-22")).add(sipUnits("2026-10-29")).add(sipUnits("2026-11-05"));
        assertThat(sale.getQuantity()).as("every unit held on 6 Nov, SIP units included").isEqualByComparingTo(heldOn6Nov);
        assertThat(sale.getNotes()).contains("as the request asked for all units");
        assertThat(sale.getQuantity().multiply(sale.getPrice())).isCloseTo(new BigDecimal("328797.46"), org.assertj.core.data.Offset.offset(new BigDecimal("0.05")));

        BigDecimal after = sipUnits("2026-11-12").add(sipUnits("2026-11-19")).add(sipUnits("2026-11-26")).add(sipUnits("2026-12-03")).add(new BigDecimal("16.4889"));
        assertThat(holdings.findById(flexi.getId()).orElseThrow().getQuantity()).as("only what was bought after the 6 Nov redemption is left").isEqualByComparingTo(after);
    }

    @Test
    @DisplayName("the dry run prints the MF total without the weekly debits and with them booked to Flexi Cap Direct")
    void bothTotals() {
        MfFlowRepairService.Report report = repair.dryRun(user, ALL);
        System.out.println("MANDATE-TOTALS before=" + report.mfValueBefore() + " afterWithoutWeeklyDebits=" + report.mfValueAfterWithoutSips()
            + " afterWithWeeklyDebitsBookedToFlexiCapDirect=" + report.mfValueAfter() + " unverifiedInTransit=" + report.unverifiedAmount()
            + " booked=" + sips(report, "BOOK").size() + " attributedOnly=" + report.attributedOnly() + " unverified=" + report.unverifiedDebits());
        assertThat(report.mfValueAfterWithoutSips()).isNotNull();
        assertThat(report.mfValueAfter()).isGreaterThan(report.mfValueAfterWithoutSips());
        MfFlowRepairService.FundTotals flexiTotals = report.funds().stream().filter(f -> f.symbol().equals(flexi.getSymbol())).findFirst().orElseThrow();
        assertThat(flexiTotals.unitsBefore()).isEqualByComparingTo("149.5699");
    }

    // --- the window, ambiguity, revocation and later evidence --------------------------------------------------------------------

    @Test
    @DisplayName("an alert is matched only on the debit's day or up to three days after: T+3 verifies, T+4 does not")
    void alertWindow() {
        alert("late-26nov", "2026-11-30", "5000.00", FLEXI);
        alert("ok-3dec", "2026-12-06", "5000.00", FLEXI);
        SipMandateService.Analysis a = mandates.plan(user.getId());
        assertThat(kindOn(a, "2026-11-26", "5000.00")).isEqualTo(SipMandateService.Kind.INFERRED);
        assertThat(kindOn(a, "2026-12-03", "5000.00")).isEqualTo(SipMandateService.Kind.VERIFIED);
        assertThat(kindOn(a, "2026-10-15", "5000.00")).isEqualTo(SipMandateService.Kind.VERIFIED);
    }

    @Test
    @DisplayName("alerts for two different schemes on one debit's days are ambiguous: the debit is left unverified, not guessed from the rule")
    void ambiguousAlertsAttributeNothing() {
        alert("both-a", "2026-11-19", "5000.00", FLEXI);
        alert("both-b", "2026-11-20", "5000.00", MID_CAP);
        SipMandateService.Analysis a = mandates.plan(user.getId());
        assertThat(kindOn(a, "2026-11-19", "5000.00")).isEqualTo(SipMandateService.Kind.UNVERIFIED);
        assertThat(a.findings()).anyMatch(f -> f.contains("2 different schemes"));
    }

    @Test
    @DisplayName("a mandate whose alerts name two schemes teaches no rule at all")
    void conflictingAlertsTeachNoRule() {
        alert("mid-5nov", "2026-11-05", "5000.00", MID_CAP);
        alert("mid-12nov", "2026-11-12", "5000.00", MID_CAP);
        SipMandateService.Analysis a = mandates.plan(user.getId());
        assertThat(a.rules()).isEmpty();
        assertThat(a.findings()).anyMatch(f -> f.contains("name more than one scheme"));
        assertThat(kindOn(a, "2026-11-26", "5000.00")).isEqualTo(SipMandateService.Kind.UNVERIFIED);
    }

    @Test
    @DisplayName("forgetting the rule takes back only the debits it inferred; the debits their own alerts verified stay")
    void revokingTheRuleRemovesTheInferredPurchases() {
        ReflectionTestUtils.setField(repair, "allowApply", true);
        repair.apply(user, ALL);
        SipMandateRule rule = rules.findByUserIdOrderByUpdatedAtDesc(user.getId()).get(0);
        String marker = "[mandate rule #" + rule.getId() + "]";
        assertThat(txns.findByHoldingIdOrderByTransactionDateAscIdAsc(flexi.getId()).stream().filter(t -> t.getNotes() != null && t.getNotes().contains(marker)))
            .hasSize(6);

        assertThat(mandates.setStatus(user.getId(), rule.getId(), LearningStatus.REVOKED)).isTrue();

        List<Transaction> ledger = txns.findByHoldingIdOrderByTransactionDateAscIdAsc(flexi.getId());
        assertThat(ledger.stream().filter(t -> t.getNotes() != null && t.getNotes().contains(marker))).isEmpty();
        assertThat(ledger.stream().filter(t -> t.getNotes() != null && t.getNotes().contains("[sip alert match]"))).hasSize(2);
        EmailFinancialEvent inferred = events.findByUserIdAndGmailMessageIdOrderByIdAsc(user.getId(), "thu-2026-11-12").get(0);
        assertThat(inferred.getReason()).contains("attribution was withdrawn");

        MfFlowRepairService.Report after = repair.dryRun(user, ALL);
        assertThat(sips(after, "BOOK")).as("a forgotten rule is not applied again").isEmpty();
        assertThat(rules.findByUserIdOrderByUpdatedAtDesc(user.getId())).singleElement()
            .satisfies(r -> assertThat(r.getStatus()).isEqualTo(LearningStatus.REVOKED));
    }

    @Test
    @DisplayName("when alerts for the unverified debits arrive, they are attributed and the one gap and item close by themselves")
    void theGapClosesWhenTheSchemeIsNamed() {
        ReflectionTestUtils.setField(repair, "allowApply", true);
        repair.apply(user, ALL);
        assertThat(items.findByUserIdAndStatusOrderByCreatedAtDesc(user.getId(), ReviewStatus.PENDING)).hasSize(1);

        alert("late-1oct-a", "2026-10-01", "5000.00", FLEXI);
        alert("late-1oct-b", "2026-10-02", "5000.00", FLEXI);
        alert("late-1oct-c", "2026-10-04", "5000.00", FLEXI);
        alert("late-1oct-d", "2026-10-02", "15000.00", FLEXI);
        MfFlowRepairService.Report next = repair.apply(user, ALL);

        assertThat(next.unverifiedDebits()).isZero();
        assertThat(items.findByUserIdAndStatusOrderByCreatedAtDesc(user.getId(), ReviewStatus.PENDING)).isEmpty();
        assertThat(items.findByUserIdOrderByCreatedAtDesc(user.getId()).stream()
            .filter(i -> i.getGmailMessageId().startsWith(SipMandateService.GAP_MESSAGE_PREFIX)))
            .singleElement().satisfies(i -> assertThat(i.getResolutionNote()).startsWith("Auto-ignored"));
        assertThat(gaps.findByUserIdOrderByLastSeenDesc(user.getId())).singleElement()
            .satisfies(g -> assertThat(g.getStatus()).isEqualTo(ParserGap.Status.RESOLVED));
        assertThat(events.findByUserIdAndGmailMessageIdOrderByIdAsc(user.getId(), "extra-c").get(0).getState()).isEqualTo(EventState.IMPORTED);
    }

    // --- items 5 and 6: redemptions -----------------------------------------------------------------------------------------------

    @Test
    @DisplayName("the three 9 Dec 'All Free Units' requests stay awaiting proceeds: nothing is booked, sized or invented for them")
    void requestsWithoutProceedsStayOpen() {
        ReflectionTestUtils.setField(repair, "allowApply", true);
        long sellsBefore = txns.findByHoldingIdOrderByTransactionDateAscIdAsc(flexi.getId()).stream().filter(t -> t.getType() == Transaction.TransactionType.SELL).count();
        MfFlowRepairService.Report report = repair.apply(user, ALL);
        List<MfFlowRepairService.Action> waiting = report.actions().stream().filter(a -> a.kind().equals("REDEMPTION_REQUEST")).toList();
        assertThat(waiting).hasSize(3).allSatisfy(a -> {
            assertThat(a.status()).isEqualTo("AWAITING_PROCEEDS");
            assertThat(a.date()).isEqualTo(LocalDate.parse("2026-12-09"));
            assertThat(a.units()).isNull();
            assertThat(a.amount()).isNull();
            assertThat(a.note()).startsWith("All units of this scheme");
        });
        assertThat(waiting).extracting(MfFlowRepairService.Action::fund).anyMatch(f -> f.contains("Small Cap")).anyMatch(f -> f.contains("Mid Cap"))
            .anyMatch(f -> f.contains("Banking"));
        assertThat(txns.findByHoldingIdOrderByTransactionDateAscIdAsc(flexi.getId()).stream().filter(t -> t.getType() == Transaction.TransactionType.SELL).count())
            .isEqualTo(sellsBefore + 1);
        assertThat(report.actions().stream().filter(a -> a.eventId() != null && a.kind().equals("REDEMPTION_REQUEST") && a.date().equals(LocalDate.parse("2026-11-06"))))
            .as("the 6 Nov request was settled by the credit").isEmpty();
    }

    @Test
    @DisplayName("a family member's Axis accounts are never attributed, booked or counted: not as a mandate debit, a redemption credit, or a misread debit")
    void excludedAccountsAreUntouchable() {
        ReflectionTestUtils.setField(repair, "allowApply", true);
        List<Long> axisIds = events.findByUserIdAndStatementProviderIn(user.getId(), List.of("axis.bank.in", "AXIS_BANK")).stream().map(EmailFinancialEvent::getId).toList();
        assertThat(axisIds).hasSize(5);

        MfFlowRepairService.Report report = repair.apply(user, ALL);

        assertThat(report.actions().stream().filter(a -> a.eventId() != null && axisIds.contains(a.eventId()))
            .filter(a -> a.kind().equals("REDEMPTION"))).hasSize(2).allSatisfy(a -> {
                assertThat(a.status()).isEqualTo("NOT_BOOKED");
                assertThat(a.note()).satisfiesAnyOf(n -> assertThat(n).contains("excluded"), n -> assertThat(n).contains("debit"));
            });
        assertThat(report.actions().stream().filter(a -> a.eventId() != null && axisIds.contains(a.eventId()) && a.kind().equals("SIP_DEBIT")))
            .as("no Axis debit is a SIP row at all").isEmpty();
        assertThat(txns.findByHoldingIdOrderByTransactionDateAscIdAsc(flexi.getId()).stream().filter(t -> t.getType() == Transaction.TransactionType.SELL))
            .as("only the user's own 6 Nov redemption was sold").hasSize(1);
        for (Long id : axisIds) {
            EmailFinancialEvent e = events.findById(id).orElseThrow();
            assertThat(e.getState()).isIn(EventState.RESOLVED, EventState.REQUIRES_REVIEW);
            assertThat(e.getReason()).doesNotContain("attributed").doesNotContain(SipMandateService.UNVERIFIED_MARK);
        }
        assertThat(items.findByUserIdAndStatusOrderByCreatedAtDesc(user.getId(), ReviewStatus.PENDING)).hasSize(1);
    }

    @Test
    @DisplayName("the normal importer path books only recent attributed debits, files the gap, and never touches redemptions or needs allow-apply")
    void normalPathBooksOnlyRecentDebits() {
        repair.bookRecentMandateDebits(user, LocalDate.parse("2026-11-25"));

        List<Transaction> ledger = txns.findByHoldingIdOrderByTransactionDateAscIdAsc(flexi.getId());
        assertThat(ledger.stream().filter(t -> t.getNotes() != null && t.getNotes().contains("SIP debit")).map(Transaction::getTransactionDate))
            .containsExactlyInAnyOrder(LocalDate.parse("2026-11-26"), LocalDate.parse("2026-12-03"));
        assertThat(ledger.stream().filter(t -> t.getType() == Transaction.TransactionType.SELL)).as("redemptions wait for the explicit repair").isEmpty();
        assertThat(rules.findByUserIdOrderByUpdatedAtDesc(user.getId())).hasSize(1);
        assertThat(items.findByUserIdAndStatusOrderByCreatedAtDesc(user.getId(), ReviewStatus.PENDING)).hasSize(1);
        assertThat(events.findByUserIdAndGmailMessageIdOrderByIdAsc(user.getId(), "thu-2026-11-12").get(0).getState())
            .as("an older debit is left for the explicit repair").isEqualTo(EventState.RESOLVED);
    }

    @Test
    @DisplayName("the remembered-decisions list shows the mandate with its evidence, and forgetting it through the learning loop takes back what it inferred")
    void learningLoopListsAndRevokesTheMandate() {
        ReflectionTestUtils.setField(repair, "allowApply", true);
        repair.apply(user, ALL);

        var view = learningController.rules(user).stream().filter(r -> r.type().equals("MANDATE")).toList();
        assertThat(view).singleElement().satisfies(r -> {
            assertThat(r.summary()).contains("bank account ending 2548").contains(FLEXI).contains("folio ending 6883").contains("2 fund-house alerts");
            assertThat(r.appliesNow()).isTrue();
        });
        Long id = view.get(0).id();
        assertThat(learningController.forget(user, "mandate", id).getStatusCode().value()).isEqualTo(204);
        assertThat(rules.findById(id).orElseThrow().getStatus()).isEqualTo(LearningStatus.REVOKED);
        assertThat(txns.findByHoldingIdOrderByTransactionDateAscIdAsc(flexi.getId()).stream()
            .filter(t -> t.getNotes() != null && t.getNotes().contains("[mandate rule #" + id + "]"))).isEmpty();
        assertThat(learningController.restore(user, "MANDATE", id).getStatusCode().value()).isEqualTo(204);
        assertThat(rules.findById(id).orElseThrow().applies()).isTrue();
    }

    private static SipMandateService.Kind kindOn(SipMandateService.Analysis a, String date, String amount) {
        return a.attributions().stream().filter(x -> x.debit().getEventDate().equals(LocalDate.parse(date))
            && x.debit().getAmount().compareTo(new BigDecimal(amount)) == 0).findFirst().orElseThrow().kind();
    }
}
