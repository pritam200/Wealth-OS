package com.marketai.gmail.service;

import com.marketai.auth.entity.User;
import com.marketai.auth.repository.UserRepository;
import com.marketai.common.ledger.Provenance;
import com.marketai.gmail.ledger.EmailFinancialEvent;
import com.marketai.gmail.ledger.EmailFinancialEventRepository;
import com.marketai.gmail.ledger.EventState;
import com.marketai.mf.entity.MfNavHistory;
import com.marketai.mf.repository.MfNavHistoryRepository;
import com.marketai.portfolio.dto.AddHoldingRequest;
import com.marketai.portfolio.dto.PortfolioSummaryDto;
import com.marketai.portfolio.entity.Holding;
import com.marketai.portfolio.entity.Portfolio;
import com.marketai.portfolio.entity.Transaction;
import com.marketai.portfolio.repository.HoldingRepository;
import com.marketai.portfolio.repository.PortfolioRepository;
import com.marketai.portfolio.repository.TransactionRepository;
import com.marketai.portfolio.service.PortfolioService;
import com.marketai.recommendation.dto.PortfolioContext;
import com.marketai.recommendation.service.PortfolioContextService;
import com.marketai.reconciliation.check.OverdueRedemptionProceedsCheck;
import com.marketai.reconciliation.dto.ReconciliationIssue;
import com.marketai.redemption.entity.MfRedemption;
import com.marketai.redemption.repository.MfRedemptionRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
@ActiveProfiles("test")
@Transactional
class RedemptionInProgressTest {

    @Autowired private UserRepository users;
    @Autowired private PortfolioRepository portfolios;
    @Autowired private HoldingRepository holdings;
    @Autowired private TransactionRepository txns;
    @Autowired private MfNavHistoryRepository navs;
    @Autowired private EmailFinancialEventRepository events;
    @Autowired private MfRedemptionRepository redemptions;
    @Autowired private PortfolioService portfolioService;
    @Autowired private PortfolioContextService portfolioContextService;
    @Autowired private RedemptionInProgressService service;
    @Autowired private OverdueRedemptionProceedsCheck overdueCheck;

    private User user;
    private Portfolio portfolio;
    private Holding hdfcSmall;

    @BeforeEach
    void setup() {
        user = users.save(User.builder()
            .email("rip-" + System.nanoTime() + "@test.local")
            .password("h").name("T").build());
        portfolio = portfolios.save(Portfolio.builder().user(user).name("Mutual Funds").build());

        AddHoldingRequest req = new AddHoldingRequest();
        req.setSymbol("HDFCSMALLCAPFUNDDIRECTPLANGROW.MF");
        req.setName("HDFC Small Cap Fund - Direct Plan - Growth");
        req.setIsin("INF179KA1RW5");
        req.setFolio("23326883/0");
        req.setQuantity(new BigDecimal("584.3880"));
        req.setPrice(new BigDecimal("150.5849"));
        req.setTransactionDate(LocalDate.of(2026, 10, 14));
        req.setCharges(BigDecimal.ZERO);
        req.setProvenance(Provenance.manual());
        hdfcSmall = portfolioService.addHolding(portfolio.getId(), user.getId(), req);
        hdfcSmall.setAmfiSchemeCode("130503");
        hdfcSmall.setCurrentPrice(new BigDecimal("157.9020"));
        holdings.save(hdfcSmall);

        navs.save(MfNavHistory.builder().schemeCode("130503")
            .date(LocalDate.of(2026, 12, 9)).nav(new BigDecimal("157.9020")).build());
        navs.save(MfNavHistory.builder().schemeCode("130503")
            .date(LocalDate.of(2026, 12, 10)).nav(new BigDecimal("159.0000")).build());
    }

