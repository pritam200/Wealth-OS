package com.marketai.gmail.service;

import com.marketai.ai.review.entity.EmailReviewItem;
import com.marketai.ai.review.entity.ReviewStatus;
import com.marketai.ai.review.repository.EmailReviewItemRepository;
import com.marketai.auth.entity.User;
import com.marketai.auth.repository.UserRepository;
import com.marketai.common.ledger.Provenance;
import com.marketai.gmail.entity.ExcludedSender;
import com.marketai.gmail.holder.HolderRole;
import com.marketai.gmail.holder.LockedStatementHolderService;
import com.marketai.gmail.holder.StatementHolderDetector;
import com.marketai.gmail.ledger.EmailFinancialEvent;
import com.marketai.gmail.ledger.EmailFinancialEventRepository;
import com.marketai.gmail.ledger.EventState;
import com.marketai.gmail.parser.ParsedEmail;
import com.marketai.gmail.repository.ExcludedSenderRepository;
import com.marketai.income.entity.Income;
import com.marketai.income.entity.IncomeSource;
import com.marketai.income.repository.IncomeRepository;
import com.marketai.mf.service.ConfirmedFolios;
import com.marketai.portfolio.dto.AddHoldingRequest;
import com.marketai.portfolio.entity.Holding;
import com.marketai.portfolio.entity.Portfolio;
import com.marketai.portfolio.entity.Transaction;
import com.marketai.portfolio.repository.HoldingRepository;
import com.marketai.portfolio.repository.PortfolioRepository;
import com.marketai.portfolio.repository.TransactionRepository;
import com.marketai.portfolio.service.PortfolioService;
import com.marketai.redemption.repository.MfRedemptionRepository;
import com.marketai.tax.lot.InvestmentLot;
import com.marketai.tax.lot.InvestmentLotRepository;
import com.marketai.tax.lot.LotConsumptionRepository;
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
import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest
@ActiveProfiles("test")
@Transactional
class OwnFolioReversalApplyTest {

    @Autowired private UserRepository users;
    @Autowired private PortfolioRepository portfolios;
    @Autowired private HoldingRepository holdings;
    @Autowired private TransactionRepository txns;
    @Autowired private InvestmentLotRepository lotRepo;
    @Autowired private LotConsumptionRepository consumptionRepo;
    @Autowired private MfRedemptionRepository redemptionRepo;
    @Autowired private EmailFinancialEventRepository events;
    @Autowired private IncomeRepository incomes;
    @Autowired private PortfolioService portfolioService;
    @Autowired private OwnFolioReversalPlanner planner;
    @Autowired private ConfirmedFolios confirmedFolios;
    @Autowired private ExcludedAccounts excludedAccounts;
    @Autowired private ExcludedSenderRepository excludedSenderRepo;
    @Autowired private LockedStatementHolderService statementHolders;
    @Autowired private ReviewReevaluationStartup startup;
    @Autowired private ReviewReevaluationService reevaluation;
    @Autowired private EmailReviewItemRepository reviewItems;
    @Autowired private ParsedEmailImporter importer;
    @Autowired private EmailLLMParserService llmParser;

    private User user;
    private Portfolio portfolio;
    private Holding ownBfsi;
    private Holding focused4720;
    private Income creditIncome1;
    private Income creditIncome2;
    private EmailFinancialEvent mfEvent1;
    private EmailFinancialEvent mfEvent2;
    private EmailFinancialEvent bankCredit1;
    private EmailFinancialEvent bankCredit2;

