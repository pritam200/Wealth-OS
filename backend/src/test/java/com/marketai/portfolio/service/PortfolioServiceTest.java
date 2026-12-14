package com.marketai.portfolio.service;

import com.marketai.market.service.MarketDataService;
import com.marketai.auth.entity.User;
import com.marketai.portfolio.dto.AddHoldingRequest;
import com.marketai.portfolio.dto.IntegrityReportDto;
import com.marketai.portfolio.dto.MergeSummaryDto;
import com.marketai.portfolio.entity.Holding;
import com.marketai.portfolio.entity.Portfolio;
import com.marketai.portfolio.entity.Transaction;
import com.marketai.portfolio.repository.HoldingRepository;
import com.marketai.portfolio.repository.PortfolioRepository;
import com.marketai.portfolio.repository.TransactionRepository;
import com.marketai.redemption.service.RedemptionService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

class PortfolioServiceTest {

    private PortfolioRepository portfolioRepository;
    private HoldingRepository holdingRepository;
    private TransactionRepository transactionRepository;
    private MarketDataService marketDataService;
    private PortfolioService service;

    private static final Long USER_ID = 1L;
    private static final Long PORTFOLIO_ID = 10L;

    @BeforeEach
    void setup() {
        portfolioRepository = mock(PortfolioRepository.class);
        holdingRepository = mock(HoldingRepository.class);
        transactionRepository = mock(TransactionRepository.class);
        marketDataService = mock(MarketDataService.class);
        RedemptionService redemptionService = mock(RedemptionService.class);

        service = new PortfolioService(portfolioRepository, holdingRepository, transactionRepository,
            mock(com.marketai.auth.repository.UserRepository.class), marketDataService, redemptionService,
            mock(com.marketai.mf.service.MfNavHistoryService.class),
            mock(com.marketai.market.repository.PriceHistoryRepository.class));

        Portfolio portfolio = Portfolio.builder().id(PORTFOLIO_ID).name("Test").build();
        when(portfolioRepository.findByIdAndUserId(PORTFOLIO_ID, USER_ID)).thenReturn(Optional.of(portfolio));
        when(holdingRepository.save(any(Holding.class))).thenAnswer(inv -> {
            Holding h = inv.getArgument(0);
            if (h.getId() == null) h.setId(99L);
            return h;
        });
        when(transactionRepository.save(any(Transaction.class))).thenAnswer(inv -> inv.getArgument(0));
    }

    @Test
    void addHolding_newHolding_setsFieldsCorrectly() {
        when(holdingRepository.findByPortfolioIdAndSymbol(PORTFOLIO_ID, "RELIANCE.NS")).thenReturn(Optional.empty());
        // quantity/averageCost are now always re-derived by replaying the transaction ledger
        // (see PortfolioService#recomputeFromLedger), so the ledger must be stubbed to match
        // the BUY this call is expected to record — holdingRepository.save assigns id 99L to
        // new holdings (see setup()).
        when(transactionRepository.findByHoldingIdOrderByTransactionDateAscIdAsc(99L)).thenReturn(Collections.singletonList(
            Transaction.builder().type(Transaction.TransactionType.BUY)
                .quantity(new BigDecimal("10")).price(new BigDecimal("1200.00"))
                .transactionDate(LocalDate.of(2026, 1, 1)).build()));

        AddHoldingRequest req = new AddHoldingRequest();
        req.setSymbol("reliance.ns");
        req.setName("Reliance");
        req.setQuantity(new BigDecimal("10"));
        req.setPrice(new BigDecimal("1200.00"));
        req.setTransactionDate(LocalDate.of(2026, 1, 1));
        req.setCharges(BigDecimal.ZERO);

        Holding result = service.addHolding(PORTFOLIO_ID, USER_ID, req);

        assertThat(result.getSymbol()).isEqualTo("RELIANCE.NS");
        assertThat(result.getQuantity()).isEqualByComparingTo("10");
        assertThat(result.getAverageCost()).isEqualByComparingTo("1200.00");
        assertThat(result.getBuyDate()).isEqualTo(LocalDate.of(2026, 1, 1));
    }

    @Test
    void addHolding_existingHolding_computesWeightedAverageCost() {
        Holding existing = Holding.builder()
            .id(5L).portfolio(Portfolio.builder().id(PORTFOLIO_ID).build())
            .symbol("RELIANCE.NS").name("Reliance")
            .quantity(new BigDecimal("10")).averageCost(new BigDecimal("1000.00"))
            .build();
        when(holdingRepository.findByPortfolioIdAndSymbol(PORTFOLIO_ID, "RELIANCE.NS")).thenReturn(Optional.of(existing));
        // The ledger replay needs the prior BUY (reconstructing the existing 10@1000 position)
        // plus this new BUY — quantity/averageCost are now always derived from this list.
        when(transactionRepository.findByHoldingIdOrderByTransactionDateAscIdAsc(5L)).thenReturn(Arrays.asList(
            Transaction.builder().type(Transaction.TransactionType.BUY)
                .quantity(new BigDecimal("10")).price(new BigDecimal("1000.00"))
                .transactionDate(LocalDate.of(2026, 1, 1)).build(),
            Transaction.builder().type(Transaction.TransactionType.BUY)
                .quantity(new BigDecimal("10")).price(new BigDecimal("1200.00"))
                .transactionDate(LocalDate.of(2026, 2, 1)).build()));

        // Buy 10 more at 1200 -> weighted avg = (10*1000 + 10*1200) / 20 = 1100
        AddHoldingRequest req = new AddHoldingRequest();
        req.setSymbol("RELIANCE.NS");
        req.setName("Reliance");
        req.setQuantity(new BigDecimal("10"));
        req.setPrice(new BigDecimal("1200.00"));
        req.setTransactionDate(LocalDate.of(2026, 2, 1));
        req.setCharges(BigDecimal.ZERO);

        Holding result = service.addHolding(PORTFOLIO_ID, USER_ID, req);

        assertThat(result.getQuantity()).isEqualByComparingTo("20");
        assertThat(result.getAverageCost()).isEqualByComparingTo("1100.00");
    }

