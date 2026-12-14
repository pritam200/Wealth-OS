package com.marketai.reconciliation.check;

import com.marketai.gmail.entity.DepositoryMovement;
import com.marketai.gmail.repository.DepositoryMovementRepository;
import com.marketai.portfolio.entity.Holding;
import com.marketai.portfolio.entity.Portfolio;
import com.marketai.portfolio.entity.Transaction;
import com.marketai.portfolio.repository.HoldingRepository;
import com.marketai.portfolio.repository.PortfolioRepository;
import com.marketai.portfolio.repository.TransactionRepository;
import com.marketai.reconciliation.dto.ReconciliationIssue;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.*;

class DepositoryMovementCheckTest {

    private static final Long USER = 2L;
    private static final LocalDate D = LocalDate.of(2026, 10, 6);

    private final List<DepositoryMovement> movements = new ArrayList<>();
    private final List<Transaction> trades = new ArrayList<>();
    private DepositoryMovementCheck check;
    private Holding lt;

    @BeforeEach
    void setup() {
        DepositoryMovementRepository mr = mock(DepositoryMovementRepository.class);
        PortfolioRepository pr = mock(PortfolioRepository.class);
        HoldingRepository hr = mock(HoldingRepository.class);
        TransactionRepository tr = mock(TransactionRepository.class);
        when(mr.findByUserIdOrderByMovedAtAsc(USER)).thenReturn(movements);
        when(pr.findByUserId(USER)).thenReturn(List.of(Portfolio.builder().id(1L).name("mStock").build()));
        lt = Holding.builder().id(7L).symbol("LT").name("Larsen & Toubro Ltd").quantity(BigDecimal.TEN).build();   // no ISIN: matched by name
        when(hr.findByPortfolioId(1L)).thenReturn(List.of(lt));
        when(tr.findByHoldingIdInOrderByTransactionDateAscIdAsc(anyList())).thenReturn(trades);
        check = new DepositoryMovementCheck(mr, pr, hr, tr);
    }

    private void moved(long id, String isin, String name, String qty, boolean credit, LocalDate on, String msg) {
        movements.add(DepositoryMovement.builder().id(id).userId(USER).gmailMessageId(msg).rowNo(1).accountSuffix("5678")
            .isin(isin).companyName(name).quantity(new BigDecimal(qty)).credit(credit).movedAt(on.atTime(11, 0)).build());
    }

    private void traded(Transaction.TransactionType type, String qty, LocalDate on) {
        trades.add(Transaction.builder().holding(lt).type(type).quantity(new BigDecimal(qty)).transactionDate(on).build());
    }

    @Test
    @DisplayName("a day's credits explained by the purchases before it pass; a resent row counts once")
    void explainedMovementsPass() {
        moved(1, "INE018A01030", "LARSEN & TOUBRO LIMITED-EQUITY SHARES OF RS.2/- EACH", "4", true, D, "a");
        moved(2, "INE018A01030", "LARSEN & TOUBRO LIMITED-EQUITY SHARES OF RS.2/- EACH", "4", true, D, "b");
        traded(Transaction.TransactionType.BUY, "1", D.minusDays(1));
        traded(Transaction.TransactionType.BUY, "3", D.minusDays(1));
        assertThat(check.run(USER)).isEmpty();
    }

    @Test
    @DisplayName("a debit with no sale on record, and a credit only partly booked, are reported")
    void unexplainedMovementsReported() {
        moved(1, "INE018A01030", "LARSEN & TOUBRO LIMITED-EQUITY SHARES OF RS.2/- EACH", "5", false, D, "a");
        moved(2, "INE018A01030", "LARSEN & TOUBRO LIMITED-EQUITY SHARES OF RS.2/- EACH", "10", true, D.minusDays(3), "b");
        traded(Transaction.TransactionType.BUY, "4", D.minusDays(4));
        traded(Transaction.TransactionType.SELL, "5", D.minusDays(9));   // too long before to be this debit
        List<ReconciliationIssue> issues = check.run(USER);
        assertThat(issues).extracting(ReconciliationIssue::getType)
            .containsExactlyInAnyOrder("DEPOSITORY_MOVEMENT_UNBOOKED", "DEPOSITORY_MOVEMENT_PART_BOOKED");
        assertThat(issues).extracting(ReconciliationIssue::getReferenceId).containsExactlyInAnyOrder(1L, 2L);
    }