    @BeforeEach
    void setup() {
        user = users.save(User.builder()
            .email("rev4720-" + System.nanoTime() + "@test.local")
            .password("h").name("Arjun Kumar Rao").build());
        portfolio = portfolios.save(Portfolio.builder().user(user).name("Mutual Funds").build());

        // User's own folio ...5953 SBI B&FS holding (real lot: 1793.9010 units @ ₹43.4807)
        AddHoldingRequest own = new AddHoldingRequest();
        own.setSymbol("SBIBANKINGFINANCIALSERVICESFUN.MF");
        own.setName("SBI Banking & Financial Services Fund - Regular Plan - Growth");
        own.setFolio("23655953/0");
        own.setQuantity(new BigDecimal("1793.9010"));
        own.setPrice(new BigDecimal("43.4807"));
        own.setTransactionDate(LocalDate.of(2026, 10, 14));
        own.setCharges(BigDecimal.ZERO);
        own.setProvenance(Provenance.manual());
        ownBfsi = portfolioService.addHolding(portfolio.getId(), user.getId(), own);

        // Simulate legacy bug state BEFORE our folio-scoping fix:
        // folio 4720's assumed opening + sale were previously written directly onto ownBfsi (#89),
        // causing FIFO to consume 110.65 units of ownBfsi's ...5953 lot!
        txns.save(Transaction.builder()
            .holding(ownBfsi)
            .type(Transaction.TransactionType.BUY)
            .quantity(new BigDecimal("110.6500"))
            .price(new BigDecimal("46.2952"))
            .charges(BigDecimal.ZERO)
            .transactionDate(LocalDate.of(2026, 11, 16))
            .acquisitionDateUnknown(true)
            .notes("Assumed opening position (buy date unknown): folio ending 4720 was not in the imported statements.")
            .provenance(Provenance.builder().sourceEmailId("msg-4720-bfsi").extractionMethod(Provenance.EMAIL_LLM).build())
            .build());
        portfolioService.recomputeHoldingLedger(ownBfsi.getId());
        portfolioService.sellHolding(portfolio.getId(), ownBfsi.getId(), user.getId(),
            new BigDecimal("110.6500"), new BigDecimal("46.2952"), LocalDate.of(2026, 11, 17),
            Provenance.builder().sourceEmailId("msg-4720-bfsi").extractionMethod(Provenance.EMAIL_LLM).build(),
            BigDecimal.ZERO);

        // Folio 4720's SBI Focused holding (opened and fully sold, so reversal leaves it empty)
        Long focusedId = portfolioService.addAssumedFolioOpening(
            portfolio.getId(), user.getId(), "SBIFOCUSEDFUNDDIRECTPLANGROWTH.MF",
            "SBI Focused Fund - Direct Plan - Growth", "INF200K01RJ1", "XXXXX4720",
            new BigDecimal("73.3070"), new BigDecimal("467.9665"), LocalDate.of(2026, 11, 16),
            Provenance.builder().sourceEmailId("msg-4720-focused").extractionMethod(Provenance.EMAIL_LLM).build());
        focused4720 = holdings.findById(focusedId).orElseThrow();
        portfolioService.sellHolding(portfolio.getId(), focusedId, user.getId(),
            new BigDecimal("73.3070"), new BigDecimal("467.9665"), LocalDate.of(2026, 11, 17),
            Provenance.builder().sourceEmailId("msg-4720-focused").extractionMethod(Provenance.EMAIL_LLM).build(),
            BigDecimal.ZERO);

        mfEvent1 = events.save(EmailFinancialEvent.builder().userId(user.getId())
            .gmailMessageId("msg-4720-bfsi").eventKey("msg-4720-bfsi:0").itemIndex(0)
            .sourceKind("BODY").eventType("MF/REDEMPTION").state(EventState.IMPORTED)
            .eventDate(LocalDate.of(2026, 11, 17)).merchant("SBI Mutual Fund")
            .instrument("SBI Banking & Financial Services Fund").account("XXXXX4720")
            .reason("Booked against assumed opening").extractionMethod("EMAIL_LLM").build());
        mfEvent2 = events.save(EmailFinancialEvent.builder().userId(user.getId())
            .gmailMessageId("msg-4720-focused").eventKey("msg-4720-focused:0").itemIndex(0)
            .sourceKind("BODY").eventType("MF/REDEMPTION").state(EventState.IMPORTED)
            .eventDate(LocalDate.of(2026, 11, 17)).merchant("SBI Mutual Fund")
            .instrument("SBI Focused Fund").account("XXXXX4720")
            .reason("Booked against assumed opening").extractionMethod("EMAIL_LLM").build());

        // Two family-account credits on Axis XX3054 that were previously booked as income
        bankCredit1 = events.save(EmailFinancialEvent.builder().userId(user.getId())
            .gmailMessageId("msg-axis-3054-1").eventKey("msg-axis-3054-1:0").itemIndex(0)
            .sourceKind("BODY").eventType("BANK/CREDIT").state(EventState.IMPORTED)
            .eventDate(LocalDate.of(2026, 11, 19)).amount(new BigDecimal("34304.88"))
            .merchant("SBI MUTUAL FUND").account("Axis Bank XX3054")
            .evidence("Credit ₹34304.88 to Axis Bank XX3054").reason("Imported as income")
            .extractionMethod("EMAIL_LLM").build());
        bankCredit2 = events.save(EmailFinancialEvent.builder().userId(user.getId())
            .gmailMessageId("msg-axis-3054-2").eventKey("msg-axis-3054-2:0").itemIndex(0)
            .sourceKind("BODY").eventType("BANK/CREDIT").state(EventState.IMPORTED)
            .eventDate(LocalDate.of(2026, 11, 19)).amount(new BigDecimal("5122.51"))
            .merchant("SBI MUTUAL FUND").account("Axis Bank XX3054")
            .evidence("Credit ₹5122.51 to Axis Bank XX3054").reason("Imported as income")
            .extractionMethod("EMAIL_LLM").build());

        creditIncome1 = incomes.save(Income.builder().userId(user.getId())
            .description("SBI MUTUAL FUND").amount(new BigDecimal("34304.88"))
            .source(IncomeSource.OTHER).incomeDate(LocalDate.of(2026, 11, 19))
            .sourceEmailId("msg-axis-3054-1").build());
        creditIncome2 = incomes.save(Income.builder().userId(user.getId())
            .description("SBI MUTUAL FUND").amount(new BigDecimal("5122.51"))
            .source(IncomeSource.OTHER).incomeDate(LocalDate.of(2026, 11, 19))
            .sourceEmailId("msg-axis-3054-2").build());
    }