    @Test
    @DisplayName("All Free Units request removes units on request date, opens proceeds receivable, keeps net worth continuous, and settles when bank credit arrives")
    void allFreeUnitsLifecycleAndSettlement() {
        PortfolioContext before = portfolioContextService.build(user.getId());
        BigDecimal netWorthBefore = before.getNetWorth();

        EmailFinancialEvent reqEvent = events.save(EmailFinancialEvent.builder()
            .userId(user.getId())
            .gmailMessageId("msg-hdfc-9dec")
            .eventKey("msg-hdfc-9dec:0")
            .itemIndex(0)
            .sourceKind("BODY")
            .eventType("MF/REDEMPTION")
            .state(EventState.RESOLVED)
            .eventDate(LocalDate.of(2026, 12, 9))
            .merchant("HDFC_AMC")
            .instrument("HDFC Small Cap Fund - Direct Plan - Growth")
            .account("23326883")
            .statementProvider("HDFCMFOnline")
            .evidence("Transaction Initiated Date 09-Dec-2026 11:12:53 AM; Units: All Free Units")
            .reason(MfRedemptionRequests.pendingReason("HDFC confirmation", "Units: All Free Units"))
            .extractionMethod("EMAIL_LLM")
            .build());

        RedemptionInProgressService.Result res = service.processForUser(user);
        assertThat(res.bookedInProgress()).isEqualTo(1);
        assertThat(res.settled()).isZero();

        // 1. Units removed from holdings as of request date.
        Holding afterBook = holdings.findById(hdfcSmall.getId()).orElseThrow();
        assertThat(afterBook.getQuantity()).isEqualByComparingTo("0");

        // 2. Receivable booked at 9 Dec applicable NAV (before 3 PM cut-off): 584.3880 * 157.9020 = 92276.03.
        List<MfRedemption> pending = redemptions.findByUserIdAndProceedsStatus(user.getId(), "IN_PROGRESS");
        assertThat(pending).hasSize(1);
        MfRedemption r = pending.get(0);
        assertThat(r.getRequestEventId()).isEqualTo(reqEvent.getId());
        assertThat(r.getUnitsRedeemed()).isEqualByComparingTo("584.3880");
        assertThat(r.getEstimatedProceeds()).isEqualByComparingTo("92276.03");
        assertThat(r.getInvestedValueAtRedemption()).isEqualByComparingTo("88000.01");

        // 3. Portfolio summary shows MF invested = 0 & receivable = 92276.03; Net Worth does NOT drop!
        PortfolioSummaryDto summary = portfolioService.getCombinedSummary(user.getId());
        assertThat(summary.getMfInvested()).isEqualByComparingTo("0");
        assertThat(summary.getRedemptionProceedsPending()).isEqualByComparingTo("92276.03");
        assertThat(summary.getPendingRedemptionsCount()).isEqualTo(1);

        PortfolioContext mid = portfolioContextService.build(user.getId());
        assertThat(mid.getMfValue()).isEqualByComparingTo("0");
        assertThat(mid.getRedemptionProceedsPending()).isEqualByComparingTo("92276.03");
        assertThat(mid.getNetWorth()).isEqualByComparingTo(netWorthBefore);

        // 4. Re-running processForUser is strictly idempotent.
        RedemptionInProgressService.Result second = service.processForUser(user);
        assertThat(second.bookedInProgress()).isZero();
        assertThat(redemptions.findByUserIdOrderByRedemptionDateDesc(user.getId())).hasSize(1);

        // 5. Settlement credit arrives (slightly lower after exit load / NAV shift): settles receivable & trues up gain.
        events.save(EmailFinancialEvent.builder()
            .userId(user.getId())
            .gmailMessageId("msg-bank-credit-12dec")
            .eventKey("msg-bank-credit-12dec:0")
            .itemIndex(0)
            .sourceKind("BODY")
            .eventType("BANK/CREDIT")
            .state(EventState.IMPORTED)
            .eventDate(LocalDate.of(2026, 12, 12))
            .amount(new BigDecimal("91800.00"))
            .merchant("HDFC MUTUAL FUND")
            .account("HDFC Bank 2548")
            .evidence("NEFT CR HDFC MUTUAL FUND REDEMPTION PROCEEDS 91800.00")
            .reason("Imported as income")
            .extractionMethod("EMAIL_LLM")
            .build());

        RedemptionInProgressService.Result settleRes = service.processForUser(user);
        assertThat(settleRes.settled()).isEqualTo(1);

        MfRedemption settled = redemptions.findById(r.getId()).orElseThrow();
        assertThat(settled.getProceedsStatus()).isEqualTo("SETTLED");
        assertThat(settled.getRedeemedAmount()).isEqualByComparingTo("91800.00");
        assertThat(settled.getSettlementDate()).isEqualTo(LocalDate.of(2026, 12, 12));
        // Realised gain trued up to 91800.00 - 88000.01 = 3799.99
        assertThat(settled.getCapitalGain()).isEqualByComparingTo("3799.99");

        // Receivable cleared on summary.
        PortfolioSummaryDto afterSettle = portfolioService.getCombinedSummary(user.getId());
        assertThat(afterSettle.getRedemptionProceedsPending()).isEqualByComparingTo("0");
        assertThat(afterSettle.getPendingRedemptionsCount()).isZero();
        // Still only 1 SELL transaction (no duplicate).
        assertThat(txns.findByHoldingIdOrderByTransactionDateAscIdAsc(hdfcSmall.getId()).stream()
            .filter(t -> t.getType() == Transaction.TransactionType.SELL)).hasSize(1);
    }