    @Test
    @DisplayName("a security no holding is, is reported with the depository's own name")
    void unknownSecurity() {
        moved(1, "INE009A01021", "INFOSYS LIMITED-EQUITY SHARES OF RS.5/- EACH", "10", true, D, "a");
        List<ReconciliationIssue> issues = check.run(USER);
        assertThat(issues).hasSize(1);
        assertThat(issues.get(0).getDescription()).startsWith("INFOSYS LIMITED").contains("No holding in your portfolio");
    }

    @Test
    @DisplayName("a movement on or before the broker statement a portfolio was reset to is already in its quantities")
    void movementsCoveredByAStatementReset() {
        Portfolio reset = Portfolio.builder().id(1L).sharesAsOf(LocalDate.of(2026, 10, 27)).build();
        Portfolio other = Portfolio.builder().id(2L).build();
        Holding inReset = Holding.builder().id(10L).portfolio(reset).symbol("LT").build();
        Holding elsewhere = Holding.builder().id(11L).portfolio(other).symbol("LT").build();
        var before = new DepositoryMovementCheck.Day("INE018A01030", "LT", true, LocalDate.of(2026, 10, 21), BigDecimal.ONE, 1L);
        var after = new DepositoryMovementCheck.Day("INE018A01030", "LT", true, LocalDate.of(2026, 10, 28), BigDecimal.ONE, 2L);
        var asOf = java.util.Map.of(1L, reset.getSharesAsOf());

        assertThat(DepositoryMovementCheck.reflectedInStatement(before, List.of(inReset), asOf, reset.getSharesAsOf())).isTrue();
        assertThat(DepositoryMovementCheck.reflectedInStatement(after, List.of(inReset), asOf, reset.getSharesAsOf())).isFalse();
        assertThat(DepositoryMovementCheck.reflectedInStatement(before, List.of(inReset, elsewhere), asOf, reset.getSharesAsOf())).isFalse();
        assertThat(DepositoryMovementCheck.reflectedInStatement(before, List.of(), asOf, reset.getSharesAsOf())).isTrue();
        assertThat(DepositoryMovementCheck.reflectedInStatement(before, List.of(), java.util.Map.of(), null)).isFalse();
    }

    @Test
    @DisplayName("ISIN-less holding matches by company-key prefix (BPCL) and shared base symbol (GROWW -> GROWW-BL.NS)")
    void isinlessHoldingsMatchByPrefixAndBaseSymbol() {
        Portfolio p = Portfolio.builder().id(1L).name("mStock").build();
        Holding bpcl = Holding.builder().id(4L).portfolio(p).symbol("BPCL").name("Bharat Petroleum").quantity(BigDecimal.ZERO).build();
        Holding groww = Holding.builder().id(12L).portfolio(p).symbol("GROWW").name("Groww").quantity(BigDecimal.ZERO).build();
        Holding growwBl = Holding.builder().id(139L).portfolio(p).symbol("GROWW-BL.NS").name("Billionbrains Garage Ventures Ltd")
            .isin("INE0HOQ01053").quantity(BigDecimal.TEN).build();

        DepositoryMovementRepository mr = mock(DepositoryMovementRepository.class);
        PortfolioRepository pr = mock(PortfolioRepository.class);
        HoldingRepository hr = mock(HoldingRepository.class);
        TransactionRepository tr = mock(TransactionRepository.class);
        when(pr.findByUserId(USER)).thenReturn(List.of(p));
        when(hr.findByPortfolioId(1L)).thenReturn(List.of(bpcl, groww, growwBl));
        when(mr.findByUserIdOrderByMovedAtAsc(USER)).thenReturn(List.of(
            DepositoryMovement.builder().id(432L).userId(USER).gmailMessageId("m1").rowNo(1).accountSuffix("5678")
                .isin("INE029A01011").companyName("BHARAT PETROLEUM CORPORATION LIMITED").quantity(new BigDecimal("25"))
                .credit(false).movedAt(LocalDate.of(2026, 11, 12).atTime(18, 0)).build(),
            DepositoryMovement.builder().id(416L).userId(USER).gmailMessageId("m2").rowNo(1).accountSuffix("5678")
                .isin("INE0HOQ01053").companyName("BILLIONBRAINS GARAGE VENTURES LIMITED").quantity(new BigDecimal("60"))
                .credit(false).movedAt(LocalDate.of(2026, 11, 3).atTime(18, 0)).build()
        ));
        when(tr.findByHoldingIdInOrderByTransactionDateAscIdAsc(anyList())).thenReturn(List.of(
            Transaction.builder().holding(bpcl).type(Transaction.TransactionType.SELL).quantity(new BigDecimal("25"))
                .transactionDate(LocalDate.of(2026, 11, 11)).build(),
            Transaction.builder().holding(groww).type(Transaction.TransactionType.SELL).quantity(new BigDecimal("60"))
                .transactionDate(LocalDate.of(2026, 11, 2)).build()
        ));

        DepositoryMovementCheck c = new DepositoryMovementCheck(mr, pr, hr, tr);
        assertThat(c.run(USER)).isEmpty();
    }

