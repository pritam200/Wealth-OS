package com.marketai.regression;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.marketai.ai.dto.AiRequest;
import com.marketai.ai.dto.AiResponse;
import com.marketai.ai.llm.LlmCompletion;
import com.marketai.ai.llm.LlmService;
import com.marketai.ai.llm.LlmUnavailableException;
import com.marketai.ai.repository.AiHistoryRepository;
import com.marketai.ai.service.AiService;
import com.marketai.analyst.dto.AnalystAssessment;
import com.marketai.analyst.service.AnalystService;
import com.marketai.auth.entity.User;
import com.marketai.auth.repository.UserRepository;
import com.marketai.card.dto.CardDtos;
import com.marketai.card.service.CardService;
import com.marketai.cas.CasImportService;
import com.marketai.common.exception.ResourceNotFoundException;
import com.marketai.common.jobs.JobHealthRecorder;
import com.marketai.common.jobs.ScheduledJobHealthRepository;
import com.marketai.common.ledger.Provenance;
import com.marketai.dataplatform.domain.BasisType;
import com.marketai.dataplatform.domain.CanonicalTransaction;
import com.marketai.dataplatform.domain.FinancialAccount;
import com.marketai.dataplatform.domain.HoldingSnapshot;
import com.marketai.dataplatform.domain.IssueType;
import com.marketai.dataplatform.domain.TransactionType;
import com.marketai.dataplatform.domain.TxnStatus;
import com.marketai.dataplatform.repo.CanonicalTransactionRepository;
import com.marketai.dataplatform.repo.FinancialAccountRepository;
import com.marketai.dataplatform.repo.HoldingSnapshotRepository;
import com.marketai.dataplatform.repo.LedgerIssueRepository;
import com.marketai.dataplatform.service.EmailSignalRecorder;
import com.marketai.dataplatform.service.IngestionPipeline;
import com.marketai.gmail.dto.GmailSyncResult;
import com.marketai.gmail.entity.GmailToken;
import com.marketai.gmail.entity.ProcessedEmail;
import com.marketai.gmail.parser.ContractNoteParsers;
import com.marketai.gmail.parser.DepositoryMovementParser;
import com.marketai.gmail.parser.ParsedEmail;
import com.marketai.gmail.repository.GmailTokenRepository;
import com.marketai.gmail.repository.ProcessedEmailRepository;
import com.marketai.gmail.service.EmailLLMParserService;
import com.marketai.gmail.service.GmailClientService;
import com.marketai.gmail.service.GmailIncrementalSyncService;
import com.marketai.gmail.service.GmailSyncService;
import com.marketai.income.dto.IncomeRequest;
import com.marketai.income.service.IncomeService;
import com.marketai.market.dto.MarketOverviewDto;
import com.marketai.market.entity.PriceHistory;
import com.marketai.market.repository.PriceHistoryRepository;
import com.marketai.market.service.MarketDataService;
import com.marketai.mf.dto.MfPerformanceMetrics;
import com.marketai.mf.entity.MfNavHistory;
import com.marketai.mf.service.MfPerformanceService;
import com.marketai.portfolio.dto.AddHoldingRequest;
import com.marketai.portfolio.dto.PortfolioSummaryDto;
import com.marketai.portfolio.entity.Holding;
import com.marketai.portfolio.entity.Portfolio;
import com.marketai.portfolio.entity.Transaction;
import com.marketai.portfolio.repository.HoldingRepository;
import com.marketai.portfolio.repository.PortfolioRepository;
import com.marketai.portfolio.repository.TransactionRepository;
import com.marketai.portfolio.service.PortfolioService;
import com.marketai.portfolio.util.PortfolioRiskCalculator;
import com.marketai.reconciliation.check.CorporateActionAnomalyCheck;
import com.marketai.reconciliation.repository.DataBackupRepository;
import com.marketai.reconciliation.service.BrokerHoldingsStatement;
import com.marketai.reconciliation.service.BrokerStatementDiffService;
import com.marketai.reconciliation.service.BrokerStatementResetService;
import com.marketai.reconciliation.service.ReconciliationIssueService;
import com.marketai.recommendation.dto.MfRecommendationRequest;
import com.marketai.recommendation.service.RecommendationEngine;
import com.marketai.redemption.entity.MfRedemption;
import com.marketai.redemption.repository.MfRedemptionRepository;
import com.marketai.redemption.service.RedemptionService;
import com.marketai.research.model.Evidence;
import com.marketai.research.model.Fact;
import com.marketai.research.service.NumberGuard;
import com.marketai.research.service.ResearchOrchestrator;
import com.marketai.scheduled.dto.RecurringInvestmentRequest;
import com.marketai.scheduled.dto.RecurringInvestmentResponse;
import com.marketai.scheduled.entity.RecurringInvestment;
import com.marketai.scheduled.entity.SipInstallment;
import com.marketai.scheduled.repository.SipInstallmentRepository;
import com.marketai.scheduled.repository.SipMandateRepository;
import com.marketai.scheduled.repository.SipScheduleRepository;
import com.marketai.scheduled.service.RecurringInvestmentService;
import com.marketai.sync.entity.SyncJob;
import com.marketai.sync.entity.SyncJobStatus;
import com.marketai.sync.entity.SyncJobType;
import com.marketai.sync.entity.SyncTrigger;
import com.marketai.sync.repository.SyncJobRepository;
import com.marketai.sync.service.SyncJobService;
import com.marketai.sync.worker.SyncJobRunner;
import com.marketai.tax.dto.CapitalGainsExportRow;
import com.marketai.tax.dto.TaxResponse;
import com.marketai.tax.lot.FifoLedger;
import com.marketai.tax.lot.InvestmentLot;
import com.marketai.tax.lot.InvestmentLotRepository;
import com.marketai.tax.lot.LotConsumptionRepository;
import com.marketai.tax.service.TaxService;
import com.marketai.technical.service.TechnicalIndicatorService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpStatus;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * End-to-end 25-scenario Wealth OS regression harness spanning Equities, Mutual Funds,
 * Taxation, Corporate Actions, Demat/Broker Sync, Credit Card Rewards, Security & Grounded AI.
 */
@SpringBootTest
@ActiveProfiles("test")
@Transactional
class WealthOs25ScenarioRegressionTest {