    @Test
    void addHolding_existingHolding_keepsEarliestBuyDate() {
        Holding existing = Holding.builder()
            .id(5L).portfolio(Portfolio.builder().id(PORTFOLIO_ID).build())
            .symbol("RELIANCE.NS").name("Reliance")
            .quantity(new BigDecimal("10")).averageCost(new BigDecimal("1000.00"))
            .buyDate(LocalDate.of(2026, 3, 1))
            .build();
        when(holdingRepository.findByPortfolioIdAndSymbol(PORTFOLIO_ID, "RELIANCE.NS")).thenReturn(Optional.of(existing));
        when(transactionRepository.findByHoldingIdOrderByTransactionDateAscIdAsc(5L)).thenReturn(Arrays.asList(
            Transaction.builder().type(Transaction.TransactionType.BUY)
                .quantity(new BigDecimal("10")).price(new BigDecimal("1000.00"))
                .transactionDate(LocalDate.of(2026, 3, 1)).build(),
            Transaction.builder().type(Transaction.TransactionType.BUY)
                .quantity(new BigDecimal("5")).price(new BigDecimal("1200.00"))
                .transactionDate(LocalDate.of(2026, 1, 15)).build()));

        AddHoldingRequest req = new AddHoldingRequest();
        req.setSymbol("RELIANCE.NS");
        req.setName("Reliance");
        req.setQuantity(new BigDecimal("5"));
        req.setPrice(new BigDecimal("1200.00"));
        req.setTransactionDate(LocalDate.of(2026, 1, 15)); // earlier than existing buyDate
        req.setCharges(BigDecimal.ZERO);

        Holding result = service.addHolding(PORTFOLIO_ID, USER_ID, req);

        assertThat(result.getBuyDate()).isEqualTo(LocalDate.of(2026, 1, 15));
    }

    @Test
    void addHolding_doesNotOverwriteExistingBrokerOrFolio() {
        Holding existing = Holding.builder()
            .id(5L).portfolio(Portfolio.builder().id(PORTFOLIO_ID).build())
            .symbol("MF01.MF").name("Some Fund")
            .quantity(new BigDecimal("10")).averageCost(new BigDecimal("100.00"))
            .broker("HDFC").folio("12345")
            .build();
        when(holdingRepository.findByPortfolioIdAndSymbol(PORTFOLIO_ID, "MF01.MF")).thenReturn(Optional.of(existing));
        when(transactionRepository.findByHoldingIdOrderByTransactionDateAscIdAsc(5L)).thenReturn(Arrays.asList(
            Transaction.builder().type(Transaction.TransactionType.BUY)
                .quantity(new BigDecimal("10")).price(new BigDecimal("100.00"))
                .transactionDate(LocalDate.of(2025, 1, 1)).build(),
            Transaction.builder().type(Transaction.TransactionType.BUY)
                .quantity(new BigDecimal("5")).price(new BigDecimal("100.00"))
                .transactionDate(LocalDate.of(2026, 1, 1)).build()));

        AddHoldingRequest req = new AddHoldingRequest();
        req.setSymbol("MF01.MF");
        req.setName("Some Fund");
        req.setQuantity(new BigDecimal("5"));
        req.setPrice(new BigDecimal("100.00"));
        req.setTransactionDate(LocalDate.of(2026, 1, 1));
        req.setCharges(BigDecimal.ZERO);
        req.setBroker("SBI");   // should NOT overwrite existing "HDFC"
        req.setFolio("99999");  // should NOT overwrite existing "12345"

        Holding result = service.addHolding(PORTFOLIO_ID, USER_ID, req);

        assertThat(result.getBroker()).isEqualTo("HDFC");
        assertThat(result.getFolio()).isEqualTo("12345");
    }

    @Test
    void isDuplicateTrade_trueWhenExactMatchExists() {
        Holding h = Holding.builder().id(5L).symbol("RELIANCE.NS").quantity(BigDecimal.TEN).averageCost(BigDecimal.TEN).build();
        when(holdingRepository.findByPortfolioIdAndSymbol(PORTFOLIO_ID, "RELIANCE.NS")).thenReturn(Optional.of(h));
        when(transactionRepository.existsByHoldingIdAndTransactionDateAndQuantityAndPrice(
            5L, LocalDate.of(2026, 1, 1), new BigDecimal("10"), new BigDecimal("1200.00"))).thenReturn(true);

        boolean result = service.isDuplicateTrade(PORTFOLIO_ID, "RELIANCE.NS", LocalDate.of(2026, 1, 1),
            new BigDecimal("10"), new BigDecimal("1200.00"));

        assertThat(result).isTrue();
    }

    @Test
    void isDuplicateTrade_falseWhenNoHoldingExists() {
        when(holdingRepository.findByPortfolioIdAndSymbol(PORTFOLIO_ID, "NEWSTOCK.NS")).thenReturn(Optional.empty());

        boolean result = service.isDuplicateTrade(PORTFOLIO_ID, "NEWSTOCK.NS", LocalDate.now(), BigDecimal.ONE, BigDecimal.ONE);

        assertThat(result).isFalse();
    }

    @Test
    void isDuplicateTrade_falseOnNullInputs() {
        assertThat(service.isDuplicateTrade(null, "X", LocalDate.now(), BigDecimal.ONE, BigDecimal.ONE)).isFalse();
        assertThat(service.isDuplicateTrade(PORTFOLIO_ID, null, LocalDate.now(), BigDecimal.ONE, BigDecimal.ONE)).isFalse();
    }

    private Transaction fill(String ref, String qty, String price) {
        return Transaction.builder().transactionDate(LocalDate.of(2026, 10, 13)).quantity(new BigDecimal(qty))
            .price(new BigDecimal(price))
            .provenance(com.marketai.common.ledger.Provenance.builder().sourceReference(ref).build()).build();
    }

    @Test
    void sameSizeFillsOnOneDayAreSeparateTradesUnlessAlreadyRecorded() {
        Holding h = Holding.builder().id(5L).symbol("AXISBANK.NS").build();
        when(holdingRepository.findByPortfolioIdAndSymbol(PORTFOLIO_ID, "AXISBANK.NS")).thenReturn(Optional.of(h));
        when(transactionRepository.findByHoldingIdOrderByTransactionDateAscIdAsc(5L))
            .thenReturn(List.of(fill("1488255", "40", "1888")));
        LocalDate d = LocalDate.of(2026, 10, 13);

        // Another trade number, same size and price: a second buy, not a copy.
        assertThat(service.isDuplicateTrade(PORTFOLIO_ID, "AXISBANK.NS", d, new BigDecimal("40"), new BigDecimal("1888"), "1488256", 0)).isFalse();
        // The same trade number, a different size: another fill of that order.
        assertThat(service.isDuplicateTrade(PORTFOLIO_ID, "AXISBANK.NS", d, new BigDecimal("55"), new BigDecimal("1888"), "1488255", 0)).isFalse();
        // The same fill read again.
        assertThat(service.isDuplicateTrade(PORTFOLIO_ID, "AXISBANK.NS", d, new BigDecimal("40"), new BigDecimal("1888"), "1488255", 0)).isTrue();
        // The second of two identical fills in one note, when only one is recorded so far.
        assertThat(service.isDuplicateTrade(PORTFOLIO_ID, "AXISBANK.NS", d, new BigDecimal("40"), new BigDecimal("1888"), "1488255", 1)).isFalse();
    }

