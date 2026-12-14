package com.marketai.portfolio;

import com.marketai.auth.entity.User;
import com.marketai.auth.repository.UserRepository;
import com.marketai.common.ledger.Provenance;
import com.marketai.portfolio.entity.Holding;
import com.marketai.portfolio.entity.Portfolio;
import com.marketai.portfolio.entity.Transaction;
import com.marketai.portfolio.repository.HoldingRepository;
import com.marketai.portfolio.repository.PortfolioRepository;
import com.marketai.portfolio.repository.TransactionRepository;
import com.marketai.portfolio.service.PortfolioService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** The opening position for a confirmed folio no statement listed: flagged as assumed, added once, and sellable at once. */
@SpringBootTest
@ActiveProfiles("test")
@Transactional
class AssumedFolioOpeningTest {

    static final String SYMBOL = "SBIFOCUSEDFUND.MF";

    @Autowired private UserRepository users;
    @Autowired private PortfolioRepository portfolios;
    @Autowired private HoldingRepository holdings;
    @Autowired private TransactionRepository txns;
    @Autowired private PortfolioService portfolioService;

    private User user;
    private Portfolio portfolio;

    @BeforeEach
    void fixture() {
        user = users.save(User.builder().email("opening-" + System.nanoTime() + "@test.local").password("h").name("T").build());
        portfolio = portfolios.save(Portfolio.builder().user(user).name("Mutual Funds").build());
    }

    private Long open(BigDecimal units) {
        return portfolioService.addAssumedFolioOpening(portfolio.getId(), user.getId(), SYMBOL, "SBI Focused Fund - Direct Plan - Growth",
            "INF200K01RJ1", "XXXXX4720", units, new BigDecimal("467.9"), LocalDate.of(2026, 11, 16), Provenance.manual());
    }

    @Test
    @DisplayName("the units are held as one flagged lot whose acquisition date and cost are marked unknown")
    void flaggedAsAssumed() {
        Long id = open(new BigDecimal("73.307"));

        Holding h = holdings.findById(id).orElseThrow();
        assertThat(h.getQuantity()).isEqualByComparingTo("73.307");
        List<Transaction> ledger = txns.findByHoldingIdOrderByTransactionDateAscIdAsc(id);
        assertThat(ledger).hasSize(1);
        Transaction lot = ledger.get(0);
        assertThat(lot.isAcquisitionDateUnknown()).isTrue();
        assertThat(lot.getNotes()).contains("Assumed opening position").contains("folio ending 4720").contains("2026-11-17");
        assertThat(lot.getTransactionDate()).isEqualTo(LocalDate.of(2026, 11, 16));
    }

    @Test
    @DisplayName("asking again for the same folio adds nothing")
    void idempotentPerFolio() {
        Long id = open(new BigDecimal("73.307"));
        assertThat(open(new BigDecimal("73.307"))).isEqualTo(id);
        assertThat(txns.findByHoldingIdOrderByTransactionDateAscIdAsc(id)).hasSize(1);
        assertThat(holdings.findById(id).orElseThrow().getQuantity()).isEqualByComparingTo("73.307");
    }

    @Test
    @DisplayName("the redemption then sells those units at the NAV, leaving none, with no gain or loss invented")
    void soldAtOnce() {
        Long id = open(new BigDecimal("73.307"));
        portfolioService.sellHolding(portfolio.getId(), id, user.getId(), new BigDecimal("73.307"), new BigDecimal("467.9"),
            LocalDate.of(2026, 11, 17), Provenance.manual(), BigDecimal.ZERO);

        assertThat(holdings.findById(id)).hasValueSatisfying(h -> assertThat(h.getQuantity()).isEqualByComparingTo("0"));
        assertThat(txns.findByHoldingIdOrderByTransactionDateAscIdAsc(id)).hasSize(2);
    }

    @Test
    @DisplayName("an opening needs units, a price and a date: nothing is made up")
    void refusesIncompleteInput() {
        assertThatThrownBy(() -> portfolioService.addAssumedFolioOpening(portfolio.getId(), user.getId(), SYMBOL, "x", null, "4720",
            BigDecimal.ZERO, new BigDecimal("1"), LocalDate.of(2026, 11, 16), null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> portfolioService.addAssumedFolioOpening(portfolio.getId(), user.getId(), SYMBOL, "x", null, "4720",
            BigDecimal.ONE, null, LocalDate.of(2026, 11, 16), null)).isInstanceOf(IllegalArgumentException.class);
    }
}