    @Test
    @DisplayName("already-booked 6 Nov redemption (txn 595 equivalent) is never double-processed")
    void alreadyBookedRedemptionIsNotDoubleProcessed() {
        portfolioService.sellHolding(portfolio.getId(), hdfcSmall.getId(), user.getId(),
            new BigDecimal("584.3880"), new BigDecimal("157.9020"), LocalDate.of(2026, 12, 9),
            Provenance.manual(), BigDecimal.ZERO);

        EmailFinancialEvent reqEvent = events.save(EmailFinancialEvent.builder()
            .userId(user.getId())
            .gmailMessageId("msg-dup-9dec")
            .eventKey("msg-dup-9dec:0")
            .itemIndex(0)
            .sourceKind("BODY")
            .eventType("MF/REDEMPTION")
            .state(EventState.RESOLVED)
            .eventDate(LocalDate.of(2026, 12, 9))
            .merchant("HDFC_AMC")
            .instrument("HDFC Small Cap Fund - Direct Plan - Growth")
            .account("23326883")
            .statementProvider("HDFCMFOnline")
            .evidence("Units: All Free Units")
            .reason(MfRedemptionRequests.pendingReason("HDFC confirmation", "Units: All Free Units"))
            .extractionMethod("EMAIL_LLM")
            .build());

        RedemptionInProgressService.Result res = service.processForUser(user);
        assertThat(res.bookedInProgress()).isZero();
        assertThat(res.alreadyCovered()).isEqualTo(1);
        assertThat(txns.findByHoldingIdOrderByTransactionDateAscIdAsc(hdfcSmall.getId()).stream()
            .filter(t -> t.getType() == Transaction.TransactionType.SELL)).hasSize(1);
        assertThat(events.findById(reqEvent.getId()).orElseThrow().getReason()).startsWith("Redemption completed");
    }

    @Test
    @DisplayName("raises a HIGH reconciliation issue (not a review item) if no bank credit arrives within 10 business days")
    void overdueReceivableRaisesReconciliationIssueAfterTenBusinessDays() {
        redemptions.save(MfRedemption.builder()
            .userId(user.getId())
            .symbol(hdfcSmall.getSymbol())
            .fundName(hdfcSmall.getName())
            .unitsRedeemed(new BigDecimal("584.3880"))
            .navAtRedemption(new BigDecimal("157.9020"))
            .redeemedAmount(new BigDecimal("92276.03"))
            .estimatedProceeds(new BigDecimal("92276.03"))
            .investedValueAtRedemption(new BigDecimal("88000.01"))
            .redemptionDate(LocalDate.of(2026, 12, 9))
            .proceedsStatus("IN_PROGRESS")
            .status("ACTIVE")
            .build());

        // 10 business days after Wed 9 Dec 2026 is Wed 23 Dec 2026 -> NOT overdue yet.
        ReflectionTestUtils.setField(overdueCheck, "clock",
            Clock.fixed(Instant.parse("2026-12-23T06:00:00Z"), ZoneId.of("UTC")));
        assertThat(overdueCheck.run(user.getId())).isEmpty();

        // 11 business days after Wed 9 Dec 2026 is Thu 24 Dec 2026 -> raises HIGH reconciliation issue!
        ReflectionTestUtils.setField(overdueCheck, "clock",
            Clock.fixed(Instant.parse("2026-12-24T06:00:00Z"), ZoneId.of("UTC")));
        List<ReconciliationIssue> issues = overdueCheck.run(user.getId());
        assertThat(issues).hasSize(1);
        assertThat(issues.get(0).getType()).isEqualTo("MF_REDEMPTION_PROCEEDS_OVERDUE");
        assertThat(issues.get(0).getSeverity()).isEqualTo("HIGH");
        assertThat(issues.get(0).getDescription()).contains("92276.03").contains("11 business days");

        // Restore system clock
        ReflectionTestUtils.setField(overdueCheck, "clock", Clock.systemDefaultZone());
    }
}