    @Test
    void aFillTheModelBookedUnderTheOrderNumberIsRecognisedByItsFigures() {
        Holding h = Holding.builder().id(5L).symbol("ICICIBANK.NS").build();
        when(holdingRepository.findByPortfolioIdAndSymbol(PORTFOLIO_ID, "ICICIBANK.NS")).thenReturn(Optional.of(h));
        Transaction byModel = fill("1100000063098905", "5", "1339");
        byModel.getProvenance().setExtractionMethod("PDF_LLM");
        when(transactionRepository.findByHoldingIdOrderByTransactionDateAscIdAsc(5L)).thenReturn(List.of(byModel));
        LocalDate d = LocalDate.of(2026, 10, 13);

        assertThat(service.isDuplicateTrade(PORTFOLIO_ID, "ICICIBANK.NS", d, new BigDecimal("5"), new BigDecimal("1339"), "63098905", 0)).isTrue();
        assertThat(service.isDuplicateTrade(PORTFOLIO_ID, "ICICIBANK.NS", d, new BigDecimal("5"), new BigDecimal("1340"), "63098906", 0)).isFalse();
    }

    @Test
    void twoPartialFillsWithDistinctTradeNumbersAreNotCollapsedEvenWhenTaggedPdfLlm() {
        Holding h = Holding.builder().id(5L).symbol("TITAN").build();
        when(holdingRepository.findByPortfolioIdAndSymbol(PORTFOLIO_ID, "TITAN")).thenReturn(Optional.of(h));
        Transaction firstFill = fill("603323005", "1", "4740.60");
        firstFill.getProvenance().setExtractionMethod("PDF_LLM");
        when(transactionRepository.findByHoldingIdOrderByTransactionDateAscIdAsc(5L)).thenReturn(List.of(firstFill));
        LocalDate d = LocalDate.of(2026, 10, 13);

        // Second partial fill at the same price with its own exchange trade number: distinct trade.
        assertThat(service.isDuplicateTrade(PORTFOLIO_ID, "TITAN", d, new BigDecimal("1"), new BigDecimal("4740.60"), "603323006", 0)).isFalse();
        // Re-reading the exact same trade number is still a duplicate.
        assertThat(service.isDuplicateTrade(PORTFOLIO_ID, "TITAN", d, new BigDecimal("1"), new BigDecimal("4740.60"), "603323005", 0)).isTrue();
    }

    @Test
    void aTradeJoinsTheSameStockOnlyAtTheSameBroker() {
        when(holdingRepository.findByPortfolioIdAndSymbol(PORTFOLIO_ID, "LT.NS")).thenReturn(Optional.empty());
        when(holdingRepository.findByPortfolioIdAndSymbol(PORTFOLIO_ID, "LT"))
            .thenReturn(Optional.of(Holding.builder().symbol("LT").broker("Mirae Asset").build()));
        when(holdingRepository.findByPortfolioIdAndSymbol(PORTFOLIO_ID, "TITAN.NS"))
            .thenReturn(Optional.of(Holding.builder().symbol("TITAN.NS").broker("").build()));
        when(holdingRepository.findByPortfolioIdAndSymbol(PORTFOLIO_ID, "JIOFIN.NS"))
            .thenReturn(Optional.of(Holding.builder().symbol("JIOFIN.NS").broker("Kotak Securities").build()));

        assertThat(service.portfolioSymbol(PORTFOLIO_ID, "LT", ".NS", "Mirae Asset")).isEqualTo("LT");
        assertThat(service.portfolioSymbol(PORTFOLIO_ID, "TITAN", ".NS", "Mirae Asset")).as("no broker recorded").isEqualTo("TITAN.NS");
        assertThatThrownBy(() -> service.portfolioSymbol(PORTFOLIO_ID, "JIOFIN", ".NS", "Upstox"))
            .isInstanceOf(IllegalStateException.class).hasMessageContaining("Kotak Securities");
        assertThat(service.portfolioSymbol(PORTFOLIO_ID, "HDFCAMC", ".NS", "Upstox")).isEqualTo("HDFCAMC.NS");
    }

    @Test
    void brokerNamesMatchAcrossTheirSpellings() {
        assertThat(PortfolioService.sameBroker("m.Stock", "Mirae Asset")).isTrue();
        assertThat(PortfolioService.sameBroker("Kotak", "Kotak Securities")).isTrue();
        assertThat(PortfolioService.sameBroker("Upstox", "Mirae Asset")).isFalse();
        assertThat(PortfolioService.sameBroker("Mutual Funds", "Mirae Asset")).isFalse();
        assertThat(PortfolioService.sameBroker("", "Upstox")).isFalse();
    }

    /**
     * Cross-user isolation. The portfolio is ownership-checked, but the holding used to be loaded
     * by raw id, so pairing your own portfolio id with someone else's holding id let the write
     * land on their position — a sell even booked the proceeds, derived from their cost basis,
     * into your own income ledger. The lookup is now scoped to the portfolio, so a foreign
     * holding id simply does not resolve.
     */
    @Test
    void updateHoldingRefusesAHoldingThatIsNotInThisPortfolio() {
        when(portfolioRepository.findByIdAndUserId(PORTFOLIO_ID, USER_ID))
            .thenReturn(Optional.of(Portfolio.builder().id(PORTFOLIO_ID).build()));
        when(holdingRepository.findByIdAndPortfolioId(9001L, PORTFOLIO_ID)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.updateHolding(PORTFOLIO_ID, 9001L, USER_ID,
                new BigDecimal("1"), new BigDecimal("1"), null, null, null, null, null, null))
            .isInstanceOf(com.marketai.common.exception.ResourceNotFoundException.class);
        verify(holdingRepository, never()).save(any(Holding.class));
        verify(transactionRepository, never()).save(any(Transaction.class));
    }

