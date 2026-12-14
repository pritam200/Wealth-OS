package com.marketai.reconciliation.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.marketai.portfolio.entity.Holding;
import com.marketai.portfolio.entity.Portfolio;
import com.marketai.portfolio.entity.Transaction;
import com.marketai.portfolio.repository.HoldingRepository;
import com.marketai.portfolio.repository.PortfolioRepository;
import com.marketai.portfolio.repository.TransactionRepository;
import com.marketai.reconciliation.check.BrokerStatementDifferenceCheck;
import com.marketai.reconciliation.dto.ReconciliationIssue;
import com.marketai.reconciliation.entity.BrokerHoldingsSnapshot;
import com.marketai.reconciliation.repository.BrokerHoldingsSnapshotRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.*;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.*;

class BrokerStatementResetTest {

    static final String CSV = """
        CLIENT NAME,TEST
        EQUITY
        Scrip Name,Total Qty,Avg. Buy Price,Invested Value,Previous Close,Current Value
        HEROMOTOCO,0,5082.63,0.00,5199.00,0.00
        HEROMOTORS,750,127.90,95925.00,105.69,79267.50
        RELIANCE,79,1257.34,99329.86,1201.80,94942.20
        BPCL,25,309.00,7725.00,290.40,7260.00

        TOTAL,,,202979.86,,181469.70
        MUTUAL FUND
        Scrip Name,Total Qty,Avg. Buy Price,Invested Value
        Some Fund,943,2119.93,1999899.52
        """;

    private static final Long USER = 2L, PF = 1L;
    private static final LocalDate AS_OF = LocalDate.of(2026, 10, 27);

    private final Map<Long, Holding> holdings = new LinkedHashMap<>();
    private HoldingRepository holdingRepo;
    private TransactionRepository transactionRepo;
    private BrokerHoldingsSnapshotRepository snapshotRepo;
    private PortfolioRepository portfolioRepo;
    private BrokerStatementResetService service;
    private BrokerStatementDifferenceCheck check;
    private Portfolio portfolio;

    @Test
    @DisplayName("the equity table is read and checked against its own TOTAL; the fund table is left out")
    void readsTheEquityTable() {
        var rows = BrokerHoldingsStatement.parseCsv(CSV);
        assertThat(rows).extracting(BrokerHoldingsStatement.Row::symbol).containsExactly("HEROMOTOCO", "HEROMOTORS", "RELIANCE", "BPCL");
        assertThatThrownBy(() -> BrokerHoldingsStatement.parseCsv(CSV.replace("750,127.90", "760,127.90")))
            .hasMessageContaining("HEROMOTORS");
        assertThatThrownBy(() -> BrokerHoldingsStatement.parseCsv(CSV.replace("202979.86", "212979.86")))
            .hasMessageContaining("TOTAL");
    }

    @BeforeEach
    void setup() {
        portfolio = Portfolio.builder().id(PF).name("Mirae Asset").build();
        portfolioRepo = mock(PortfolioRepository.class);
        when(portfolioRepo.findByIdAndUserId(PF, USER)).thenReturn(Optional.of(portfolio));
        when(portfolioRepo.findByUserId(USER)).thenReturn(List.of(portfolio));

        holdingRepo = mock(HoldingRepository.class);
        when(holdingRepo.findByPortfolioId(PF)).thenAnswer(i -> new ArrayList<>(holdings.values()));

        transactionRepo = mock(TransactionRepository.class);
        snapshotRepo = mock(BrokerHoldingsSnapshotRepository.class);

        ObjectMapper json = new ObjectMapper();
        BrokerStatementDiffService diff = new BrokerStatementDiffService(holdingRepo, json);
        service = new BrokerStatementResetService(portfolioRepo, snapshotRepo, diff);
        check = new BrokerStatementDifferenceCheck(portfolioRepo, snapshotRepo, diff);

        // Holdings as the app has them: a misnamed listing, a duplicate of RELIANCE, a quantity
        // the statement disagrees with, and one that matches.
        holding(15, "HEROMOTOCO", 14, "5459.97");
        holding(16, "HEROMOTORS", 50, "155.33");
        holding(33, "RELIANCE", 79, "1257.34");
        holding(107, "RELIANCE.NS", 20, "1169.40");
        holding(40, "BPCL", 25, "309.00");
        holding(115, "SOMEFUND.MF", 121, "90.17");
    }

    private void holding(long id, String symbol, int qty, String avg) {
        Holding h = Holding.builder().id(id).portfolio(portfolio).symbol(symbol).name(symbol)
            .quantity(BigDecimal.valueOf(qty)).averageCost(new BigDecimal(avg)).build();
        holdings.put(id, h);
        portfolio.getHoldings().add(h);
    }

    private static List<BrokerHoldingsStatement.Row> statement() {
        return List.of(
            new BrokerHoldingsStatement.Row("HEROMOTORS", new BigDecimal("750"), new BigDecimal("127.90"), new BigDecimal("105.69")),
            new BrokerHoldingsStatement.Row("RELIANCE", new BigDecimal("79"), new BigDecimal("1257.34"), new BigDecimal("1201.80")),
            new BrokerHoldingsStatement.Row("BPCL", new BigDecimal("25"), new BigDecimal("309.00"), new BigDecimal("290.40")),
            new BrokerHoldingsStatement.Row("INFY", new BigDecimal("10"), new BigDecimal("1500.00"), new BigDecimal("1620.00")));
    }