    @Test
    @DisplayName("T+1/T+2 depository debit of a trade executed on sharesAsOf is closed when the contract-note event exists")
    void settlementWithinTwoDaysOfStatementResetIsClosed() throws Exception {
        LocalDate resetDate = LocalDate.of(2026, 10, 27);
        Portfolio p = Portfolio.builder().id(25L).name("mStock").sharesAsOf(resetDate).build();
        Holding hal = Holding.builder().id(60L).portfolio(p).symbol("HAL.NS").name("Hindustan Aeronautics Ltd")
            .isin("INE066F01020").quantity(new BigDecimal("10")).build();

        DepositoryMovementRepository mr = mock(DepositoryMovementRepository.class);
        PortfolioRepository pr = mock(PortfolioRepository.class);
        HoldingRepository hr = mock(HoldingRepository.class);
        TransactionRepository tr = mock(TransactionRepository.class);
        var evRepo = mock(com.marketai.gmail.ledger.EmailFinancialEventRepository.class);

        when(pr.findByUserId(USER)).thenReturn(List.of(p));
        when(hr.findByPortfolioId(25L)).thenReturn(List.of(hal));
        when(tr.findByHoldingIdInOrderByTransactionDateAscIdAsc(anyList())).thenReturn(List.of());
        when(mr.findByUserIdOrderByMovedAtAsc(USER)).thenReturn(List.of(
            DepositoryMovement.builder().id(414L).userId(USER).gmailMessageId("m-hal").rowNo(1).accountSuffix("5678")
                .isin("INE066F01020").companyName("HINDUSTAN AERONAUTICS LIMITED").quantity(new BigDecimal("12"))
                .credit(false).movedAt(LocalDate.of(2026, 10, 29).atTime(18, 0)).build()
        ));
        when(evRepo.findByUserIdAndEventTypeInAndEventDateBetweenOrderByEventDateAscIdAsc(
            eq(USER), eq(List.of("EQUITY/SELL")), any(LocalDate.class), eq(resetDate)))
            .thenReturn(List.of(
                com.marketai.gmail.ledger.EmailFinancialEvent.builder()
                    .id(1290L).userId(USER).eventType("EQUITY/SELL").eventDate(resetDate)
                    .instrument("HINDUSTAN AERONAUTICS LIMITED")
                    .evidence("NSE - M HINDUSTAN AERONAUTICS LIMITED SELL 12 4350.0000")
                    .build()
            ));

        DepositoryMovementCheck c = new DepositoryMovementCheck(mr, pr, hr, tr);
        var field = DepositoryMovementCheck.class.getDeclaredField("eventRepository");
        field.setAccessible(true);
        field.set(c, evRepo);

        assertThat(c.run(USER)).isEmpty();
    }
}