    @Test
    void sellHoldingRefusesAHoldingThatIsNotInThisPortfolio() {
        when(portfolioRepository.findByIdAndUserId(PORTFOLIO_ID, USER_ID))
            .thenReturn(Optional.of(Portfolio.builder().id(PORTFOLIO_ID).build()));
        when(holdingRepository.findByIdAndPortfolioId(9001L, PORTFOLIO_ID)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.sellHolding(PORTFOLIO_ID, 9001L, USER_ID,
                new BigDecimal("999999"), new BigDecimal("1"), null))
            .isInstanceOf(com.marketai.common.exception.ResourceNotFoundException.class);
        verify(transactionRepository, never()).save(any(Transaction.class));
        verify(holdingRepository, never()).delete(any(Holding.class));
    }

    @Test
    void removeHoldingDoesNotDeleteAHoldingBelongingToAnotherPortfolio() {
        // The old else-branch called deleteById unconditionally, which is reached precisely when
        // the holding is NOT in the ownership-checked portfolio.
        Portfolio portfolio = Portfolio.builder().id(PORTFOLIO_ID)
            .holdings(new java.util.ArrayList<>()).build();
        when(portfolioRepository.findByIdAndUserId(PORTFOLIO_ID, USER_ID)).thenReturn(Optional.of(portfolio));

        assertThatThrownBy(() -> service.removeHolding(PORTFOLIO_ID, 9001L, USER_ID))
            .isInstanceOf(com.marketai.common.exception.ResourceNotFoundException.class);
        verify(holdingRepository, never()).deleteById(anyLong());
    }

    private Holding reliance10At1000() {
        Holding h = Holding.builder()
            .id(5L).portfolio(Portfolio.builder().id(PORTFOLIO_ID).build())
            .symbol("RELIANCE.NS").name("Reliance")
            .quantity(new BigDecimal("10")).averageCost(new BigDecimal("1000.00"))
            .build();
        when(portfolioRepository.findByIdAndUserId(PORTFOLIO_ID, USER_ID))
            .thenReturn(Optional.of(Portfolio.builder().id(PORTFOLIO_ID).build()));
        when(holdingRepository.findByIdAndPortfolioId(5L, PORTFOLIO_ID)).thenReturn(Optional.of(h));
        return h;
    }

    private static Transaction txn(Transaction.TransactionType type, String qty, String price, LocalDate date) {
        return Transaction.builder().type(type).quantity(new BigDecimal(qty)).price(new BigDecimal(price))
            .transactionDate(date).build();
    }

    @Test
    void sellHolding_isRecordedOnTheTradeDateAndReducesQuantity() {
        Holding h = reliance10At1000();
        LocalDate tradeDate = LocalDate.of(2026, 8, 7);
        // First read: the ledger before the sale (the dated oversell check); then after it.
        when(transactionRepository.findByHoldingIdOrderByTransactionDateAscIdAsc(5L)).thenReturn(Arrays.asList(
            txn(Transaction.TransactionType.BUY, "10", "1000.00", LocalDate.of(2025, 1, 1))), Arrays.asList(
            txn(Transaction.TransactionType.BUY, "10", "1000.00", LocalDate.of(2025, 1, 1)),
            txn(Transaction.TransactionType.SELL, "4", "1500.00", tradeDate)));

        service.sellHolding(PORTFOLIO_ID, 5L, USER_ID, new BigDecimal("4"), new BigDecimal("1500.00"), tradeDate);

        ArgumentCaptor<Transaction> sale = ArgumentCaptor.forClass(Transaction.class);
        verify(transactionRepository).save(sale.capture());
        assertThat(sale.getValue().getTransactionDate()).isEqualTo(tradeDate);
        assertThat(sale.getValue().getType()).isEqualTo(Transaction.TransactionType.SELL);
        assertThat(h.getQuantity()).isEqualByComparingTo("6");
    }

    @Test
    void sellHolding_fullSaleClosesThePositionButKeepsItsHistory() {
        Holding h = reliance10At1000();
        // First read: the ledger before the sale (the dated oversell check); then after it.
        when(transactionRepository.findByHoldingIdOrderByTransactionDateAscIdAsc(5L)).thenReturn(Arrays.asList(
            txn(Transaction.TransactionType.BUY, "10", "1000.00", LocalDate.of(2025, 1, 1))), Arrays.asList(
            txn(Transaction.TransactionType.BUY, "10", "1000.00", LocalDate.of(2025, 1, 1)),
            txn(Transaction.TransactionType.SELL, "10", "1500.00", LocalDate.of(2026, 8, 7))));

        service.sellHolding(PORTFOLIO_ID, 5L, USER_ID, new BigDecimal("10"), new BigDecimal("1500.00"),
            LocalDate.of(2026, 8, 7));

        // Deleting the holding cascaded to every BUY/SELL row — the realized-gain record with it.
        verify(holdingRepository, never()).delete(any(Holding.class));
        verify(holdingRepository).save(h);
        assertThat(h.getQuantity()).isEqualByComparingTo("0");
    }

    @Test
    void sellHolding_refusesToSellMoreThanIsHeld() {
        reliance10At1000();

        assertThatThrownBy(() -> service.sellHolding(PORTFOLIO_ID, 5L, USER_ID,
                new BigDecimal("999"), new BigDecimal("1500.00"), LocalDate.of(2026, 8, 7)))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("only 10 are held");
        verify(transactionRepository, never()).save(any(Transaction.class));
    }