    @AfterEach
    void restoreDefaults() {
        ReflectionTestUtils.setField(planner, "allowApply", false);
        ReflectionTestUtils.setField(planner, "autoApply", true);
        ReflectionTestUtils.setField(planner, "confirmedFolios", confirmedFolios);
        ReflectionTestUtils.setField(excludedAccounts, "confirmedFolios", confirmedFolios);
    }

    @Test
    @DisplayName("refuses to apply when allow-apply guard is off, and writes nothing")
    void refusesWhenGuardOff() {
        ReflectionTestUtils.setField(planner, "allowApply", false);
        ReflectionTestUtils.setField(planner, "confirmedFolios", new ConfirmedFolios(""));

        long txnsBefore = txns.count();
        assertThatThrownBy(() -> planner.apply(user.getId(), "4720"))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("app.mf.repair.allow-apply=true");
        assertThat(txns.count()).isEqualTo(txnsBefore);
        assertThat(incomes.findById(creditIncome1.getId())).isPresent();
    }

    @Test
    @DisplayName("refuses to apply while folio 4720 is still configured in app.mf.own-folio-suffixes")
    void refusesWhileFolioStillConfigured() {
        ReflectionTestUtils.setField(planner, "allowApply", true);
        ReflectionTestUtils.setField(planner, "confirmedFolios", new ConfirmedFolios("4720"));

        assertThatThrownBy(() -> planner.apply(user.getId(), "4720"))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("app.mf.own-folio-suffixes");
        assertThat(incomes.findById(creditIncome1.getId())).isPresent();
    }