    @Autowired private UserRepository userRepo;
    @Autowired private PortfolioRepository portfolioRepo;
    @Autowired private HoldingRepository holdingRepo;
    @Autowired private TransactionRepository txnRepo;
    @Autowired private PortfolioService portfolioService;
    @Autowired private PriceHistoryRepository priceHistoryRepo;
    @Autowired private IncomeService incomeService;
    @Autowired private InvestmentLotRepository lotRepo;
    @Autowired private LotConsumptionRepository lotConsumptionRepo;
    @Autowired private MfRedemptionRepository redemptionRepo;
    @Autowired private TaxService taxService;
    @Autowired private CorporateActionAnomalyCheck anomalyCheck;
    @Autowired private RecurringInvestmentService recurringService;
    @Autowired private SipMandateRepository mandateRepo;
    @Autowired private SipScheduleRepository scheduleRepo;
    @Autowired private SipInstallmentRepository installmentRepo;
    @Autowired private SyncJobService syncJobService;
    @Autowired private SyncJobRepository syncJobRepo;
    @Autowired private BrokerStatementResetService brokerResetService;
    @Autowired private DataBackupRepository backupRepo;
    @Autowired private IngestionPipeline ingestionPipeline;
    @Autowired private CanonicalTransactionRepository canonicalTxnRepo;
    @Autowired private HoldingSnapshotRepository snapshotRepo;
    @Autowired private LedgerIssueRepository ledgerIssueRepo;
    @Autowired private FinancialAccountRepository financialAccountRepo;
    @Autowired private EmailSignalRecorder emailSignalRecorder;
    @Autowired private EmailLLMParserService emailParserService;
    @Autowired private CardService cardService;
    @Autowired private ObjectMapper mapper;

    private User newUser(String tag) {
        return userRepo.save(User.builder()
            .email("reg-" + tag + "-" + System.nanoTime() + "@wealth.test")
            .password("hash")
            .name("Regression " + tag)
            .build());
    }

    private AddHoldingRequest buyReq(String symbol, String name, String qty, String price, LocalDate date, String charges) {
        AddHoldingRequest r = new AddHoldingRequest();
        r.setSymbol(symbol);
        r.setName(name);
        r.setQuantity(new BigDecimal(qty));
        r.setPrice(new BigDecimal(price));
        r.setTransactionDate(date);
        r.setCharges(new BigDecimal(charges));
        return r;
    }

    @Test
    @DisplayName("01. Multi-lot equity BUY + partial FIFO SELL splits STCG and LTCG accurately")
    void s01_multiLotEquityBuyAndPartialFifoSellSplitsStcgLtcg() {
        User u = newUser("s01");
        Portfolio p = portfolioRepo.save(Portfolio.builder().user(u).name("Core Equity").build());

        Holding h = portfolioService.addHolding(p.getId(), u.getId(),
            buyReq("RELIANCE.NS", "Reliance", "100", "100", LocalDate.of(2024, 1, 10), "0"));
        portfolioService.addHolding(p.getId(), u.getId(),
            buyReq("RELIANCE.NS", "Reliance", "100", "150", LocalDate.of(2026, 3, 1), "0"));

        portfolioService.sellHolding(p.getId(), h.getId(), u.getId(),
            new BigDecimal("150"), new BigDecimal("220"), LocalDate.of(2026, 7, 15));

        Holding after = holdingRepo.findById(h.getId()).orElseThrow();
        assertThat(after.getQuantity()).isEqualByComparingTo("50");

        var eq = portfolioService.realisedEquity(u.getId(), LocalDate.of(2026, 4, 1), LocalDate.of(2027, 3, 31));
        assertThat(eq.longTerm()).isEqualByComparingTo("12000"); // 100 * (220 - 100)
        assertThat(eq.shortTerm()).isEqualByComparingTo("3500"); // 50 * (220 - 150)
    }

    @Test
    @DisplayName("02. Pre-2018 grandfathering applies s.112A FMV floor/cap correctly")
    void s02_pre2018GrandfatheringStepsCostBasisToJan31Fmv() {
        FifoLedger.Result r = FifoLedger.replay(List.of(
            FifoLedger.Trade.buy("old-lot", LocalDate.of(2017, 6, 1),
                new BigDecimal("10"), new BigDecimal("50"), new BigDecimal("120")),
            new FifoLedger.Trade("sell-lot", LocalDate.of(2026, 6, 1), false,
                new BigDecimal("10"), new BigDecimal("200"))));
        assertThat(r.longTermGain(null, null)).isEqualByComparingTo("800");
    }

    @Test
    @DisplayName("03. Stock 1:5 split scales quantity/cost/price and invalidates stale cached price date")
    void s03_stockSplitRescalesPositionAndMarksCachedPriceStale() {
        User u = newUser("s03");
        Portfolio p = portfolioRepo.save(Portfolio.builder().user(u).name("Equities").build());
        Holding h = portfolioService.addHolding(p.getId(), u.getId(),
            buyReq("TATAELXSI.NS", "Tata Elxsi", "10", "5000", LocalDate.of(2025, 1, 10), "0"));
        h.applyPrice(new BigDecimal("6000"), LocalDate.now().minusDays(1));
        holdingRepo.save(h);

        portfolioService.recordSplit(p.getId(), "TATAELXSI.NS", BigDecimal.ONE, BigDecimal.valueOf(5),
            LocalDate.of(2026, 2, 1), Provenance.manual());

        Holding res = holdingRepo.findById(h.getId()).orElseThrow();
        assertThat(res.getQuantity()).isEqualByComparingTo("50");
        assertThat(res.getAverageCost()).isEqualByComparingTo("1000");
        assertThat(res.getCurrentPrice()).isEqualByComparingTo("1200");
        assertThat(res.getPriceAsOf()).isNull();
        assertThat(res.getValuationBasis()).isEqualTo(Holding.ValuationBasis.STALE);
    }

    @Test
    @DisplayName("04. 1:1 bonus issue doubles units, halves cost, preserves buyDate for LTCG")
    void s04_bonusIssueHalvesCostAndPreservesHoldingPeriod() {
        User u = newUser("s04");
        Portfolio p = portfolioRepo.save(Portfolio.builder().user(u).name("Equities").build());
        LocalDate origDate = LocalDate.of(2024, 1, 15);
        Holding h = portfolioService.addHolding(p.getId(), u.getId(),
            buyReq("WIPRO.NS", "Wipro", "20", "300", origDate, "0"));
        h.applyPrice(new BigDecimal("600"), LocalDate.now().minusDays(1));
        holdingRepo.save(h);

        portfolioService.recordBonus(p.getId(), "WIPRO.NS", BigDecimal.ONE, BigDecimal.ONE, null,
            LocalDate.of(2026, 3, 1), Provenance.manual());

        Holding after = holdingRepo.findById(h.getId()).orElseThrow();
        assertThat(after.getQuantity()).isEqualByComparingTo("40");
        assertThat(after.getAverageCost()).isEqualByComparingTo("150");
        assertThat(after.getPriceAsOf()).isNull();

        portfolioService.sellHolding(p.getId(), h.getId(), u.getId(),
            new BigDecimal("40"), new BigDecimal("250"), LocalDate.of(2026, 5, 1));
        var eq = portfolioService.realisedEquity(u.getId(), LocalDate.of(2026, 4, 1), LocalDate.of(2027, 3, 31));
        // Indian IT Act s.55(2)(aa): original 20 shares (cost 300) -> LTCG -1,000; 20 zero-cost bonus shares (allotted 2026-03-01) -> STCG +5,000
        assertThat(eq.longTerm()).isEqualByComparingTo("-1000");
        assertThat(eq.shortTerm()).isEqualByComparingTo("5000");
    }