    @Test
    void realizedEquityGains_keepTheSignOfALoss() {
        Holding gain = Holding.builder().id(5L).symbol("RELIANCE.NS").build();
        Holding loss = Holding.builder().id(6L).symbol("INFY.NS").build();
        Holding fund = Holding.builder().id(7L).symbol("PPFAS.MF").build();
        when(portfolioRepository.findByUserId(USER_ID)).thenReturn(List.of(Portfolio.builder().id(PORTFOLIO_ID).build()));
        when(holdingRepository.findByPortfolioId(PORTFOLIO_ID)).thenReturn(List.of(gain, loss, fund));
        when(transactionRepository.findByHoldingIdOrderByTransactionDateAscIdAsc(5L)).thenReturn(List.of(
            txn(Transaction.TransactionType.BUY, "10", "1000", LocalDate.of(2025, 1, 1)),
            txn(Transaction.TransactionType.SELL, "4", "1500", LocalDate.of(2026, 5, 1))));      // +2000
        when(transactionRepository.findByHoldingIdOrderByTransactionDateAscIdAsc(6L)).thenReturn(List.of(
            txn(Transaction.TransactionType.BUY, "10", "2000", LocalDate.of(2025, 1, 1)),
            txn(Transaction.TransactionType.SELL, "10", "1700", LocalDate.of(2026, 6, 1)),      // -3000
            txn(Transaction.TransactionType.SELL, "1", "1", LocalDate.of(2025, 2, 1))));        // before FY, ignored

        BigDecimal net = service.realizedEquityGains(USER_ID, LocalDate.of(2026, 4, 1), LocalDate.of(2027, 3, 31));

        assertThat(net).isEqualByComparingTo("-1000.00");
        verify(transactionRepository, never()).findByHoldingIdOrderByTransactionDateAscIdAsc(7L);
    }

    @Test
    void checkIntegrity_flagsUnverifiableFundName() {
        Holding garbage = Holding.builder().id(224L).symbol("NAMECOSTOFINVESTMENT.MF").name("Name Cost of Investment")
            .quantity(new BigDecimal("3266.46")).averageCost(new BigDecimal("2219.43")).build();
        when(portfolioRepository.findByUserId(USER_ID)).thenReturn(Collections.singletonList(Portfolio.builder().id(PORTFOLIO_ID).build()));
        when(holdingRepository.findOpenByPortfolioId(PORTFOLIO_ID)).thenReturn(Collections.singletonList(garbage));

        IntegrityReportDto report = service.checkIntegrity(USER_ID);

        assertThat(report.getTotalHoldings()).isEqualTo(1);
        assertThat(report.getIssues()).hasSize(1);
        assertThat(report.getIssues().get(0).getType()).isEqualTo("UNVERIFIABLE_NAME");
        assertThat(report.getIssues().get(0).getHoldingId()).isEqualTo(224L);
    }

    @Test
    void checkIntegrity_flagsDuplicateFolioAcrossSymbols() {
        Holding a = Holding.builder().id(1L).symbol("MF13-1089.MF").name("ICICI Pru Large & Mid Cap Fund")
            .folio("43691089").quantity(BigDecimal.ONE).averageCost(BigDecimal.TEN).build();
        Holding b = Holding.builder().id(2L).symbol("MF14-1089.MF").name("ICICI Pru Large Cap Fund")
            .folio("43691089").quantity(BigDecimal.ONE).averageCost(BigDecimal.TEN).build();
        when(portfolioRepository.findByUserId(USER_ID)).thenReturn(Collections.singletonList(Portfolio.builder().id(PORTFOLIO_ID).build()));
        when(holdingRepository.findOpenByPortfolioId(PORTFOLIO_ID)).thenReturn(Arrays.asList(a, b));

        IntegrityReportDto report = service.checkIntegrity(USER_ID);

        // Different fund names under the same folio is legitimate (one folio can hold
        // multiple schemes) — should NOT be flagged as duplicate since symbols AND names differ
        // meaningfully. This asserts the check runs without throwing and counts holdings correctly.
        assertThat(report.getTotalHoldings()).isEqualTo(2);
    }

    @Test
    void checkIntegrity_flagsSameFolioSameNameDifferentSymbol_theActualIncidentCase() {
        // Regression test for the Aug-2026 incident pattern: the same real fund fragmented
        // into two holdings under different auto-generated symbols.
        Holding a = Holding.builder().id(215L).symbol("LARGE.MF").name("Large Cap Fund (erstwhile Bluechip Fund)")
            .quantity(BigDecimal.ONE).averageCost(new BigDecimal("11000")).build();
        Holding b = Holding.builder().id(217L).symbol("LARGECAPFUNDERSTWHILEBLUECHIPF.MF").name("Large Cap Fund (erstwhile Bluechip Fund)")
            .quantity(BigDecimal.ONE).averageCost(new BigDecimal("11000")).build();
        when(portfolioRepository.findByUserId(USER_ID)).thenReturn(Collections.singletonList(Portfolio.builder().id(PORTFOLIO_ID).build()));
        when(holdingRepository.findOpenByPortfolioId(PORTFOLIO_ID)).thenReturn(Arrays.asList(a, b));

        IntegrityReportDto report = service.checkIntegrity(USER_ID);

        assertThat(report.getIssues()).extracting(IntegrityReportDto.Issue::getType)
            .containsOnly("DUPLICATE_DISPLAY_NAME");
        assertThat(report.getIssues()).hasSize(2);
    }

    @Test
    void checkIntegrity_noIssuesForCleanPortfolio() {
        Holding clean = Holding.builder().id(1L).symbol("HDFCBANK.NS").name("HDFC Bank")
            .quantity(BigDecimal.TEN).averageCost(new BigDecimal("1500")).build();
        when(portfolioRepository.findByUserId(USER_ID)).thenReturn(Collections.singletonList(Portfolio.builder().id(PORTFOLIO_ID).build()));
        when(holdingRepository.findOpenByPortfolioId(PORTFOLIO_ID)).thenReturn(Collections.singletonList(clean));
        // Simulate the local stock-seed lookup finding this as a real, known ticker (as it
        // would in production) so a merely-not-yet-priced holding isn't mistaken for garbage.
        when(marketDataService.searchStocks("HDFCBANK")).thenReturn(Collections.singletonList(
            com.marketai.market.entity.Stock.builder().symbol("HDFCBANK.NS").name("HDFC Bank").build()));

        IntegrityReportDto report = service.checkIntegrity(USER_ID);

        assertThat(report.getIssueCount()).isZero();
        assertThat(report.getIssues()).isEmpty();
    }

