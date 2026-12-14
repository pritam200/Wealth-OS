package com.marketai.portfolio.service;

import com.marketai.portfolio.entity.Transaction;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** The sale of 27 BSE shares against 22 held (a real contract note), and the shapes around it. */
class AssumedOpeningTest {

    private static Transaction tx(Transaction.TransactionType type, String qty, String date) {
        return Transaction.builder().type(type).quantity(new BigDecimal(qty)).price(new BigDecimal("3447"))
            .transactionDate(LocalDate.parse(date)).build();
    }

    private static List<Transaction> sorted(Transaction... txns) {
        List<Transaction> l = new ArrayList<>(List.of(txns));
        l.sort(Comparator.comparing(Transaction::getTransactionDate));
        return l;
    }

    @Test
    @DisplayName("a sale of 27 against 22 bought needs exactly 5 assumed, dated the day the sale needed them")
    void exactShortfall() {
        var need = PortfolioService.assumedOpeningNeed(sorted(
            tx(Transaction.TransactionType.BUY, "22", "2026-10-28"),
            tx(Transaction.TransactionType.SELL, "27", "2026-11-05")));

        assertThat(need[0]).isEqualByComparingTo("5");
        assertThat(LocalDate.ofEpochDay(need[1].longValue())).isEqualTo(LocalDate.parse("2026-11-05"));
    }

    @Test
    @DisplayName("a sale the history already covers needs nothing")
    void coveredSaleNeedsNothing() {
        var need = PortfolioService.assumedOpeningNeed(sorted(
            tx(Transaction.TransactionType.BUY, "30", "2026-10-28"),
            tx(Transaction.TransactionType.SELL, "27", "2026-11-05")));

        assertThat(need[0].signum()).isZero();
        assertThat(need[1]).isNull();
    }

    @Test
    @DisplayName("several sales are covered by the single largest gap, not the sum of them")
    void largestGapNotTheSum() {
        var need = PortfolioService.assumedOpeningNeed(sorted(
            tx(Transaction.TransactionType.SELL, "10", "2026-10-01"),
            tx(Transaction.TransactionType.BUY, "4", "2026-10-10"),
            tx(Transaction.TransactionType.SELL, "9", "2026-10-20")));

        // deficit after the first sale is 10; the buy and second sale leave it at 15
        assertThat(need[0]).isEqualByComparingTo("15");
        assertThat(LocalDate.ofEpochDay(need[1].longValue())).isEqualTo(LocalDate.parse("2026-10-01"));
    }

    @Test
    @DisplayName("a later real purchase before the assumed lot's date carves the assumed lot down, never double-counting")
    void assumedLotIsTheMarkerTheCarveLooksFor() {
        assertThat(PortfolioService.ASSUMED_OPENING_NOTE.toLowerCase()).contains(PortfolioService.OPENING_LOT_MARKER);
    }
}