    @Test
    @DisplayName("when guard is on and folio 4720 is removed, reverses openings/sales/lots/redemptions, restores ...5953 lot, reclassifies credits out of income, and is idempotent")
    void appliesReversalCleanlyAndIdempotently() {
        ReflectionTestUtils.setField(planner, "allowApply", true);
        ReflectionTestUtils.setField(planner, "confirmedFolios", new ConfirmedFolios(""));

        OwnFolioReversalPlanner.Plan applied = planner.apply(user.getId(), "4720");
        assertThat(applied.dryRun()).isFalse();
        assertThat(applied.assumedOpenings()).hasSize(2);
        assertThat(applied.sales()).hasSize(2);
        assertThat(applied.redemptions()).hasSize(2);

        // User's own ...5953 SBI B&FS holding has ONLY its original 1793.9010 units @ ₹43.4807 restored!
        Holding restoredBfsi = holdings.findById(ownBfsi.getId()).orElseThrow();
        assertThat(restoredBfsi.getQuantity()).isEqualByComparingTo("1793.9010");
        assertThat(restoredBfsi.getAverageCost()).isEqualByComparingTo("43.4807");
        List<InvestmentLot> bfsiLots = lotRepo.findByHoldingIdOrderByPurchaseDateAscIdAsc(ownBfsi.getId());
        assertThat(bfsiLots).singleElement().satisfies(l -> {
            assertThat(l.getRemainingUnits()).isEqualByComparingTo("1793.9010");
            assertThat(l.getCostPerUnit()).isEqualByComparingTo("43.4807");
        });
        assertThat(consumptionRepo.findByHoldingIdOrderBySoldOnAscIdAsc(ownBfsi.getId())).isEmpty();
        assertThat(applied.realizedGainReversed()).isEqualByComparingTo("-311.42");

        // Folio 4720's SBI Focused holding is left empty with 0 transactions & 0 redemptions.
        assertThat(holdings.findById(focused4720.getId()).orElseThrow().getQuantity()).isEqualByComparingTo("0");
        assertThat(redemptionRepo.findByUserIdOrderByRedemptionDateDesc(user.getId())).isEmpty();

        // Both family-account credits (₹34,304.88 & ₹5,122.51) reclassified out of income.
        assertThat(incomes.findById(creditIncome1.getId())).isEmpty();
        assertThat(incomes.findById(creditIncome2.getId())).isEmpty();
        assertThat(events.findById(mfEvent1.getId()).orElseThrow().getReason()).contains("Reversed");
        assertThat(events.findById(mfEvent2.getId()).orElseThrow().getReason()).contains("Reversed");
        assertThat(events.findById(bankCredit1.getId()).orElseThrow().getReason()).contains("Reclassified out of income");
        assertThat(events.findById(bankCredit2.getId()).orElseThrow().getReason()).contains("Reclassified out of income");

        // Second apply is strictly idempotent (no-op).
        OwnFolioReversalPlanner.Plan second = planner.apply(user.getId(), "4720");
        assertThat(second.dryRun()).isFalse();
        assertThat(second.assumedOpenings()).isEmpty();
        assertThat(second.sales()).isEmpty();
        assertThat(holdings.findById(ownBfsi.getId()).orElseThrow().getQuantity()).isEqualByComparingTo("1793.9010");
    }

    @Test
    @DisplayName("folio-scoped assumed openings never attach to a different folio's holding")
    void assumedOpeningNeverCrossesFolios() {
        Long openedId = portfolioService.addAssumedFolioOpening(
            portfolio.getId(), user.getId(), ownBfsi.getSymbol(), ownBfsi.getName(), null, "XXXXX9999",
            new BigDecimal("50.0000"), new BigDecimal("46.0000"), LocalDate.of(2026, 11, 20), Provenance.manual());

        assertThat(openedId).isNotEqualTo(ownBfsi.getId());
        Holding isolated = holdings.findById(openedId).orElseThrow();
        assertThat(isolated.getSymbol()).endsWith("_F9999.MF");
        assertThat(isolated.getFolio()).isEqualTo("XXXXX9999");
        assertThat(isolated.getQuantity()).isEqualByComparingTo("50.0000");
    }