    @Test
    @DisplayName("05. Demerger s.49(2C)/(2D) splits cost and preserves parent purchase date")
    void s05_demergerApportionsCostAndPreservesParentBuyDate() {
        User u = newUser("s05");
        Portfolio p = portfolioRepo.save(Portfolio.builder().user(u).name("Equities").build());
        LocalDate origBuy = LocalDate.of(2021, 5, 10);
        portfolioService.addHolding(p.getId(), u.getId(),
            buyReq("ITC.NS", "ITC", "100", "200", origBuy, "0"));

        var res = portfolioService.recordDemerger(p.getId(), "ITC.NS", "ITCHOTELS.NS",
            BigDecimal.TEN, BigDecimal.ONE, new BigDecimal("0.15"), LocalDate.of(2026, 1, 6), Provenance.manual());
        assertThat(res.booked()).isTrue();

        Holding parent = holdingRepo.findByPortfolioIdAndSymbol(p.getId(), "ITC.NS").orElseThrow();
        Holding child = holdingRepo.findByPortfolioIdAndSymbol(p.getId(), "ITCHOTELS.NS").orElseThrow();
        assertThat(parent.getAverageCost()).isEqualByComparingTo("170");
        assertThat(child.getQuantity()).isEqualByComparingTo("10");
        assertThat(child.getAverageCost()).isEqualByComparingTo("300");
        assertThat(child.getBuyDate()).isEqualTo(origBuy);
    }

    @Test
    @DisplayName("06. Tax-neutral inter-demat holding transfer preserves FIFO lots and creates zero taxable gains")
    void s06_interDematTransferPreservesLotsWithoutTaxableDisposal() {
        User u = newUser("s06");
        Portfolio src = portfolioRepo.save(Portfolio.builder().user(u).name("Zerodha").build());
        Portfolio dst = portfolioRepo.save(Portfolio.builder().user(u).name("Kotak").build());

        AddHoldingRequest b1 = buyReq("INFY.NS", "Infosys", "10", "1400", LocalDate.of(2023, 1, 10), "0");
        b1.setIsin("INE009A01021");
        Holding hSrc = portfolioService.addHolding(src.getId(), u.getId(), b1);
        portfolioService.addHolding(src.getId(), u.getId(),
            buyReq("INFY.NS", "Infosys", "10", "1800", LocalDate.of(2025, 4, 15), "0"));

        Holding hDst = portfolioService.transferHolding(src.getId(), dst.getId(), hSrc.getId(), u.getId(),
            new BigDecimal("12"), LocalDate.of(2026, 6, 1), Provenance.manual());

        assertThat(holdingRepo.findById(hSrc.getId()).orElseThrow().getQuantity()).isEqualByComparingTo("8");
        assertThat(hDst.getQuantity()).isEqualByComparingTo("12");
        assertThat(hDst.getAverageCost()).isEqualByComparingTo("1466.6667");
        assertThat(lotConsumptionRepo.findByHoldingIdOrderBySoldOnAscIdAsc(hSrc.getId())).isEmpty();
        assertThat(redemptionRepo.findByUserIdOrderByRedemptionDateDesc(u.getId())).isEmpty();
    }

    @Test
    @DisplayName("07. Contract note non-STT charges align across WAC, FIFO ledger, and XIRR")
    void s07_contractNoteChargesParityAcrossWacAndFifo() throws Exception {
        String note = String.join("\n",
            "CONTRACT NOTE CUM TAX INVOICE",
            "Trade Date : 13/10/2026",
            "Order No. Order Time Trade No. Trade Time Security / Contract Description Buy(B) / Sell(S) Quantity Gross Rate",
            "1000000001382 12:59:24 1200001842 12:59:24 NSE - M LARSEN & TOUBRO LTD. BUY 10 3600.0000 0.0000 3600.0000 0.0000 -36000.0000",
            "ISIN Security Name Buy Qty WAP Sell Qty WAP Net",
            "INE018A01030 LARSEN & TOUBRO LTD 10 3600.0000 0 3600.0000 36000.0000",
            "Brokerage : 20.00",
            "Exchange Transaction Charges : 1.19",
            "SEBI Turnover Fees : 0.04",
            "Stamp Duty : 5.40",
            "CGST (9%) : 1.91",
            "SGST (9%) : 1.91",
            "Securities Transaction Tax (STT) : 36.00");
        var parsed = ContractNoteParsers.parse("mstock.com", "Contract Note as on Oct 13 2026", note).orElseThrow();
        JsonNode txnNode = mapper.readTree(parsed.json()).get("transactions").get(0);
        assertThat(txnNode.get("charges_inr").decimalValue()).isEqualByComparingTo("30.45");

        User u = newUser("s07");
        Portfolio p = portfolioRepo.save(Portfolio.builder().user(u).name("Equities").build());
        Holding h = portfolioService.addHolding(p.getId(), u.getId(),
            buyReq("LT.NS", "L&T", "10", "3600", LocalDate.of(2025, 10, 13), "30.45"));
        assertThat(h.getAverageCost()).isEqualByComparingTo("3603.0450");

        var fifo = FifoLedger.replay(txnRepo.findByHoldingIdOrderByTransactionDateAscIdAsc(h.getId())
            .stream().map(FifoLedger.Trade::of).toList());
        assertThat(fifo.openLots().get(0).costPerUnit()).isEqualByComparingTo("3603.0450");
    }

    @Test
    @DisplayName("08. Equity dividend links directly to holdingId and surfaces in summary & TaxService")
    void s08_dividendLinkagePopulatesHoldingAndTaxSummary() {
        User u = newUser("s08");
        Portfolio p = portfolioRepo.save(Portfolio.builder().user(u).name("Core").build());
        Holding h = portfolioService.addHolding(p.getId(), u.getId(),
            buyReq("TCS.NS", "TCS", "10", "3500", LocalDate.of(2025, 1, 10), "0"));

        IncomeRequest div = new IncomeRequest();
        div.setDescription("TCS Dividend");
        div.setAmount(new BigDecimal("1250"));
        div.setSource("Dividend");
        div.setIncomeDate(LocalDate.of(2026, 7, 20));
        div.setHoldingId(h.getId());
        var saved = incomeService.add(u.getId(), div);
        assertThat(saved.getSymbol()).isEqualTo("TCS.NS");

        PortfolioSummaryDto summary = portfolioService.getCombinedSummary(u.getId());
        assertThat(summary.getHoldings().get(0).getDividendsReceived()).isEqualByComparingTo("1250");

        TaxResponse tax = taxService.summary(u.getId(), 2026);
        assertThat(tax.getDividendIncome()).isEqualByComparingTo("1250");
    }

