package com.marketai.portfolio;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.marketai.auth.entity.User;
import com.marketai.auth.repository.UserRepository;
import com.marketai.common.ledger.Provenance;
import com.marketai.gmail.parser.ContractNoteParsers;
import com.marketai.income.dto.IncomeRequest;
import com.marketai.income.service.IncomeService;
import com.marketai.market.entity.PriceHistory;
import com.marketai.market.repository.PriceHistoryRepository;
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
import com.marketai.redemption.repository.MfRedemptionRepository;
import com.marketai.tax.lot.FifoLedger;
import com.marketai.tax.lot.InvestmentLot;
import com.marketai.tax.lot.InvestmentLotRepository;
import com.marketai.tax.lot.LotConsumptionRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
@ActiveProfiles("test")
@Transactional
class StockEngineP2Test {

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
    @Autowired private CorporateActionAnomalyCheck anomalyCheck;

    private User newUser(String tag) {
        return userRepo.save(User.builder()
            .email(tag + "-" + System.nanoTime() + "@test.local")
            .password("hash")
            .name("P2 Tester")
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
    void splitAndBonus_scaleCachedPriceAndMarkStale() {
        User u = newUser("split-bonus");
        Portfolio p = portfolioRepo.save(Portfolio.builder().user(u).name("Equities").build());

        Holding splitH = portfolioService.addHolding(p.getId(), u.getId(),
            buyReq("TATAELXSI.NS", "Tata Elxsi", "10", "5000", LocalDate.of(2025, 1, 10), "0"));
        splitH.applyPrice(new BigDecimal("6000.00"), LocalDate.now().minusDays(1));
        holdingRepo.save(splitH);

        portfolioService.recordSplit(p.getId(), "TATAELXSI.NS", BigDecimal.ONE, BigDecimal.valueOf(5),
            LocalDate.of(2026, 2, 1), Provenance.manual());

        Holding afterSplit = holdingRepo.findById(splitH.getId()).orElseThrow();
        assertThat(afterSplit.getQuantity()).isEqualByComparingTo("50");
        assertThat(afterSplit.getAverageCost()).isEqualByComparingTo("1000");
        assertThat(afterSplit.getCurrentPrice()).isEqualByComparingTo("1200");
        assertThat(afterSplit.getPriceAsOf()).isNull();
        assertThat(afterSplit.getValuationBasis()).isEqualTo(Holding.ValuationBasis.STALE);

        Holding bonusH = portfolioService.addHolding(p.getId(), u.getId(),
            buyReq("WIPRO.NS", "Wipro", "20", "300", LocalDate.of(2025, 1, 15), "0"));
        bonusH.applyPrice(new BigDecimal("600.00"), LocalDate.now().minusDays(1));
        holdingRepo.save(bonusH);

        portfolioService.recordBonus(p.getId(), "WIPRO.NS", BigDecimal.ONE, BigDecimal.ONE, null,
            LocalDate.of(2026, 3, 1), Provenance.manual());

        Holding afterBonus = holdingRepo.findById(bonusH.getId()).orElseThrow();
        assertThat(afterBonus.getQuantity()).isEqualByComparingTo("40");
        assertThat(afterBonus.getAverageCost()).isEqualByComparingTo("150");
        assertThat(afterBonus.getCurrentPrice()).isEqualByComparingTo("300");
        assertThat(afterBonus.getPriceAsOf()).isNull();
        assertThat(afterBonus.getValuationBasis()).isEqualTo(Holding.ValuationBasis.STALE);
    }

    @Test
    void nonSttChargesMatchBetweenContractNotesWacFifoAndXirr() throws Exception {
        String noteWithFooter = String.join("\n",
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

        var parsed = ContractNoteParsers.parse("mstock.com", "Contract Note as on Oct 13 2026", noteWithFooter);
        assertThat(parsed).isPresent();
        JsonNode txnNode = new ObjectMapper().readTree(parsed.get().json()).get("transactions").get(0);
        // 20 + 1.19 + 0.04 + 5.40 + 1.91 + 1.91 = 30.45 (STT of 36.00 strictly excluded)
        assertThat(txnNode.get("charges_inr").decimalValue()).isEqualByComparingTo("30.45");

        User u = newUser("charges");
        Portfolio p = portfolioRepo.save(Portfolio.builder().user(u).name("Equities").build());
        Holding h = portfolioService.addHolding(p.getId(), u.getId(),
            buyReq("LT.NS", "Larsen & Toubro", "10", "3600", LocalDate.of(2025, 10, 13), "30.45"));

        // WAC includes charges: (36000 + 30.45) / 10 = 3603.045 -> 3603.0450
        assertThat(h.getAverageCost()).isEqualByComparingTo("3603.0450");

        // FIFO lot costPerUnit also matches WAC (3603.0450)
        List<Transaction> ledger = txnRepo.findByHoldingIdOrderByTransactionDateAscIdAsc(h.getId());
        var fifo = FifoLedger.replay(ledger.stream().map(FifoLedger.Trade::of).toList());
        assertThat(fifo.openLots()).hasSize(1);
        assertThat(fifo.openLots().get(0).costPerUnit()).isEqualByComparingTo("3603.0450");
    }

    @Test
    void portfolioTransferIsTaxNeutralAndPreservesFifoLotsAndBuyDates() {
        User u = newUser("xfer");
        Portfolio src = portfolioRepo.save(Portfolio.builder().user(u).name("Zerodha").build());
        Portfolio dst = portfolioRepo.save(Portfolio.builder().user(u).name("Kotak").build());

        LocalDate lot1Date = LocalDate.of(2023, 1, 10);
        LocalDate lot2Date = LocalDate.of(2025, 4, 15);
        AddHoldingRequest b1 = buyReq("INFY.NS", "Infosys", "10", "1400", lot1Date, "0");
        b1.setIsin("INE009A01021");
        Holding hSrc = portfolioService.addHolding(src.getId(), u.getId(), b1);
        portfolioService.addHolding(src.getId(), u.getId(),
            buyReq("INFY.NS", "Infosys", "10", "1800", lot2Date, "0"));
        hSrc.applyPrice(new BigDecimal("1900"), LocalDate.now());
        holdingRepo.save(hSrc);

        // Transfer 12 shares -> consumes all 10 of lot1 (2023-01-10) + 2 of lot2 (2025-04-15)
        Holding hDst = portfolioService.transferHolding(src.getId(), dst.getId(), hSrc.getId(), u.getId(),
            new BigDecimal("12"), LocalDate.of(2026, 6, 1), Provenance.manual());

        Holding srcAfter = holdingRepo.findById(hSrc.getId()).orElseThrow();
        assertThat(srcAfter.getQuantity()).isEqualByComparingTo("8");
        assertThat(srcAfter.getAverageCost()).isEqualByComparingTo("1600"); // WAC preserves remaining pool average
        List<InvestmentLot> srcOpenLots = lotRepo.findByHoldingIdOrderByPurchaseDateAscIdAsc(hSrc.getId()).stream()
            .filter(l -> l.getRemainingUnits().signum() > 0).toList();
        assertThat(srcOpenLots).singleElement().satisfies(l -> {
            assertThat(l.getPurchaseDate()).isEqualTo(lot2Date);
            assertThat(l.getRemainingUnits()).isEqualByComparingTo("8");
            assertThat(l.getCostPerUnit()).isEqualByComparingTo("1800");
        });

        assertThat(hDst.getQuantity()).isEqualByComparingTo("12");
        assertThat(hDst.getAverageCost()).isEqualByComparingTo("1466.6667"); // (10*1400 + 2*1800) / 12
        assertThat(hDst.getBuyDate()).isEqualTo(lot1Date);
        assertThat(hDst.getIsin()).isEqualTo("INE009A01021");

        // Zero taxable disposals / zero redemptions created
        assertThat(lotConsumptionRepo.findByHoldingIdOrderBySoldOnAscIdAsc(hSrc.getId())).isEmpty();
        assertThat(lotConsumptionRepo.findByHoldingIdOrderBySoldOnAscIdAsc(hDst.getId())).isEmpty();
        assertThat(redemptionRepo.findByUserIdOrderByRedemptionDateDesc(u.getId())).isEmpty();
        List<InvestmentLot> dstLots = lotRepo.findByHoldingIdOrderByPurchaseDateAscIdAsc(hDst.getId());
        assertThat(dstLots).hasSize(2);
        assertThat(dstLots.get(0).getPurchaseDate()).isEqualTo(lot1Date);
        assertThat(dstLots.get(0).getRemainingUnits()).isEqualByComparingTo("10");
        assertThat(dstLots.get(1).getPurchaseDate()).isEqualTo(lot2Date);
        assertThat(dstLots.get(1).getRemainingUnits()).isEqualByComparingTo("2");
    }

    @Test
    void demergerApportionsCostAndPreservesHoldingPeriod() {
        User u = newUser("demerger");
        Portfolio p = portfolioRepo.save(Portfolio.builder().user(u).name("Equities").build());

        LocalDate origBuy = LocalDate.of(2021, 5, 10);
        Holding parent = portfolioService.addHolding(p.getId(), u.getId(),
            buyReq("ITC.NS", "ITC Ltd", "100", "200", origBuy, "0"));
        parent.applyPrice(new BigDecimal("480"), LocalDate.now().minusDays(1));
        holdingRepo.save(parent);

        // 1 ITC -> 1 ITC + 0.10 ITCHOTELS (ratio 10:1), 15% cost shifted to ITCHOTELS
        var res = portfolioService.recordDemerger(p.getId(), "ITC.NS", "ITCHOTELS.NS",
            BigDecimal.TEN, BigDecimal.ONE, new BigDecimal("0.15"),
            LocalDate.of(2026, 1, 6), Provenance.manual());

        assertThat(res.booked()).isTrue();
        Holding parentAfter = holdingRepo.findById(parent.getId()).orElseThrow();
        assertThat(parentAfter.getQuantity()).isEqualByComparingTo("100");
        assertThat(parentAfter.getAverageCost()).isEqualByComparingTo("170"); // 85% of 200
        assertThat(parentAfter.getPriceAsOf()).isNull();

        Holding child = holdingRepo.findByPortfolioIdAndSymbol(p.getId(), "ITCHOTELS.NS").orElseThrow();
        assertThat(child.getQuantity()).isEqualByComparingTo("10");
        assertThat(child.getAverageCost()).isEqualByComparingTo("300"); // (100 * 200 * 15%) / 10
        assertThat(child.getBuyDate()).isEqualTo(origBuy); // Section 2(42A) preserves original purchase date

        // Selling child after 2026-06-01 is LONG TERM because original acquisition was 2021-05-10
        List<Transaction> childTxns = txnRepo.findByHoldingIdOrderByTransactionDateAscIdAsc(child.getId());
        var childLots = FifoLedger.replay(childTxns.stream().map(FifoLedger.Trade::of).toList()).openLots();
        assertThat(childLots).hasSize(1);
        assertThat(childLots.get(0).isLongTermAsOf(LocalDate.of(2026, 6, 1))).isTrue();
    }

    @Test
    void portfolioSummaryComputesRiskMetricsDayChangeAndLinkedDividends() {
        User u = newUser("risk-div");
        Portfolio p = portfolioRepo.save(Portfolio.builder().user(u).name("Core").build());

        LocalDate buyDate = LocalDate.now().minusDays(90);
        Holding h = portfolioService.addHolding(p.getId(), u.getId(),
            buyReq("TCS.NS", "TCS Ltd", "10", "3500", buyDate, "0"));

        // Seed 50 calendar days (~35 trading sessions) up to today so Sharpe, Vol, Beta, MaxDD & DayChange compute
        LocalDate start = LocalDate.now().minusDays(50);
        BigDecimal stockPx = new BigDecimal("3500");
        BigDecimal niftyPx = new BigDecimal("22000");
        LocalDate latestBarDate = null;
        for (int i = 0; i <= 50; i++) {
            LocalDate d = start.plusDays(i);
            if (d.getDayOfWeek().getValue() > 5 || d.isAfter(LocalDate.now())) continue;
            double pct = (i % 2 == 0) ? 0.012 : -0.004;
            stockPx = stockPx.multiply(BigDecimal.valueOf(1.0 + pct)).setScale(2, java.math.RoundingMode.HALF_UP);
            niftyPx = niftyPx.multiply(BigDecimal.valueOf(1.0 + pct * 0.6)).setScale(2, java.math.RoundingMode.HALF_UP);
            priceHistoryRepo.save(PriceHistory.builder().symbol("TCS.NS").date(d).close(stockPx).adjClose(stockPx).interval("1d").build());
            priceHistoryRepo.save(PriceHistory.builder().symbol("^NSEI").date(d).close(niftyPx).adjClose(niftyPx).interval("1d").build());
            latestBarDate = d;
        }
        h.applyPrice(stockPx, latestBarDate);
        holdingRepo.save(h);

        // Link a dividend directly to holdingId
        IncomeRequest divReq = new IncomeRequest();
        divReq.setDescription("TCS Interim Dividend");
        divReq.setAmount(new BigDecimal("750"));
        divReq.setSource("Dividend");
        divReq.setIncomeDate(LocalDate.now().minusDays(5));
        divReq.setHoldingId(h.getId());
        var divSaved = incomeService.add(u.getId(), divReq);
        assertThat(divSaved.getSymbol()).isEqualTo("TCS.NS");

        PortfolioSummaryDto summary = portfolioService.getCombinedSummary(u.getId());
        // Held 90 days: the headline is the simple return, and no annualised XIRR is shown.
        assertThat(summary.getXirr()).isNull();
        assertThat(summary.getReturnBasis()).isEqualTo("ABSOLUTE");
        assertThat(summary.getReturnPercent()).isNotNull();
        assertThat(summary.getRiskCoverage()).contains("1 stock");
        assertThat(summary.getCagr()).isNotNull();
        assertThat(summary.getVolatility()).isNotNull().isPositive();
        assertThat(summary.getSharpeRatio()).isNotNull();
        assertThat(summary.getBeta()).isNotNull().isPositive();
        assertThat(summary.getMaxDrawdown()).isNotNull();
        assertThat(summary.getDayChange()).isNotNull();
        assertThat(summary.getDayChangePercent()).isNotNull();
        assertThat(summary.getHoldings()).hasSize(1);
        assertThat(summary.getHoldings().get(0).getDividendsReceived()).isEqualByComparingTo("750");

        // Insufficient bars (<20) must return null rather than fabricating 0
        PortfolioRiskCalculator.Metrics sparse = PortfolioRiskCalculator.compute(
            List.of(h), java.util.Map.of(), java.util.Map.of(), java.util.Map.of(), List.of(),
            new BigDecimal("35000"), new BigDecimal("36000"));
        assertThat(sparse.volatility()).isNull();
        assertThat(sparse.sharpeRatio()).isNull();
        assertThat(sparse.beta()).isNull();
        assertThat(sparse.maxDrawdown()).isNull();
    }

    @Test
    void corporateActionAnomalyCheckFlagsUnrecordedPriceJumpAndPendingRefresh() {
        User u = newUser("ca-check");
        Portfolio p = portfolioRepo.save(Portfolio.builder().user(u).name("Equities").build());

        Holding h = portfolioService.addHolding(p.getId(), u.getId(),
            buyReq("BAJFINANCE.NS", "Bajaj Finance", "5", "7000", LocalDate.of(2025, 1, 10), "0"));

        LocalDate jumpDate = LocalDate.now().minusDays(10);
        priceHistoryRepo.save(PriceHistory.builder().symbol("BAJFINANCE.NS").date(jumpDate.minusDays(1))
            .close(new BigDecimal("7000")).adjClose(new BigDecimal("7000")).interval("1d").build());
        priceHistoryRepo.save(PriceHistory.builder().symbol("BAJFINANCE.NS").date(jumpDate)
            .close(new BigDecimal("700")).adjClose(new BigDecimal("700")).interval("1d").build());

        var issuesBefore = anomalyCheck.run(u.getId());
        assertThat(issuesBefore).anyMatch(i -> "UNRECORDED_CORPORATE_ACTION_SUSPECTED".equals(i.getType()));

        // Recording the 1:10 split clears the unrecorded jump warning and flags stale refresh until priced
        portfolioService.recordSplit(p.getId(), "BAJFINANCE.NS", BigDecimal.ONE, BigDecimal.TEN,
            jumpDate, Provenance.manual());
        var issuesAfterSplit = anomalyCheck.run(u.getId());
        assertThat(issuesAfterSplit).noneMatch(i -> "UNRECORDED_CORPORATE_ACTION_SUSPECTED".equals(i.getType()));
        assertThat(issuesAfterSplit).anyMatch(i -> "CORPORATE_ACTION_PRICE_REFRESH_PENDING".equals(i.getType()));
    }
}