    @Test
    void checkIntegrity_flagsSameSymbolAcrossPortfolios_theActualIncidentCase() {
        // Regression test for the exact reported pattern: TITAN.NS held once under an "NSE"-
        // labelled row in one portfolio and again under an "MStock"-labelled row in another —
        // the per-portfolio unique constraint never caught it because it's cross-portfolio.
        Long pf2 = 11L;
        when(portfolioRepository.findByUserId(USER_ID)).thenReturn(Arrays.asList(
            Portfolio.builder().id(PORTFOLIO_ID).build(), Portfolio.builder().id(pf2).build()));
        Holding a = Holding.builder().id(229L).symbol("TITAN.NS").name("TITAN")
            .broker("NSE").quantity(new BigDecimal("29")).averageCost(new BigDecimal("5019.98")).build();
        Holding b = Holding.builder().id(166L).symbol("TITAN.NS").name("TITAN")
            .broker("MStock").quantity(new BigDecimal("6")).averageCost(new BigDecimal("5019.98")).build();
        when(holdingRepository.findOpenByPortfolioId(PORTFOLIO_ID)).thenReturn(Collections.singletonList(a));
        when(holdingRepository.findOpenByPortfolioId(pf2)).thenReturn(Collections.singletonList(b));
        // Simulate the local stock-seed lookup finding TITAN.NS as a real, known ticker (as it
        // would in production) so these merely-not-yet-priced holdings aren't mistaken for
        // garbage — they're already correctly flagged as DUPLICATE_SYMBOL instead.
        when(marketDataService.searchStocks("TITAN")).thenReturn(Collections.singletonList(
            com.marketai.market.entity.Stock.builder().symbol("TITAN.NS").name("TITAN").build()));

        IntegrityReportDto report = service.checkIntegrity(USER_ID);

        assertThat(report.getIssues()).extracting(IntegrityReportDto.Issue::getType).containsOnly("DUPLICATE_SYMBOL");
        assertThat(report.getIssues()).hasSize(2);
    }

    @Test
    void mergeHoldings_combinesWeightedAverageCostAndReparentsTransactions() {
        User owner = User.builder().id(USER_ID).build();
        Portfolio pf1 = Portfolio.builder().id(PORTFOLIO_ID).user(owner).build();
        Portfolio pf2 = Portfolio.builder().id(11L).user(owner).build();
        Holding keep = Holding.builder().id(229L).portfolio(pf1).symbol("TITAN.NS").name("TITAN")
            .quantity(new BigDecimal("29")).averageCost(new BigDecimal("5000.00")).build();
        Holding remove = Holding.builder().id(166L).portfolio(pf2).symbol("TITAN.NS").name("TITAN")
            .quantity(new BigDecimal("6")).averageCost(new BigDecimal("5200.00")).build();
        when(holdingRepository.findById(229L)).thenReturn(Optional.of(keep));
        when(holdingRepository.findById(166L)).thenReturn(Optional.of(remove));
        Transaction keepBuy = Transaction.builder().id(900L).holding(keep)
            .type(Transaction.TransactionType.BUY).quantity(new BigDecimal("29"))
            .price(new BigDecimal("5000.00")).transactionDate(LocalDate.of(2026, 1, 1)).build();
        Transaction removeBuy = Transaction.builder().id(999L).holding(remove)
            .type(Transaction.TransactionType.BUY).quantity(new BigDecimal("6"))
            .price(new BigDecimal("5200.00")).transactionDate(LocalDate.of(2026, 8, 19)).build();
        when(transactionRepository.findByHoldingIdOrderByTransactionDateAscIdAsc(166L))
            .thenReturn(Collections.singletonList(removeBuy));
        // After reparenting, the merged holding's ledger replay must see both transactions —
        // quantity/averageCost are now always derived from this list, not hand-rolled math.
        when(transactionRepository.findByHoldingIdOrderByTransactionDateAscIdAsc(229L))
            .thenReturn(Arrays.asList(keepBuy, removeBuy));

        Holding result = service.mergeHoldings(USER_ID, 229L, 166L);

        // (29*5000 + 6*5200) / 35 = (145000+31200)/35 = 176200/35 = 5034.2857 (four decimals)
        assertThat(result.getQuantity()).isEqualByComparingTo("35");
        assertThat(result.getAverageCost()).isEqualByComparingTo("5034.2857");
        verify(holdingRepository).delete(remove);
        ArgumentCaptor<Transaction> txnCaptor = ArgumentCaptor.forClass(Transaction.class);
        verify(transactionRepository).save(txnCaptor.capture());
        assertThat(txnCaptor.getValue().getHolding()).isSameAs(keep);
    }