    @Test
    @DisplayName("09. CorporateActionAnomalyCheck detects suspected split drop and transitions cleanly after split")
    void s09_corporateActionAnomalyDetectsAndResolvesSplitDrop() {
        User u = newUser("s09");
        Portfolio p = portfolioRepo.save(Portfolio.builder().user(u).name("Equities").build());
        portfolioService.addHolding(p.getId(), u.getId(),
            buyReq("BAJFINANCE.NS", "Bajaj Finance", "5", "7000", LocalDate.of(2025, 1, 10), "0"));

        LocalDate jumpDate = LocalDate.now().minusDays(10);
        priceHistoryRepo.save(PriceHistory.builder().symbol("BAJFINANCE.NS").date(jumpDate.minusDays(1))
            .close(new BigDecimal("7000")).adjClose(new BigDecimal("7000")).interval("1d").build());
        priceHistoryRepo.save(PriceHistory.builder().symbol("BAJFINANCE.NS").date(jumpDate)
            .close(new BigDecimal("700")).adjClose(new BigDecimal("700")).interval("1d").build());

        assertThat(anomalyCheck.run(u.getId()))
            .anyMatch(i -> "UNRECORDED_CORPORATE_ACTION_SUSPECTED".equals(i.getType()));

        portfolioService.recordSplit(p.getId(), "BAJFINANCE.NS", BigDecimal.ONE, BigDecimal.TEN,
            jumpDate, Provenance.manual());
        var after = anomalyCheck.run(u.getId());
        assertThat(after).noneMatch(i -> "UNRECORDED_CORPORATE_ACTION_SUSPECTED".equals(i.getType()));
        assertThat(after).anyMatch(i -> "CORPORATE_ACTION_PRICE_REFRESH_PENDING".equals(i.getType()));
    }

    @Test
    @DisplayName("10. MF persisted InvestmentLots drive mixed LTCG/STCG redemption & ClearTax/Quicko export")
    void s10_mfPersistedLotsDriveMixedRedemptionAndTaxExport() {
        User u = newUser("s10");
        Portfolio p = portfolioRepo.save(Portfolio.builder().user(u).name("MF").build());

        AddHoldingRequest r1 = buyReq("PPFAS.MF", "Parag Parikh Flexi Cap", "100", "50", LocalDate.of(2024, 1, 10), "0");
        r1.setStampDuty(new BigDecimal("2.50"));
        r1.setFolio("FOLIO-9911");
        r1.setIsin("INF879O01027");
        Holding h = portfolioService.addHolding(p.getId(), u.getId(), r1);

        AddHoldingRequest r2 = buyReq("PPFAS.MF", "Parag Parikh Flexi Cap", "100", "70", LocalDate.of(2026, 2, 10), "0");
        r2.setFolio("FOLIO-9911");
        r2.setIsin("INF879O01027");
        portfolioService.addHolding(p.getId(), u.getId(), r2);

        portfolioService.sellHolding(p.getId(), h.getId(), u.getId(),
            new BigDecimal("150"), new BigDecimal("80"), LocalDate.of(2026, 7, 15));

        List<InvestmentLot> lots = lotRepo.findByHoldingIdOrderByPurchaseDateAscIdAsc(h.getId());
        assertThat(lots.get(0).getRemainingUnits()).isEqualByComparingTo("0.0000");
        assertThat(lots.get(1).getRemainingUnits()).isEqualByComparingTo("50.0000");

        MfRedemption red = redemptionRepo.findByUserIdOrderByRedemptionDateDesc(u.getId()).get(0);
        assertThat(red.getGainType()).isEqualTo("MIXED");

        List<CapitalGainsExportRow> export = taxService.capitalGainsExport(u.getId(), 2026);
        assertThat(export).hasSize(2);
        assertThat(export.get(0).gainType()).isEqualTo("LTCG");
        assertThat(export.get(1).gainType()).isEqualTo("STCG");
    }

    @Test
    @DisplayName("11. MF SWITCH_OUT links with SWITCH_IN and closes cashRemaining without double-counting")
    void s11_mfSwitchOutPairsWithSwitchInCleanly() {
        MfRedemptionRepository redRepo = mock(MfRedemptionRepository.class);
        RedemptionService service = new RedemptionService(redRepo, portfolioRepo, holdingRepo, txnRepo, mock(TechnicalIndicatorService.class),
            mock(com.marketai.ledger.repository.CashAccountRepository.class),
            mock(com.marketai.redemption.repository.ReinvestmentFundingLinkRepository.class));

        LocalDate switchDate = LocalDate.of(2026, 6, 15);
        Holding src = Holding.builder().id(10L).symbol("OLD.MF").name("Old Fund")
            .quantity(new BigDecimal("100")).averageCost(new BigDecimal("100"))
            .buyDate(LocalDate.of(2024, 1, 10)).folio("F-1").isin("INF0001").build();

        List<MfRedemption> store = new ArrayList<>();
        when(redRepo.save(any())).thenAnswer(inv -> {
            MfRedemption r = inv.getArgument(0);
            if (r.getId() == null) r.setId(99L);
            store.clear();
            store.add(r);
            return r;
        });
        when(redRepo.findByUserIdAndStatusAndRedemptionType(1L, "ACTIVE", "SWITCH_OUT"))
            .thenAnswer(inv -> store.stream().filter(r -> "ACTIVE".equals(r.getStatus())).toList());

        MfRedemption out = service.recordRedemption(1L, src, new BigDecimal("100"), new BigDecimal("150"),
            new BigDecimal("10000"), switchDate, 501L, "SWITCH_OUT", "SWITCH-GRP-1", null);
        assertThat(out.getStatus()).isEqualTo("ACTIVE");

        service.linkSwitchIn(1L, "SWITCH-GRP-1", switchDate, new BigDecimal("15000.00"),
            "New Target Fund", "NEW.MF", 502L);
        assertThat(out.getStatus()).isEqualTo("COMPLETED");
        assertThat(out.getCashRemaining()).isEqualByComparingTo("0.00");
        assertThat(out.getTargetSymbol()).isEqualTo("NEW.MF");
    }