    @Test
    @DisplayName("default config excludes 4720 from own-folio-suffixes, treats 4720 as family, and runs one-time idempotent startup reversal under auto-apply without allow-apply")
    void startupAutoReversesDisowned4720OnceAndMatchesDryRun() {
        assertThat(confirmedFolios.matches("4720")).isFalse();
        assertThat(confirmedFolios.matches("25404720", "SBI Focused Fund")).isFalse();
        assertThat(excludedAccounts.familyFolioSuffixes()).contains("4720");

        OwnFolioReversalPlanner.Plan dryRun = planner.dryRun(user.getId(), "4720");
        assertThat(dryRun.assumedOpenings()).hasSize(2);
        assertThat(dryRun.realizedGainReversed()).isEqualByComparingTo("-311.42");
        assertThat(dryRun.incomeReclassified()).isEqualByComparingTo("-39427.39");

        // General allow-apply stays OFF; dedicated auto-apply (default true) handles disowned folio 4720.
        ReflectionTestUtils.setField(planner, "allowApply", false);
        startup.runStartupPass();

        Holding restoredBfsi = holdings.findById(ownBfsi.getId()).orElseThrow();
        assertThat(restoredBfsi.getQuantity()).isEqualByComparingTo("1793.9010");
        assertThat(restoredBfsi.getAverageCost()).isEqualByComparingTo("43.4807");
        assertThat(lotRepo.findByHoldingIdOrderByPurchaseDateAscIdAsc(ownBfsi.getId()))
            .singleElement().satisfies(l -> assertThat(l.getRemainingUnits()).isEqualByComparingTo("1793.9010"));
        assertThat(holdings.findById(focused4720.getId()).orElseThrow().getQuantity()).isEqualByComparingTo("0");
        assertThat(redemptionRepo.findByUserIdOrderByRedemptionDateDesc(user.getId())).isEmpty();
        assertThat(incomes.findById(creditIncome1.getId())).isEmpty();
        assertThat(incomes.findById(creditIncome2.getId())).isEmpty();

        // Second startup pass is a strict no-op (DB idempotency: 0 assumed openings left).
        long txnsAfterFirst = txns.count();
        startup.runStartupPass();
        assertThat(txns.count()).isEqualTo(txnsAfterFirst);
        assertThat(planner.dryRun(user.getId(), "4720").assumedOpenings()).isEmpty();
    }

    @Test
    @DisplayName("auto-apply=false suppresses startup reversal, and house-scoped own-folio-suffixes (4720:SBI) also blocks both apply and applyDisowned")
    void autoApplyOffAndHouseScopedOwnFolioGuard() {
        ReflectionTestUtils.setField(planner, "autoApply", false);
        long txnsBefore = txns.count();
        startup.runStartupPass();
        assertThat(txns.count()).isEqualTo(txnsBefore);
        assertThat(incomes.findById(creditIncome1.getId())).isPresent();

        // Re-enable auto-apply, but configure 4720:SBI as own folio -> must refuse reversal.
        ReflectionTestUtils.setField(planner, "autoApply", true);
        ConfirmedFolios sbi4720 = new ConfirmedFolios("4720:SBI");
        ReflectionTestUtils.setField(planner, "confirmedFolios", sbi4720);
        ReflectionTestUtils.setField(excludedAccounts, "confirmedFolios", sbi4720);
        assertThat(excludedAccounts.familyFolioSuffixes()).doesNotContain("4720");

        OwnFolioReversalPlanner.Plan skipped = planner.applyDisowned(user.getId(), "4720");
        assertThat(skipped.assumedOpenings()).isEmpty();
        assertThat(txns.count()).isEqualTo(txnsBefore);

        ReflectionTestUtils.setField(planner, "allowApply", true);
        assertThatThrownBy(() -> planner.apply(user.getId(), "4720"))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("app.mf.own-folio-suffixes");
    }