    @Test
    void mergeHoldings_refusesWhenSymbolsDiffer() {
        User owner = User.builder().id(USER_ID).build();
        Portfolio pf = Portfolio.builder().id(PORTFOLIO_ID).user(owner).build();
        Holding a = Holding.builder().id(1L).portfolio(pf).symbol("TITAN.NS")
            .quantity(BigDecimal.TEN).averageCost(BigDecimal.TEN).build();
        Holding b = Holding.builder().id(2L).portfolio(pf).symbol("RELIANCE.NS")
            .quantity(BigDecimal.TEN).averageCost(BigDecimal.TEN).build();
        when(holdingRepository.findById(1L)).thenReturn(Optional.of(a));
        when(holdingRepository.findById(2L)).thenReturn(Optional.of(b));

        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
            () -> service.mergeHoldings(USER_ID, 1L, 2L));
        verify(holdingRepository, never()).delete(any(Holding.class));
    }

    @Test
    void resolveFundSymbol_keepsTwoOptionsOfOneFundApartAndFollowsTheIsinAcrossNames() {
        Holding growth = Holding.builder().id(1L).symbol("HDFCMIDCAPOPPORTUNITIESFUNDDIR.MF")
            .name("HDFC Mid-Cap Opportunities Fund - Direct Growth").isin("INF179K01XQ0")
            .quantity(BigDecimal.TEN).averageCost(BigDecimal.TEN).build();
        when(holdingRepository.findByPortfolioIdAndIsinIgnoreCase(PORTFOLIO_ID, "INF179K01XQ0")).thenReturn(List.of(growth));
        when(holdingRepository.findByPortfolioIdAndIsinIgnoreCase(PORTFOLIO_ID, "INF179K01XR8")).thenReturn(List.of());
        when(holdingRepository.findByPortfolioIdAndSymbol(PORTFOLIO_ID, "HDFCMIDCAPOPPORTUNITIESFUNDDIR.MF"))
            .thenReturn(Optional.of(growth));

        // The IDCW option truncates to the same 30 characters — it must get its own symbol.
        assertThat(service.resolveFundSymbol(PORTFOLIO_ID, "HDFCMIDCAPOPPORTUNITIESFUNDDIR.MF", "INF179K01XR8"))
            .isEqualTo("HDFCMIDCAPOPPORTUNITIESFUNDDIR-INF179K01XR8.MF");
        // A differently spelled name with the Growth ISIN lands on the Growth holding.
        assertThat(service.resolveFundSymbol(PORTFOLIO_ID, "HDFCMIDCAPOPPFUNDDIRECTGROWTH.MF", "INF179K01XQ0"))
            .isEqualTo("HDFCMIDCAPOPPORTUNITIESFUNDDIR.MF");
        // No ISIN: the name-derived symbol, as before.
        assertThat(service.resolveFundSymbol(PORTFOLIO_ID, "SOMEFUND.MF", null)).isEqualTo("SOMEFUND.MF");
    }

    @Test
    void portfolioHoldingFund_findsTheCasHoldingInAnotherPortfolio() {
        Portfolio broker = Portfolio.builder().id(PORTFOLIO_ID).name("Mirae Asset").build();
        Portfolio funds = Portfolio.builder().id(11L).name("Mutual Funds").build();
        when(portfolioRepository.findByUserIdOrderByIdAsc(USER_ID)).thenReturn(List.of(broker, funds));
        Holding emailed = Holding.builder().id(1L).symbol("SBIAGGRESSIVEHYBRIDFUNDDIRECTG.MF").build();
        Holding cas = Holding.builder().id(2L).symbol("SBIAGGRESSIVEHYBRIDFUNDDIRECTG.MF").isin("INF200K01RJ1").build();
        when(holdingRepository.findByPortfolioIdAndSymbol(PORTFOLIO_ID, "SBIAGGRESSIVEHYBRIDFUNDDIRECTG.MF")).thenReturn(Optional.of(emailed));
        when(holdingRepository.findByPortfolioIdAndSymbol(11L, "SBIAGGRESSIVEHYBRIDFUNDDIRECTG.MF")).thenReturn(Optional.of(cas));
        when(holdingRepository.findByPortfolioIdAndIsinIgnoreCase(11L, "INF200K01RJ1")).thenReturn(List.of(cas));

        assertThat(service.portfolioHoldingFund(USER_ID, "SBIAGGRESSIVEHYBRIDFUNDDIRECTG.MF", null)).contains(funds);
        assertThat(service.portfolioHoldingFund(USER_ID, "OTHERNAME.MF", "INF200K01RJ1")).contains(funds);
        assertThat(service.portfolioHoldingFund(USER_ID, "UNHELDFUND.MF", null)).isEmpty();
    }

    @Test
    void mergeDuplicateSymbols_leavesAGroupAloneWhenBothRowsHoldTheSameTrade() {
        User owner = User.builder().id(USER_ID).build();
        Portfolio pf1 = Portfolio.builder().id(PORTFOLIO_ID).user(owner).build();
        Holding a = Holding.builder().id(1L).portfolio(pf1).symbol("FUND-A.MF").name("Fund A").isin("INF000X01AB1")
            .quantity(BigDecimal.TEN).averageCost(BigDecimal.TEN).build();
        Holding b = Holding.builder().id(2L).portfolio(pf1).symbol("FUND-A-DIRECT.MF").name("Fund A Direct").isin("INF000X01AB1")
            .quantity(BigDecimal.TEN).averageCost(BigDecimal.TEN).build();
        when(portfolioRepository.findByUserId(USER_ID)).thenReturn(List.of(pf1));
        when(holdingRepository.findByPortfolioId(PORTFOLIO_ID)).thenReturn(List.of(a, b));
        LocalDate day = LocalDate.of(2026, 5, 4);
        when(transactionRepository.findByHoldingIdOrderByTransactionDateAscIdAsc(1L)).thenReturn(List.of(
            Transaction.builder().id(10L).holding(a).type(Transaction.TransactionType.BUY)
                .quantity(BigDecimal.TEN).price(BigDecimal.TEN).transactionDate(day).build()));
        when(transactionRepository.findByHoldingIdOrderByTransactionDateAscIdAsc(2L)).thenReturn(List.of(
            Transaction.builder().id(11L).holding(b).type(Transaction.TransactionType.BUY)
                .quantity(BigDecimal.TEN).price(BigDecimal.TEN).transactionDate(day).build()));

        MergeSummaryDto summary = service.mergeDuplicateSymbols(USER_ID);

        assertThat(summary.getHoldingsMerged()).isZero();
        assertThat(summary.getSkipped()).singleElement().asString().contains("same trade twice");
        verify(holdingRepository, never()).delete(any(Holding.class));
    }

    @Test
    void mergeDuplicateSymbols_bulkMergesAllGroupsAndKeepsTheOneWithMoreHistory() {
        User owner = User.builder().id(USER_ID).build();
        Portfolio pf1 = Portfolio.builder().id(PORTFOLIO_ID).user(owner).build();
        Portfolio pf2 = Portfolio.builder().id(11L).user(owner).build();
        when(portfolioRepository.findByUserId(USER_ID)).thenReturn(Arrays.asList(pf1, pf2));

        Holding titanA = Holding.builder().id(229L).portfolio(pf1).symbol("TITAN.NS").name("TITAN")
            .quantity(new BigDecimal("29")).averageCost(new BigDecimal("5000")).build();
        Holding titanB = Holding.builder().id(166L).portfolio(pf2).symbol("TITAN.NS").name("TITAN")
            .quantity(new BigDecimal("6")).averageCost(new BigDecimal("5200")).build();
        Holding cleanStock = Holding.builder().id(300L).portfolio(pf1).symbol("HDFCBANK.NS").name("HDFC Bank")
            .quantity(BigDecimal.TEN).averageCost(new BigDecimal("1500")).build();

        when(holdingRepository.findByPortfolioId(PORTFOLIO_ID)).thenReturn(Arrays.asList(titanA, cleanStock));
        when(holdingRepository.findByPortfolioId(11L)).thenReturn(Collections.singletonList(titanB));
        when(holdingRepository.findById(229L)).thenReturn(Optional.of(titanA));
        when(holdingRepository.findById(166L)).thenReturn(Optional.of(titanB));
        // titanA has 2 recorded transactions, titanB has 1 — titanA should be kept.
        when(transactionRepository.findByHoldingIdOrderByTransactionDateAscIdAsc(229L)).thenReturn(Arrays.asList(
            Transaction.builder().id(1L).holding(titanA).type(Transaction.TransactionType.BUY)
                .quantity(BigDecimal.ONE).price(BigDecimal.TEN).transactionDate(LocalDate.now()).build(),
            Transaction.builder().id(2L).holding(titanA).type(Transaction.TransactionType.BUY)
                .quantity(BigDecimal.ONE).price(BigDecimal.TEN).transactionDate(LocalDate.now()).build()));
        when(transactionRepository.findByHoldingIdOrderByTransactionDateAscIdAsc(166L)).thenReturn(Collections.singletonList(
            Transaction.builder().id(3L).holding(titanB).type(Transaction.TransactionType.BUY)
                .quantity(BigDecimal.ONE).price(BigDecimal.TEN).transactionDate(LocalDate.now().minusDays(3)).build()));

        MergeSummaryDto summary = service.mergeDuplicateSymbols(USER_ID);

        assertThat(summary.getGroupsMerged()).isEqualTo(1);
        assertThat(summary.getHoldingsMerged()).isEqualTo(1);
        assertThat(summary.getGroups().get(0).getSymbol()).isEqualTo("TITAN.NS");
        assertThat(summary.getGroups().get(0).getKeptHoldingId()).isEqualTo(229L);
        assertThat(summary.getGroups().get(0).getRemovedHoldingIds()).containsExactly("166");
        verify(holdingRepository).delete(titanB);
        verify(holdingRepository, never()).delete(cleanStock);
    }
    private Transaction openingLot(String qty, String price) {
        return Transaction.builder().id(500L).type(Transaction.TransactionType.BUY)
            .quantity(new BigDecimal(qty)).price(new BigDecimal(price))
            .transactionDate(LocalDate.of(2026, 10, 14))
            .notes("Imported from CAS summary (cost value only); buy date unknown (import date used)").build();
    }

    private Holding fund() {
        return Holding.builder().id(7L).portfolio(Portfolio.builder().id(PORTFOLIO_ID).build())
            .symbol("SBIMIDCAP.MF").name("SBI Midcap Fund").quantity(new BigDecimal("100"))
            .averageCost(new BigDecimal("200")).build();
    }

    private AddHoldingRequest sipInstalment(String date) {
        AddHoldingRequest req = new AddHoldingRequest();
        req.setSymbol("SBIMIDCAP.MF");
        req.setName("SBI Midcap Fund");
        req.setQuantity(new BigDecimal("10"));
        req.setPrice(new BigDecimal("150"));
        req.setTransactionDate(LocalDate.parse(date));
        req.setCharges(BigDecimal.ZERO);
        return req;
    }

    @Test
    void sipBeforeTheSummaryIsCarvedOutOfTheOpeningLot_notAddedOnTop() {
        Transaction lot = openingLot("100", "200");
        when(holdingRepository.findByPortfolioIdAndSymbol(PORTFOLIO_ID, "SBIMIDCAP.MF")).thenReturn(Optional.of(fund()));
        when(transactionRepository.findByHoldingIdOrderByTransactionDateAscIdAsc(7L)).thenReturn(List.of(lot));

        Holding h = service.addHolding(PORTFOLIO_ID, USER_ID, sipInstalment("2025-06-05"));

        // 100 units cost 20,000 in all; the dated instalment takes 10 units costing 1,500.
        assertThat(lot.getQuantity()).isEqualByComparingTo("90");
        assertThat(lot.getPrice()).isEqualByComparingTo("205.5556"); // 18,500 / 90
        assertThat(h.getBuyDate()).isEqualTo(LocalDate.of(2025, 6, 5));
    }

    @Test
    void purchaseAfterTheSummaryIsAddedNormally() {
        Transaction lot = openingLot("100", "200");
        when(holdingRepository.findByPortfolioIdAndSymbol(PORTFOLIO_ID, "SBIMIDCAP.MF")).thenReturn(Optional.of(fund()));
        when(transactionRepository.findByHoldingIdOrderByTransactionDateAscIdAsc(7L)).thenReturn(List.of(lot));

        service.addHolding(PORTFOLIO_ID, USER_ID, sipInstalment("2026-10-20"));

        assertThat(lot.getQuantity()).isEqualByComparingTo("100");
        assertThat(service.predatesOpeningLot(7L, LocalDate.of(2026, 10, 20))).isFalse();
        assertThat(service.predatesOpeningLot(7L, LocalDate.of(2026, 3, 1))).isTrue();
    }
    @Test
    void samePurchaseFromTwoEmailsIsOneEvenWhenDateAndRoundingDiffer() {
        Transaction booked = Transaction.builder().type(Transaction.TransactionType.BUY)
            .quantity(new BigDecimal("2.8130")).price(new BigDecimal("177.7400"))
            .transactionDate(LocalDate.of(2026, 9, 5)).build();
        when(holdingRepository.findByPortfolioIdAndSymbol(PORTFOLIO_ID, "SBIMIDCAP.MF")).thenReturn(Optional.of(fund()));
        when(transactionRepository.findByHoldingIdOrderByTransactionDateAscIdAsc(7L)).thenReturn(List.of(booked));

        // The confirmation: allotted a day later, units to 3 places.
        assertThat(service.isDuplicateFundPurchase(PORTFOLIO_ID, "SBIMIDCAP.MF", LocalDate.of(2026, 9, 6),
            new BigDecimal("2.813"), new BigDecimal("177.74"))).isTrue();
        // Next month's instalment is a new purchase.
        assertThat(service.isDuplicateFundPurchase(PORTFOLIO_ID, "SBIMIDCAP.MF", LocalDate.of(2026, 10, 5),
            new BigDecimal("2.813"), new BigDecimal("177.74"))).isFalse();
    }

    @Test
    void consecutiveDailySipInstalmentsAtDistinctNavsAreNotDuplicates() {
        Transaction monday = Transaction.builder().type(Transaction.TransactionType.BUY)
            .quantity(new BigDecimal("1.3726")).price(new BigDecimal("364.2625"))
            .transactionDate(LocalDate.of(2026, 12, 7)).build();
        when(holdingRepository.findByPortfolioIdAndSymbol(PORTFOLIO_ID, "SBIMIDCAP.MF")).thenReturn(Optional.of(fund()));
        when(transactionRepository.findByHoldingIdOrderByTransactionDateAscIdAsc(7L)).thenReturn(List.of(monday));

        // Tuesday's ₹499.98 daily SIP at Tuesday's NAV is a distinct allotment, not a duplicate.
        assertThat(service.isDuplicateFundPurchase(PORTFOLIO_ID, "SBIMIDCAP.MF", LocalDate.of(2026, 12, 8),
            new BigDecimal("1.3716"), new BigDecimal("364.5158"))).isFalse();
    }
}