    @Test
    @DisplayName("12. MF recommendations evaluate per-lot exit load and never misclassify unknown-date lots as LTCG")
    void s12_mfRecommendationEnforcesExitLoadAndUnknownDateGuard() {
        RecommendationEngine engine = new RecommendationEngine(mock(AnalystService.class), mock(MarketDataService.class));
        LocalDate today = LocalDate.now();
        MfRecommendationRequest req = new MfRecommendationRequest();
        req.setSymbol("TEST.MF");
        req.setFundName("Test Flexi Cap");
        req.setBuyDate(today.minusYears(2));
        req.setQuantity(new BigDecimal("170"));
        req.setInvestedValue(new BigDecimal("17000"));
        req.setCurrentValue(new BigDecimal("25500"));
        req.setLots(List.of(
            new MfRecommendationRequest.LotSummary(today.minusYears(2), false, new BigDecimal("100"), new BigDecimal("100")),
            new MfRecommendationRequest.LotSummary(today.minusDays(90), false, new BigDecimal("50"), new BigDecimal("100")),
            new MfRecommendationRequest.LotSummary(null, true, new BigDecimal("20"), new BigDecimal("100"))
        ));
        org.springframework.test.util.ReflectionTestUtils.setField(engine, "fundTerms",
            (com.marketai.ports.FundTerms) (user, code, isin) -> new com.marketai.ports.FundTerms.Terms(code,
                "Equity Scheme - Flexi Cap Fund", new com.marketai.ports.FundTerms.ExitLoad(365, new BigDecimal("0.01")), null, "SID"));
        AnalystAssessment a = engine.recommendMf(req);
        assertThat(a.getTaxImpact()).contains("LTCG-eligible (100 units)");
        assertThat(a.getTaxImpact()).contains("STCG (50 units)");
        assertThat(a.getTaxImpact()).contains("20 units have unknown dates (never assumed LTCG)");
        assertThat(a.getRisks()).anyMatch(r -> r.contains("50 units are inside the exit-load period (1% if redeemed within 365 days)"));
    }

    @Test
    @DisplayName("13. Weekly and quarterly SIP mandates sync schedules and track executed/missed installments")
    void s13_weeklyAndQuarterlySipMandatesSyncInstallments() {
        User u = newUser("s13");
        Portfolio p = portfolioRepo.save(Portfolio.builder().user(u).name("MF").build());
        Holding h = holdingRepo.save(Holding.builder()
            .portfolio(p).symbol("WEEKLYFUND.MF").name("Weekly Fund")
            .quantity(new BigDecimal("20")).averageCost(new BigDecimal("100")).build());
        LocalDate start = LocalDate.now().minusWeeks(2);
        txnRepo.save(Transaction.builder().holding(h).type(Transaction.TransactionType.BUY)
            .quantity(new BigDecimal("10")).price(new BigDecimal("100")).transactionDate(start).build());

        RecurringInvestmentRequest req = new RecurringInvestmentRequest();
        req.setType("SIP");
        req.setFrequency("WEEKLY");
        req.setLabel("Weekly Flexi SIP");
        req.setLinkedSymbol("WEEKLYFUND.MF");
        req.setMandateRef("UMRN-HDFC-001");
        req.setAmount(new BigDecimal("1000"));
        req.setStartDate(start);

        RecurringInvestmentResponse resp = recurringService.add(u.getId(), req);
        assertThat(resp.getFrequency()).isEqualTo("WEEKLY");
        assertThat(resp.getCompletedCount()).isEqualTo(1);
        assertThat(mandateRepo.findByUserIdOrderByCreatedAtDesc(u.getId())).hasSize(1);
        var schedules = scheduleRepo.findByUserIdOrderByCreatedAtDesc(u.getId());
        assertThat(schedules).hasSize(1);
        assertThat(installmentRepo.findByScheduleIdOrderByDueDateAsc(schedules.get(0).getId()))
            .anyMatch(i -> i.getStatus() == SipInstallment.Status.EXECUTED)
            .anyMatch(i -> i.getStatus() == SipInstallment.Status.MISSED);

        RecurringInvestmentRequest qReq = new RecurringInvestmentRequest();
        qReq.setType("SIP");
        qReq.setFrequency("QUARTERLY");
        qReq.setLabel("Quarterly Flexi SIP");
        qReq.setLinkedSymbol("WEEKLYFUND.MF");
        qReq.setAmount(new BigDecimal("5000"));
        qReq.setStartDate(LocalDate.now().minusMonths(4));
        RecurringInvestmentResponse qResp = recurringService.add(u.getId(), qReq);
        assertThat(qResp.getFrequency()).isEqualTo("QUARTERLY");
        assertThat(qResp.getNextInstallmentDate()).isAfterOrEqualTo(LocalDate.now());
    }

    @Test
    @DisplayName("14. MF performance analytics computes Sharpe, Sortino, and rolling returns from NAV history")
    void s14_mfPerformanceComputesSharpeSortinoAndRollingReturns() {
        MfPerformanceService svc = new MfPerformanceService(null);
        LocalDate end = LocalDate.of(2026, 8, 31);
        LocalDate start = end.minusYears(4);
        List<MfNavHistory> series = new ArrayList<>();
        long days = ChronoUnit.DAYS.between(start, end);
        double nav = 100.0;
        for (long d = 0; d <= days; d++) {
            double shock = (d % 10 == 0) ? -0.008 : 0.00125;
            if (d > 0) nav = nav * (1.0 + shock);
            series.add(MfNavHistory.builder().schemeCode("119598").date(start.plusDays(d))
                .nav(BigDecimal.valueOf(nav)).build());
        }
        MfPerformanceMetrics m = svc.computeFrom("119598", series);
        assertThat(m.getReturn1Y()).isNotNull();
        assertThat(m.getReturn3YCagr()).isNotNull();
        assertThat(m.getSharpeRatio()).isNotNull();
        assertThat(m.getSortinoRatio()).isNotNull();
        assertThat(m.getRolling1YAvg()).isNotNull();
        assertThat(m.getRolling3YAvg()).isNotNull();
        assertThat(m.getRolling5YAvg()).isNull();
    }