    @Test
    @DisplayName("folio 4720 is treated as family by holder detection, importer, and re-evaluation — never recreated or reopened")
    void folio4720TreatedAsFamilyEverywhere() {
        StatementHolderDetector.Profile profile = statementHolders.profile(user.getId());
        assertThat(profile.familyTails()).contains("4720");
        StatementHolderDetector.Detection det = StatementHolderDetector.detect(
            new StatementHolderDetector.Input("enq_sbimf@camsonline.com",
                "Folio 25404720 - Processing of Redemption in SBI Mutual Fund",
                null, "Dear Investor,\nFolio No: XXXXX4720 redemption of 73.307 units."), profile);
        assertThat(det.role()).isEqualTo(HolderRole.FAMILY);

        // Importer refuses a folio 4720 redemption (never creates an assumed opening or books a sale).
        ParsedEmail pe = ParsedEmail.builder()
            .type(ParsedEmail.Type.MF_REDEEM)
            .fundName("SBI Focused Fund - Direct Plan - Growth")
            .folio("XXXXX4720")
            .units(new BigDecimal("73.307"))
            .nav(new BigDecimal("467.9665"))
            .tradeDate(LocalDate.of(2026, 11, 17))
            .build();
        assertThatThrownBy(() -> importer.importParsedEmail(user.getId(), user, pe, "msg-4720-new", null))
            .isInstanceOf(ImportRejectedException.class)
            .hasMessageContaining("4720")
            .hasMessageContaining("family");

        // Re-evaluation closes a pending/missing-history 4720 review item and never reopens a rejected one.
        EmailReviewItem pending4720 = reviewItems.save(EmailReviewItem.builder()
            .userId(user.getId()).gmailMessageId("msg-4720-pending").itemIndex(0)
            .sender("SBI Mutual Fund <enq_sbimf@camsonline.com>")
            .subject("Folio 25404720 - Processing of Redemption")
            .proposedType("MF_REDEEM").status(ReviewStatus.PENDING)
            .reviewReason("Redemption of 73.307 units of 'SBI Focused Fund' has no matching holding — import the purchase history first.")
            .extractedFields("{\"folio_number\":\"XXXXX4720\",\"scheme_name\":\"SBI Focused Fund\"}")
            .createdAt(LocalDateTime.now().minusDays(10))
            .build());
        EmailReviewItem rejected4720 = reviewItems.save(EmailReviewItem.builder()
            .userId(user.getId()).gmailMessageId("msg-4720-closed").itemIndex(0)
            .sender("SBI Mutual Fund <enq_sbimf@camsonline.com>")
            .subject("Folio 25404720 - Processing of Redemption")
            .proposedType("MF_REDEEM").status(ReviewStatus.REJECTED)
            .resolutionNote(ReviewReevaluationService.NOT_YOUR_HOLDING + " — no position")
            .extractedFields("{\"folio_number\":\"XXXXX4720\",\"scheme_name\":\"SBI Focused Fund\"}")
            .build());

        reevaluation.run(user);

        assertThat(reviewItems.findById(pending4720.getId()).orElseThrow().getStatus()).isEqualTo(ReviewStatus.REJECTED);
        assertThat(reviewItems.findById(pending4720.getId()).orElseThrow().getResolutionNote()).containsIgnoringCase("family");
        assertThat(reviewItems.findById(rejected4720.getId()).orElseThrow().getStatus()).isEqualTo(ReviewStatus.REJECTED);
    }