    private Map<String, BrokerStatementDiffService.Status> statusBySymbol(BrokerStatementResetService.Preview p) {
        Map<String, BrokerStatementDiffService.Status> out = new LinkedHashMap<>();
        p.getLines().forEach(l -> out.put(l.getSymbol(), l.getStatus()));
        return out;
    }

    @Test
    @DisplayName("preview classifies each share: missing in app, missing in statement, quantity mismatch, match")
    void previewClassifiesDifferences() {
        var preview = service.preview(USER, PF, AS_OF, statement());

        assertThat(statusBySymbol(preview)).containsEntry("HEROMOTOCO", BrokerStatementDiffService.Status.MISSING_IN_STATEMENT)
            .containsEntry("HEROMOTORS", BrokerStatementDiffService.Status.QTY_MISMATCH)
            .containsEntry("RELIANCE", BrokerStatementDiffService.Status.QTY_MISMATCH)
            .containsEntry("BPCL", BrokerStatementDiffService.Status.MATCH)
            .containsEntry("INFY", BrokerStatementDiffService.Status.MISSING_IN_APP);
        assertThat(preview.getMatching()).isEqualTo(1);
        assertThat(preview.getDifferences()).isEqualTo(4);
        assertThat(preview.getDuplicateListings()).isEqualTo(1);
        assertThat(preview.getLines().stream().filter(l -> l.getSymbol().equals("RELIANCE")).findFirst().orElseThrow()
            .getDuplicateListings()).containsExactly("RELIANCE.NS");
    }

    @Test
    @DisplayName("preview and apply never touch holdings or trades, and apply saves the statement")
    void applyChangesNoLedgerRows() {
        service.preview(USER, PF, AS_OF, statement());
        verifyNoInteractions(transactionRepo);
        verify(holdingRepo, never()).save(any());
        verify(holdingRepo, never()).delete(any());
        verifyNoInteractions(snapshotRepo);

        service.apply(USER, PF, AS_OF, statement());

        verify(transactionRepo, never()).save(any(Transaction.class));
        verify(transactionRepo, never()).delete(any(Transaction.class));
        verify(holdingRepo, never()).save(any());
        verify(holdingRepo, never()).delete(any());
        assertThat(holdings.keySet()).containsExactlyInAnyOrder(15L, 16L, 33L, 107L, 40L, 115L);
        assertThat(holdings.get(33L).getQuantity()).isEqualByComparingTo("79");

        ArgumentCaptor<BrokerHoldingsSnapshot> saved = ArgumentCaptor.forClass(BrokerHoldingsSnapshot.class);
        verify(snapshotRepo).save(saved.capture());
        assertThat(saved.getValue().getAsOf()).isEqualTo(AS_OF);
        assertThat(saved.getValue().getPortfolioId()).isEqualTo(PF);
        assertThat(saved.getValue().getRowsJson()).contains("HEROMOTORS").contains("INFY");
    }

    @Test
    @DisplayName("the check lists each difference from the saved statement and nothing when none was saved")
    void checkReportsDifferencesFromTheSnapshot() throws Exception {
        assertThat(check.run(USER)).isEmpty();

        ObjectMapper json = new ObjectMapper();
        when(snapshotRepo.findFirstByUserIdAndPortfolioIdOrderByAsOfDescIdDesc(USER, PF)).thenReturn(Optional.of(
            BrokerHoldingsSnapshot.builder().id(9L).userId(USER).portfolioId(PF).asOf(AS_OF)
                .rowsJson(json.writeValueAsString(statement())).build()));

        List<ReconciliationIssue> issues = check.run(USER);
        assertThat(issues).extracting(ReconciliationIssue::getType)
            .containsExactlyInAnyOrder("MISSING_IN_APP", "MISSING_IN_STATEMENT", "QTY_MISMATCH", "QTY_MISMATCH", "DUPLICATE_LISTING");
        assertThat(issues).allSatisfy(i -> assertThat(i.getCheckId()).isEqualTo(BrokerStatementDifferenceCheck.ID));
        assertThat(issues.stream().filter(i -> i.getType().equals("MISSING_IN_APP")).findFirst().orElseThrow().getReferenceId()).isNull();
        assertThat(issues.stream().filter(i -> i.getType().equals("MISSING_IN_APP")).findFirst().orElseThrow().getDescription())
            .contains("INFY").contains("2026-10-27");
    }

    @Test
    @DisplayName("a statement dated in the future, or listing a share twice, is refused")
    void refusesFutureDateAndDuplicateListing() {
        assertThatThrownBy(() -> service.preview(USER, PF, LocalDate.now().plusDays(3), statement()))
            .isInstanceOf(ResponseStatusException.class).hasMessageContaining("future");
        var twice = new ArrayList<>(statement());
        twice.add(new BrokerHoldingsStatement.Row("RELIANCE.NS", BigDecimal.ONE, BigDecimal.ONE, BigDecimal.ONE));
        assertThatThrownBy(() -> service.apply(USER, PF, AS_OF, twice))
            .isInstanceOf(ResponseStatusException.class).hasMessageContaining("listed twice");
        verifyNoInteractions(snapshotRepo);
    }
}