    @Test
    @DisplayName("15. Portfolio risk calculator computes XIRR/Sharpe/Beta/Vol/MaxDD/DayChange and null when <20 bars")
    void s15_portfolioRiskCalculatorComputesFullMetricsAndNullWhenSparse() {
        User u = newUser("s15");
        Portfolio p = portfolioRepo.save(Portfolio.builder().user(u).name("Core").build());
        Holding h = portfolioService.addHolding(p.getId(), u.getId(),
            buyReq("TCS.NS", "TCS", "10", "3500", LocalDate.now().minusDays(90), "0"));

        LocalDate start = LocalDate.now().minusDays(50);
        BigDecimal stockPx = new BigDecimal("3500");
        BigDecimal niftyPx = new BigDecimal("22000");
        LocalDate latest = null;
        for (int i = 0; i <= 50; i++) {
            LocalDate d = start.plusDays(i);
            if (d.getDayOfWeek().getValue() > 5 || d.isAfter(LocalDate.now())) continue;
            double pct = (i % 2 == 0) ? 0.012 : -0.004;
            stockPx = stockPx.multiply(BigDecimal.valueOf(1.0 + pct)).setScale(2, RoundingMode.HALF_UP);
            niftyPx = niftyPx.multiply(BigDecimal.valueOf(1.0 + pct * 0.6)).setScale(2, RoundingMode.HALF_UP);
            priceHistoryRepo.save(PriceHistory.builder().symbol("TCS.NS").date(d).close(stockPx).adjClose(stockPx).interval("1d").build());
            priceHistoryRepo.save(PriceHistory.builder().symbol("^NSEI").date(d).close(niftyPx).adjClose(niftyPx).interval("1d").build());
            latest = d;
        }
        h.applyPrice(stockPx, latest);
        holdingRepo.save(h);

        PortfolioSummaryDto s = portfolioService.getCombinedSummary(u.getId());
        // Held 90 days: the headline is the simple return, and no annualised XIRR is shown.
        assertThat(s.getXirr()).isNull();
        assertThat(s.getReturnBasis()).isEqualTo("ABSOLUTE");
        assertThat(s.getReturnPercent()).isNotNull();
        assertThat(s.getRiskCoverage()).contains("1 stock");
        assertThat(s.getVolatility()).isNotNull().isPositive();
        assertThat(s.getSharpeRatio()).isNotNull();
        assertThat(s.getBeta()).isNotNull().isPositive();
        assertThat(s.getMaxDrawdown()).isNotNull();
        assertThat(s.getDayChange()).isNotNull();

        PortfolioRiskCalculator.Metrics sparse = PortfolioRiskCalculator.compute(
            List.of(h), Map.of(), Map.of(), Map.of(), List.of(),
            new BigDecimal("35000"), new BigDecimal("36000"));
        assertThat(sparse.volatility()).isNull();
        assertThat(sparse.sharpeRatio()).isNull();
    }