    @Test
    @DisplayName("family HDFC Regular SIP alerts (excluded sender, family accounts XX3054/XX6248, or family addressee) are excluded; user's own Regular alert is not blocked by scheme name")
    void familyRegularPlanAlertsExcludedByHolderOrAccountNeverBySchemeName() {
        excludedSenderRepo.save(ExcludedSender.builder()
            .userId(user.getId()).pattern("alerts@axis.bank.in").label("family account").build());
        events.save(EmailFinancialEvent.builder().userId(user.getId())
            .gmailMessageId("msg-axis-seed-3054").eventKey("msg-axis-seed-3054:0").itemIndex(0)
            .sourceKind("BODY").eventType("BANK/DEBIT").state(EventState.RESOLVED)
            .eventDate(LocalDate.of(2026, 11, 4)).amount(new BigDecimal("3200.00"))
            .merchant("HDFC MID CAP F").account("Axis Bank XX3054").statementProvider("axis.bank.in")
            .evidence("A/c no. XX3054 has been debited with INR 3200.00").extractionMethod("EMAIL_LLM").build());
        events.save(EmailFinancialEvent.builder().userId(user.getId())
            .gmailMessageId("msg-axis-seed-6248").eventKey("msg-axis-seed-6248:0").itemIndex(0)
            .sourceKind("BODY").eventType("BANK/DEBIT").state(EventState.RESOLVED)
            .eventDate(LocalDate.of(2026, 11, 9)).amount(new BigDecimal("500.00"))
            .merchant("HDFC Small Ca").account("Axis Bank XX6248").statementProvider("axis.bank.in")
            .evidence("A/c no. XX6248 has been debited with INR 500.00").extractionMethod("EMAIL_LLM").build());

        // 1. Axis Bank SIP due reminder (excluded sender alerts@axis.bank.in) -> skipped before extraction.
        var axisReminder = llmParser.process(user.getId(), user,
            "Axis Bank Alerts <alerts@axis.bank.in>", "Reminder! Your Mutual Fund SIP is due",
            "Dear Customer,\nYour SIP of INR 3200 in HDFC MID CAP FUND - REGULAR PLAN - GROWTH is due on 04-12-2026.",
            "msg-dec-axis-3200", null);
        assertThat(axisReminder.getOutcome()).isEqualTo(EmailLLMParserService.Outcome.NOT_FINANCIAL);
        assertThat(axisReminder.getImported()).isZero();

        // 2. Family account XX6248 debit (even if sender weren't excluded) -> blocked by importer's family guard & re-evaluation.
        ParsedEmail motherSipDebit = ParsedEmail.builder()
            .type(ParsedEmail.Type.MF_SIP)
            .fundName("HDFC Small Cap Fund - Regular Plan - Growth")
            .amount(new BigDecimal("500.00"))
            .nav(new BigDecimal("100.00"))
            .units(new BigDecimal("5.0000"))
            .paymentMethod("Axis Bank XX6248")
            .tradeDate(LocalDate.of(2026, 12, 8))
            .build();
        assertThat(importer.familyMemberReason(user.getId(), motherSipDebit,
            "Dear Meera Rao,\nYour A/c no. XX6248 has been debited with INR 500.00 for HDFC Small Cap Fund - Regular Plan - Growth."))
            .isPresent().get().asString().containsIgnoringCase("family");

        EmailReviewItem queuedMotherDebit = reviewItems.save(EmailReviewItem.builder()
            .userId(user.getId()).gmailMessageId("msg-dec-6248-q").itemIndex(0)
            .sender("HDFC Mutual Fund <enq_H@camsonline.com>")
            .subject("SIP debit confirmation")
            .proposedType("MF_SIP").status(ReviewStatus.PENDING)
            .reviewReason("Missing NAV")
            .evidence("Your A/c no. XX6248 has been debited with INR 500.00 by HDFC Small Ca")
            .extractedFields("{\"account\":\"Axis Bank XX6248\",\"scheme_name\":\"HDFC Small Cap Fund - Regular Plan - Growth\"}")
            .build());
        reevaluation.run(user);
        assertThat(reviewItems.findById(queuedMotherDebit.getId()).orElseThrow().getStatus()).isEqualTo(ReviewStatus.REJECTED);
        assertThat(reviewItems.findById(queuedMotherDebit.getId()).orElseThrow().getResolutionNote()).containsIgnoringCase("family");

        // 3. Family addressee from a non-excluded RTA sender (enq_H@camsonline.com) -> excluded by holder name.
        var fatherCamsAlert = llmParser.process(user.getId(), user,
            "HDFC Mutual Fund <enq_H@camsonline.com>", "Purchase confirmation",
            "Dear Ravi Kumar Rao,\nPurchase of INR 3200 in HDFC Mid Cap Fund - Regular Plan - Growth processed.",
            "msg-dec-father-cams", null);
        assertThat(fatherCamsAlert.getOutcome()).isEqualTo(EmailLLMParserService.Outcome.NOT_FINANCIAL);
        assertThat(fatherCamsAlert.getDetail()).containsIgnoringCase("family");

        // 4. Genuine user-owned alert for the EXACT SAME Regular scheme name (own name / own folio, not family account) -> NOT blocked!
        ParsedEmail ownRegularPurchase = ParsedEmail.builder()
            .type(ParsedEmail.Type.MF_SIP)
            .fundName("HDFC Mid Cap Fund - Regular Plan - Growth")
            .folio("99887766")
            .amount(new BigDecimal("3200.00"))
            .paymentMethod("HDFC Bank XX2548")
            .tradeDate(LocalDate.of(2026, 12, 4))
            .build();
        assertThat(importer.familyMemberReason(user.getId(), ownRegularPurchase,
            "Dear Arjun Kumar Rao,\nFolio No: 99887766\nPurchase of INR 3200 in HDFC Mid Cap Fund - Regular Plan - Growth.")).isEmpty();
        assertThat(statementHolders.familyHolderReason(user.getId(),
            "HDFC Mutual Fund <enq_H@camsonline.com>",
            "Purchase confirmation",
            null,
            "Dear Arjun Kumar Rao,\nFolio No: 99887766\nPurchase of INR 3200 in HDFC Mid Cap Fund - Regular Plan - Growth.",
            "99887766",
            "HDFC Bank XX2548")).isEmpty();
    }
}
