package com.marketai.portfolio;

import com.marketai.auth.entity.User;
import com.marketai.auth.repository.UserRepository;
import com.marketai.common.ledger.Provenance;
import com.marketai.portfolio.dto.AddHoldingRequest;
import com.marketai.portfolio.entity.Holding;
import com.marketai.portfolio.entity.Portfolio;
import com.marketai.portfolio.entity.Transaction;
import com.marketai.portfolio.repository.HoldingRepository;
import com.marketai.portfolio.repository.PortfolioRepository;
import com.marketai.portfolio.repository.TransactionRepository;
import com.marketai.portfolio.service.PortfolioService;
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

/** The BSE sale of 27 shares against 22 bought (a real contract note): booked once, flagged, and never negative. */
@SpringBootTest
@ActiveProfiles("test")
@Transactional
class AssumedOpeningIntegrationTest {

    @Autowired private UserRepository userRepo;
    @Autowired private PortfolioRepository portfolioRepo;
    @Autowired private HoldingRepository holdingRepo;
    @Autowired private TransactionRepository txnRepo;
    @Autowired private PortfolioService portfolioService;

    private static AddHoldingRequest buy(String qty, String price, LocalDate date) {
        AddHoldingRequest r = new AddHoldingRequest();
        r.setSymbol("BSE.NS");
        r.setName("BSE");
        r.setQuantity(new BigDecimal(qty));
        r.setPrice(new BigDecimal(price));
        r.setTransactionDate(date);
        r.setCharges(BigDecimal.ZERO);
        return r;
    }

    @Test
    @DisplayName("the sale is refused without the assumption, booked with it, and the flagged lot is visible in the ledger")
    void shortSaleBookedAgainstAFlaggedAssumedOpening() {
        User u = userRepo.save(User.builder().email("assumed-" + System.nanoTime() + "@test.local").password("h").name("T").build());
        Portfolio p = portfolioRepo.save(Portfolio.builder().user(u).name("Equities").build());
        Holding h = portfolioService.addHolding(p.getId(), u.getId(), buy("22", "3200", LocalDate.of(2026, 10, 28)));
        LocalDate saleDay = LocalDate.of(2026, 11, 5);

        assertThatThrownBy(() -> portfolioService.sellHolding(p.getId(), h.getId(), u.getId(), new BigDecimal("27"),
            new BigDecimal("3447"), saleDay, Provenance.manual())).hasMessageContaining("only 22");

        BigDecimal assumed = portfolioService.recordAssumedOpening(p.getId(), h.getId(), u.getId(), new BigDecimal("27"),
            new BigDecimal("3447"), saleDay, Provenance.manual());
        portfolioService.sellHolding(p.getId(), h.getId(), u.getId(), new BigDecimal("27"), new BigDecimal("3447"), saleDay,
            Provenance.manual());

        assertThat(assumed).isEqualByComparingTo("5");
        List<Transaction> ledger = txnRepo.findByHoldingIdOrderByTransactionDateAscIdAsc(h.getId());
        Transaction lot = ledger.stream().filter(Transaction::isAcquisitionDateUnknown).findFirst().orElseThrow();
        assertThat(lot.getQuantity()).isEqualByComparingTo("5");
        assertThat(lot.getNotes()).contains("Assumed opening position").contains("buy date unknown");
        assertThat(lot.getTransactionDate()).isEqualTo(saleDay.minusDays(1));
        assertThat(holdingRepo.findById(h.getId()).orElseThrow().getQuantity()).isEqualByComparingTo("0");
    }

    @Test
    @DisplayName("a history that already covers the sale gets no assumption, and asking twice assumes nothing more")
    void coveredOrRepeatedAddsNothing() {
        User u = userRepo.save(User.builder().email("assumed2-" + System.nanoTime() + "@test.local").password("h").name("T").build());
        Portfolio p = portfolioRepo.save(Portfolio.builder().user(u).name("Equities").build());
        Holding h = portfolioService.addHolding(p.getId(), u.getId(), buy("30", "3200", LocalDate.of(2026, 10, 28)));
        LocalDate saleDay = LocalDate.of(2026, 11, 5);

        assertThat(portfolioService.recordAssumedOpening(p.getId(), h.getId(), u.getId(), new BigDecimal("27"),
            new BigDecimal("3447"), saleDay, Provenance.manual()).signum()).isZero();

        BigDecimal first = portfolioService.recordAssumedOpening(p.getId(), h.getId(), u.getId(), new BigDecimal("33"),
            new BigDecimal("3447"), saleDay, Provenance.manual());
        BigDecimal second = portfolioService.recordAssumedOpening(p.getId(), h.getId(), u.getId(), new BigDecimal("33"),
            new BigDecimal("3447"), saleDay, Provenance.manual());

        assertThat(first).isEqualByComparingTo("3");
        assertThat(second.signum()).isZero();
    }

    @Test
    @DisplayName("the real purchase, when it arrives, shrinks the assumed lot instead of adding to it")
    void realPurchaseSupersedesTheAssumption() {
        User u = userRepo.save(User.builder().email("assumed3-" + System.nanoTime() + "@test.local").password("h").name("T").build());
        Portfolio p = portfolioRepo.save(Portfolio.builder().user(u).name("Equities").build());
        Holding h = portfolioService.addHolding(p.getId(), u.getId(), buy("22", "3200", LocalDate.of(2026, 10, 28)));
        LocalDate saleDay = LocalDate.of(2026, 11, 5);
        portfolioService.recordAssumedOpening(p.getId(), h.getId(), u.getId(), new BigDecimal("27"), new BigDecimal("3447"),
            saleDay, Provenance.manual());

        portfolioService.addHolding(p.getId(), u.getId(), buy("5", "3100", LocalDate.of(2026, 10, 20)));

        List<Transaction> ledger = txnRepo.findByHoldingIdOrderByTransactionDateAscIdAsc(h.getId());
        assertThat(ledger.stream().filter(Transaction::isAcquisitionDateUnknown)).isEmpty();
        assertThat(ledger).extracting(Transaction::getQuantity).anyMatch(q -> q.compareTo(new BigDecimal("5")) == 0);
    }
}