    @Test
    @DisplayName("16. Short-term capital loss offsets long-term capital gain in FY tax summary")
    void s16_shortTermLossOffsetsLongTermGainWithinFy() {
        User u = newUser("s16");
        Portfolio p = portfolioRepo.save(Portfolio.builder().user(u).name("Tax").build());

        // Long-term gain: +10,000
        Holding lt = portfolioService.addHolding(p.getId(), u.getId(),
            buyReq("INFY.NS", "Infosys", "10", "1000", LocalDate.of(2024, 1, 10), "0"));
        portfolioService.sellHolding(p.getId(), lt.getId(), u.getId(),
            new BigDecimal("10"), new BigDecimal("2000"), LocalDate.of(2026, 6, 1));

        // Short-term loss: -4,000
        Holding st = portfolioService.addHolding(p.getId(), u.getId(),
            buyReq("SBIN.NS", "SBI", "10", "900", LocalDate.of(2026, 2, 10), "0"));
        portfolioService.sellHolding(p.getId(), st.getId(), u.getId(),
            new BigDecimal("10"), new BigDecimal("500"), LocalDate.of(2026, 6, 15));

        TaxResponse res = taxService.summary(u.getId(), 2026);
        assertThat(res.getShortTermGains()).isEqualByComparingTo("0");
        assertThat(res.getLongTermGains()).isEqualByComparingTo("6000"); // 10,000 - 4,000 set-off
        assertThat(res.getCapitalGains()).isEqualByComparingTo("6000");
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    @DisplayName("17. Zero-drop Gmail retry queue backs off failed jobs and auto-schedules retry job")
    void s17_gmailRetryBackoffAndAutoScheduling() {
        User u = newUser("s17");
        SyncJob job = syncJobService.enqueue(u, SyncJobType.GMAIL_FULL_SYNC, SyncTrigger.MANUAL, "14d");
        assertThat(syncJobService.claim(job.getId(), "w-1")).isTrue();
        syncJobService.fail(job.getId(), "Transient 503");

        SyncJob afterFail = syncJobRepo.findById(job.getId()).orElseThrow();
        assertThat(afterFail.getStatus()).isEqualTo(SyncJobStatus.QUEUED);
        assertThat(afterFail.getNextRetryAt()).isAfter(LocalDateTime.now().plusSeconds(20));
        assertThat(syncJobService.nextQueued(10)).extracting(SyncJob::getId).doesNotContain(job.getId());

        SyncJobRepository jobRepo = mock(SyncJobRepository.class);
        SyncJobService jobSvc = mock(SyncJobService.class);
        GmailTokenRepository tokRepo = mock(GmailTokenRepository.class);
        GmailSyncService gmailSync = mock(GmailSyncService.class);
        ProcessedEmailRepository peRepo = mock(ProcessedEmailRepository.class);
        SyncJob runnerJob = SyncJob.builder().id(88L).user(u).type(SyncJobType.GMAIL_FULL_SYNC).parameters("14d").build();
        when(jobRepo.findById(88L)).thenReturn(Optional.of(runnerJob));
        when(tokRepo.findByUserId(u.getId())).thenReturn(Optional.of(GmailToken.builder().user(u).accessToken("tok").build()));
        when(gmailSync.syncForUser(u.getId(), "14d"))
            .thenReturn(GmailSyncResult.builder().imported(1).failed(1).build());
        when(peRepo.findRetryable(u.getId())).thenReturn(List.of(
            ProcessedEmail.builder().gmailMessageId("m-1").status("FAILED").retryCount(1)
                .nextRetryAt(LocalDateTime.now().plusMinutes(3)).build()));

        new SyncJobRunner(jobRepo, jobSvc, tokRepo, mock(GmailClientService.class), gmailSync,
            mock(GmailIncrementalSyncService.class), peRepo, mock(ReconciliationIssueService.class),
            new JobHealthRecorder(mock(ScheduledJobHealthRepository.class))).run(88L);

        verify(jobSvc).enqueueWithDelay(eq(u), eq(SyncJobType.GMAIL_RETRY_FAILED), eq(SyncTrigger.SCHEDULED),
            contains("Auto-retry"), argThat(d -> d.toMinutes() >= 2 && d.toMinutes() <= 4),
            eq(SyncJobRunner.MAX_AUTO_RETRIES));
    }

    @Test
    @DisplayName("18. NSDL & CDSL depository alerts are recognized and parsed while consolidated e-CAS is preserved")
    void s18_nsdlDematNoticeDetectedAndCasNotSuppressed() {
        User u = newUser("s18");
        assertThat(emailParserService.readsWithoutModel(u.getId(), u,
            "donotreply@nsdl.co.in", "NSDL Demat Account Transaction Alert", "NSDL Demat debit alert")).isTrue();
        assertThat(emailParserService.readsWithoutModel(u.getId(), u,
            "eCAS@nsdl.co.in", "NSDL e-CAS Consolidated Account Statement", "Consolidated Account Statement body")).isFalse();

        var parsed = DepositoryMovementParser.parse(
            "NSDL Demat Account ending with *87654321\n" +
            "1 | RELIANCE INDUSTRIES LTD | INE002A01018 | 10.000 | Credit | 15/10/2026 17:30:00");
        assertThat(parsed).isNotNull();
        assertThat(parsed.accountSuffix()).isEqualTo("4321");
        assertThat(parsed.movements().get(0).isin()).isEqualTo("INE002A01018");
    }

    @Test
    @DisplayName("19. Cross-source equity T/T+1 gross vs net dedup and MF 3dp vs 4dp redemption dedup")
    void s19_crossSourceEquityAndMfDedup() {
        User u = newUser("s19");
        Portfolio p = portfolioRepo.save(Portfolio.builder().user(u).name("Zerodha").build());
        Holding stock = holdingRepo.save(Holding.builder().portfolio(p).symbol("TCS.NS").name("TCS")
            .quantity(new BigDecimal("10")).averageCost(new BigDecimal("3500")).build());
        txnRepo.save(Transaction.builder().holding(stock).type(Transaction.TransactionType.BUY)
            .quantity(new BigDecimal("10")).price(new BigDecimal("3500.00")).charges(new BigDecimal("45.00"))
            .transactionDate(LocalDate.of(2026, 9, 10))
            .provenance(Provenance.builder().sourceEmailId("contract-note").sourceReference("TRD-1").build()).build());

        assertThat(portfolioService.isCrossSourceDuplicateTrade(p.getId(), "TCS.NS", false,
            LocalDate.of(2026, 9, 11), new BigDecimal("10"), new BigDecimal("3504.50"),
            BigDecimal.ZERO, null, "t1-summary")).isTrue();
        assertThat(portfolioService.isCrossSourceDuplicateTrade(p.getId(), "TCS.NS", false,
            LocalDate.of(2026, 9, 10), new BigDecimal("10"), new BigDecimal("3500.00"),
            BigDecimal.ZERO, "TRD-2", "other")).isFalse();

        Holding mf = holdingRepo.save(Holding.builder().portfolio(p).symbol("PPFC.MF").name("PPFC")
            .quantity(new BigDecimal("50")).averageCost(new BigDecimal("70")).build());
        txnRepo.save(Transaction.builder().holding(mf).type(Transaction.TransactionType.SELL)
            .quantity(new BigDecimal("12.3456")).price(new BigDecimal("82.15"))
            .transactionDate(LocalDate.of(2026, 9, 15)).build());

        assertThat(portfolioService.isDuplicateFundRedemption(p.getId(), "PPFC.MF",
            LocalDate.of(2026, 9, 16), new BigDecimal("12.346"), new BigDecimal("82.15"))).isTrue();
    }

    @Test
    @DisplayName("20. A saved broker statement leaves dated FIFO lots untouched and matches when the holding agrees")
    void s20_brokerStatementLeavesDatedLotsUntouched() {
        User u = newUser("s20");
        Portfolio p = portfolioRepo.save(Portfolio.builder().user(u).name("Zerodha").build());
        Holding infy = holdingRepo.save(Holding.builder().portfolio(p).symbol("INFY.NS").name("INFY")
            .quantity(new BigDecimal("20")).averageCost(new BigDecimal("1500.00")).broker("Zerodha").build());
        LocalDate origBuy = LocalDate.of(2024, 5, 10);
        txnRepo.save(Transaction.builder().holding(infy).type(Transaction.TransactionType.BUY)
            .quantity(new BigDecimal("20")).price(new BigDecimal("1500.00"))
            .transactionDate(origBuy).acquisitionDateUnknown(false).build());

        List<BrokerHoldingsStatement.Row> rows = List.of(
            new BrokerHoldingsStatement.Row("INFY", new BigDecimal("20"), new BigDecimal("1500.00"), new BigDecimal("1620.00")));
        LocalDate asOf = LocalDate.of(2026, 10, 15);
        assertThat(brokerResetService.preview(u.getId(), p.getId(), asOf, rows).getLines().get(0).getStatus())
            .isEqualTo(BrokerStatementDiffService.Status.MATCH);

        brokerResetService.apply(u.getId(), p.getId(), asOf, rows);
        List<Transaction> after = txnRepo.findByHoldingIdOrderByTransactionDateAscIdAsc(infy.getId());
        assertThat(after).hasSize(1);
        assertThat(after.get(0).getTransactionDate()).isEqualTo(origBuy);
        assertThat(after.get(0).isAcquisitionDateUnknown()).isFalse();
    }

    @Test
    @DisplayName("21. Unmasked folio preservation and CAS OPENING_BALANCE reconciliation prevent false mismatch")
    void s21_unmaskedFolioAndCasOpeningBalanceReconcileCleanly() {
        User uFolio = newUser("s21-folio");
        ParsedEmail pe = ParsedEmail.builder()
            .type(ParsedEmail.Type.MF_SIP)
            .fundName("HDFC Top 100 Fund")
            .units(new BigDecimal("10"))
            .nav(new BigDecimal("100"))
            .amount(new BigDecimal("1000"))
            .folio("123456789012")
            .tradeDate(LocalDate.of(2025, 1, 5))
            .build();
        assertThat(emailSignalRecorder.record(uFolio.getId(), pe, "msg-folio-1", "fp-folio-1")).isTrue();
        List<FinancialAccount> accts = financialAccountRepo.findAll().stream()
            .filter(a -> a.getOwnerUserId().equals(uFolio.getId())).toList();
        assertThat(accts).anyMatch(a -> a.getAccountKey().contains("123456789012"));

        User u = newUser("s21-cas");
        CasImportService casSvc = new CasImportService(ingestionPipeline, mapper);
        String cas = String.join("\n",
            "Consolidated Account Statement",
            "01-Jan-2021 To 31-Dec-2022",
            "HDFC Mutual Fund",
            "Folio No: 12345678 / 90   PAN: ABCDE1234F",
            "HDFCTOP-HDFC Top 100 Fund - Direct Plan - Growth (Advisor: DIRECT)  ISIN: INF179K01YZ4(Demat)  Registrar : CAMS",
            "Opening Unit Balance: 10.000",
            "15-Jun-2021  SIP Purchase - Instalment No 1   5,000.00  50.123  99.7500  60.123",
            "20-Jul-2022  Redemption   (2,000.00)  (20.000)  100.00  40.123",
            "Closing Unit Balance: 40.123   NAV on 31-Dec-2022: INR 120.50");
        casSvc.importEmailedText(u.getId(), cas, "My MF").orElseThrow();

        List<CanonicalTransaction> entries = canonicalTxnRepo.findByUserIdAndStatusIn(u.getId(), List.of(TxnStatus.CONFIRMED));
        assertThat(entries).anyMatch(e -> e.getTransactionType() == TransactionType.OPENING_BALANCE
            && e.isAcquisitionDateUnknown());
        List<HoldingSnapshot> calc = snapshotRepo.findAll().stream()
            .filter(s -> s.getUserId().equals(u.getId()) && s.getBasis() == BasisType.LEDGER_CALCULATED).toList();
        assertThat(calc).hasSize(1);
        assertThat(calc.get(0).getQuantity()).isEqualByComparingTo("40.123");
        assertThat(ledgerIssueRepo.findAll().stream()
            .filter(i -> i.getUserId().equals(u.getId()) && i.getType() == IssueType.HOLDING_MISMATCH && i.getStatus().open()))
            .isEmpty();
    }

    @Test
    @DisplayName("22. Credit card reward recommender ranks cards by net expected reward and respects category eligibility")
    void s22_creditCardRecommenderRanksBestRewardCard() {
        User u = newUser("s22");
        CardDtos.CardRequest c1 = new CardDtos.CardRequest();
        c1.setName("Diners Black");
        c1.setIssuer("HDFC");
        c1.setNetwork("DINERS");
        c1.setAnnualFee(new BigDecimal("10000"));
        c1.setPointValue(BigDecimal.ONE);
        c1.setRewardRates(Map.of("Dining", new BigDecimal("3.3"), "Other", new BigDecimal("3.3")));
        cardService.add(u.getId(), c1);

        CardDtos.CardRequest c2 = new CardDtos.CardRequest();
        c2.setName("Swiggy Card");
        c2.setIssuer("HDFC");
        c2.setNetwork("VISA");
        c2.setAnnualFee(new BigDecimal("500"));
        c2.setPointValue(BigDecimal.ONE);
        c2.setRewardRates(Map.of("Dining", new BigDecimal("10.0"), "Other", BigDecimal.ONE));
        cardService.add(u.getId(), c2);

        CardDtos.RecommendRequest req = new CardDtos.RecommendRequest();
        req.setCategory("Dining");
        req.setAmount(new BigDecimal("2000"));
        var recs = cardService.recommend(u.getId(), req);
        assertThat(recs).isNotEmpty();
        assertThat(recs.get(0).getCardName()).isEqualTo("Swiggy Card");
        assertThat(recs.get(0).isBest()).isTrue();
        assertThat(recs.get(0).getExpectedReward()).isEqualByComparingTo("200.00");
    }

    @Test
    @DisplayName("23. AI NumberGuard scrubs hallucinated figures & WEB/UNVERIFIED sources while keeping verified facts")
    void s23_aiNumberGuardScrubsUnverifiedAndHallucinatedFigures() {
        NumberGuard guard = new NumberGuard(
            List.of(Fact.of("MARKET", "DATA", "Nifty", 24500.0, "", "2026-10-10", "NSE")),
            List.of(new Evidence("E1", "WEB", "RELIABLE", "blog", "Target ₹9,999", LocalDateTime.now(), null, LocalDateTime.now(), "LOW", "9999")));
        String scrubbed = guard.clean("Nifty is 24500 while target is ₹9,999.");
        assertThat(scrubbed).contains("24500").doesNotContain("9,999").contains(NumberGuard.MARKER);

        LlmService llm = mock(LlmService.class);
        MarketDataService market = mock(MarketDataService.class);
        PortfolioService ps = mock(PortfolioService.class);
        when(market.getMarketOverview()).thenReturn(MarketOverviewDto.builder()
            .lastUpdated(LocalDateTime.of(2026, 10, 10, 15, 30))
            .nifty50(MarketOverviewDto.IndexQuote.builder()
                .name("Nifty 50").value(new BigDecimal("24500")).changePercent(new BigDecimal("0.85")).build())
            .build());
        when(llm.complete(any(), any(), anyString())).thenReturn(LlmCompletion.builder()
            .text("Nifty 50 is 24500 (+0.85%). FII sold ₹88,777 crore.").build());

        AiService ai = new AiService(llm, mock(AiHistoryRepository.class), market,
            mock(TechnicalIndicatorService.class), ps, mock(ResearchOrchestrator.class));
        AiResponse res = ai.getMarketSummary(User.builder().id(1L).email("a@b.c").build());
        assertThat(res.getSummary()).contains("24500").doesNotContain("88,777").contains(NumberGuard.MARKER);
        assertThat(res.getMethodology()).contains("NumberGuard");
    }

    @Test
    @DisplayName("24. AI endpoints fail closed with HTTP 503 when no LLM provider is available")
    void s24_aiEndpointsFailClosedOnUnavailableProvider() {
        LlmService llm = mock(LlmService.class);
        AiHistoryRepository hist = mock(AiHistoryRepository.class);
        when(llm.complete(any(), any(), anyString())).thenThrow(new LlmUnavailableException("Down"));
        AiService ai = new AiService(llm, hist, mock(MarketDataService.class),
            mock(TechnicalIndicatorService.class), mock(PortfolioService.class), mock(ResearchOrchestrator.class));

        AiRequest req = new AiRequest();
        req.setPrompt("Explain Nifty today");
        assertThatThrownBy(() -> ai.chat(req, User.builder().id(2L).email("x@y.z").build()))
            .isInstanceOf(ResponseStatusException.class)
            .satisfies(e -> assertThat(((ResponseStatusException) e).getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE));
        verifyNoInteractions(hist);
    }

    @Test
    @DisplayName("25. Cross-user IDOR isolation blocks User B from viewing or selling User A holdings")
    void s25_crossUserIdorIsolationBlocksForeignPortfolioAccess() {
        User userA = newUser("ownerA");
        User userB = newUser("attackerB");
        Portfolio pA = portfolioRepo.save(Portfolio.builder().user(userA).name("UserA Equity").build());
        Holding hA = portfolioService.addHolding(pA.getId(), userA.getId(),
            buyReq("HDFCBANK.NS", "HDFC Bank", "10", "1600", LocalDate.of(2025, 1, 10), "0"));

        assertThatThrownBy(() -> portfolioService.getPortfolioSummary(pA.getId(), userB.getId()))
            .isInstanceOf(ResourceNotFoundException.class);
        assertThatThrownBy(() -> portfolioService.sellHolding(pA.getId(), hA.getId(), userB.getId(),
            BigDecimal.ONE, new BigDecimal("1700"), LocalDate.now()))
            .isInstanceOf(ResourceNotFoundException.class);
        assertThat(holdingRepo.findById(hA.getId()).orElseThrow().getQuantity()).isEqualByComparingTo("10");
    }
}
