package com.marketai.gmail.service;

import com.marketai.auth.entity.User;
import com.marketai.auth.repository.UserRepository;
import com.marketai.common.ledger.Provenance;
import com.marketai.gmail.ledger.EmailFinancialEvent;
import com.marketai.gmail.ledger.EmailFinancialEventRepository;
import com.marketai.gmail.ledger.EventState;
import com.marketai.portfolio.dto.AddHoldingRequest;
import com.marketai.portfolio.entity.Holding;
import com.marketai.portfolio.entity.Portfolio;
import com.marketai.portfolio.repository.PortfolioRepository;
import com.marketai.portfolio.service.PortfolioService;
import com.marketai.reconciliation.dto.ReconciliationIssue;
import com.marketai.reconciliation.check.UnmatchedAmcCreditCheck;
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

/** A request that states neither units nor an amount stays on record until proceeds or a confirmation complete it. */
@SpringBootTest
@ActiveProfiles("test")
@Transactional
class MfRedemptionRequestIntegrationTest {

    @Autowired private UserRepository users;
    @Autowired private PortfolioRepository portfolios;
    @Autowired private PortfolioService portfolioService;
    @Autowired private EmailFinancialEventRepository events;
    @Autowired private MfRedemptionRequests requests;
    @Autowired private UnmatchedAmcCreditCheck check;

    private User user;
    private Holding flexi;

    @BeforeEach
    void fixture() {
        user = users.save(User.builder().email("mfreq-" + System.nanoTime() + "@test.local").password("h").name("T").build());
        portfolios.save(Portfolio.builder().user(user).name("Mutual Funds").build());
        Portfolio p = portfolios.findByUserIdOrderByIdAsc(user.getId()).get(0);
        AddHoldingRequest r = new AddHoldingRequest();
        r.setSymbol("HDFCFLEXICAPFUNDDIRECTPLANGROW.MF");
        r.setName("HDFC Flexi Cap Fund - Direct Plan - Growth Option");
        r.setIsin("INF179K01UT0");
        r.setFolio("XXXX6883/01");
        r.setQuantity(new BigDecimal("133.0810"));
        r.setPrice(new BigDecimal("2194.1524"));
        r.setTransactionDate(LocalDate.now().minusDays(120));
        r.setCharges(BigDecimal.ZERO);
        r.setNotes("Imported from CAS summary (cost value only); buy date unknown");
        r.setProvenance(Provenance.manual());
        flexi = portfolioService.addHolding(p.getId(), user.getId(), r);
    }

    private EmailFinancialEvent save(String msg, String type, LocalDate date, String amount, String instrument, String account, String evidence, String reason) {
        return events.save(EmailFinancialEvent.builder().userId(user.getId()).gmailMessageId(msg).eventKey(msg).itemIndex(0).sourceKind("BODY")
            .eventType(type).state(EventState.RESOLVED).eventDate(date).amount(amount == null ? null : new BigDecimal(amount))
            .instrument(instrument).account(account).evidence(evidence).reason(reason).extractionMethod("EMAIL_LLM").build());
    }

    private EmailFinancialEvent pending(LocalDate date) {
        return save("req", "MF/REDEMPTION", date, null, "HDFC Flexi Cap Fund Direct Plan Growth(02T)", "XXXX6883",
            "Transaction Initiated Date", MfRedemptionRequests.pendingReason("a request that states neither units nor an amount."));
    }

    @Test
    @DisplayName("the request is found by the credit's own spelling of the fund, and completing it rewrites its reason")
    void completedByTheCredit() {
        LocalDate requested = LocalDate.now().minusDays(20);
        EmailFinancialEvent req = pending(requested);
        assertThat(requests.findOpenRequest(user.getId(), flexi.getId(), requested.plusDays(5))).map(EmailFinancialEvent::getId).contains(req.getId());
        assertThat(requests.findOpenRequest(user.getId(), flexi.getId(), requested.plusDays(40))).isEmpty();

        assertThat(requests.completeFor(user.getId(), flexi.getId(), requested, new BigDecimal("133.081"), new BigDecimal("328797.46"),
            "the bank credit narrated as a redemption")).isEqualTo(1);
        EmailFinancialEvent done = events.findById(req.getId()).orElseThrow();
        assertThat(MfRedemptionRequests.isPending(done)).isFalse();
        assertThat(done.getReason()).startsWith("Redemption completed").contains("133.081 units");
        assertThat(requests.openRequests(user.getId())).isEmpty();
    }

    @Test
    @DisplayName("an old request nothing has completed is reported, a fresh one is not")
    void staleRequestIsReported() {
        pending(LocalDate.now().minusDays(30));
        List<ReconciliationIssue> issues = check.run(user.getId());
        assertThat(issues).hasSize(1);
        assertThat(issues.get(0).getDescription()).contains("stated neither units nor proceeds");
    }

    @Test
    @DisplayName("a fund house credit with no sale near it is flagged; a bank credit that is not a fund house's is not")
    void creditWithoutSaleIsFlagged() {
        LocalDate day = LocalDate.now().minusDays(10);
        EmailFinancialEvent credit = save("c1", "BANK/CREDIT", day, "328797.46", null, "HDFC Bank",
            "11/11/2026 FT- HDFC MUTUAL FUND REDEMPTION NEW A/C - HDFC Flexi Cap Fund DP Growth 3,28,797.46", "Held for review");
        save("c2", "BANK/CREDIT", day, "25000.00", null, "HDFC Bank", "UPI-RAHUL SHARMA-rahul@okhdfc-FRIEND 25,000.00", "Income");
        save("c3", "BANK/CREDIT", day, "500.00", null, "HDFC Bank", "HDFC MUTUAL FUND REDEMPTION 500.00", "Held for review");

        List<ReconciliationIssue> issues = check.run(user.getId());
        assertThat(issues).extracting(ReconciliationIssue::getReferenceId).containsExactly(credit.getId());
    }

    @Test
    @DisplayName("a sale of about the credited amount near the credit clears the flag")
    void creditWithSaleIsQuiet() {
        LocalDate day = LocalDate.now().minusDays(10);
        save("c1", "BANK/CREDIT", day, "328797.46", null, "HDFC Bank", "FT- HDFC MUTUAL FUND REDEMPTION NEW A/C - HDFC Flexi Cap Fund DP Growth", "x");
        portfolioService.sellHolding(portfolios.findByUserIdOrderByIdAsc(user.getId()).get(0).getId(), flexi.getId(), user.getId(),
            new BigDecimal("133.0810"), new BigDecimal("2470.6567"), day.minusDays(3), Provenance.manual(), BigDecimal.ZERO);
        assertThat(check.run(user.getId())).isEmpty();
    }
}
