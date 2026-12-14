package com.marketai.recommendation.service;

import com.marketai.auth.entity.User;
import com.marketai.auth.repository.UserRepository;
import com.marketai.common.ledger.Provenance;
import com.marketai.gmail.entity.ProcessedEmail;
import com.marketai.gmail.repository.ProcessedEmailRepository;
import com.marketai.portfolio.dto.AddHoldingRequest;
import com.marketai.portfolio.dto.PortfolioSummaryDto;
import com.marketai.portfolio.entity.Holding;
import com.marketai.portfolio.entity.Portfolio;
import com.marketai.portfolio.repository.HoldingRepository;
import com.marketai.portfolio.repository.PortfolioRepository;
import com.marketai.portfolio.repository.TransactionRepository;
import com.marketai.portfolio.service.PortfolioService;
import com.marketai.recommendation.dto.PortfolioContext;
import com.marketai.redemption.repository.MfRedemptionRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.BadSqlGrammarException;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Verifies two production resilience fixes:
 * <ol>
 *   <li>A failing optional sub-query (such as a missing column on mf_redemptions) runs in an isolated
 *       REQUIRES_NEW read-only transaction and never poisons the outer transaction or breaks
 *       {@link PortfolioContextService#build(Long)} / {@link PortfolioService#getCombinedSummary(Long)}.</li>
 *   <li>Gmail 404 messages marked {@code GONE} (or legacy {@code SKIPPED/DELETED}) are excluded from
 *       all retryable backlog queries so deleted messages never spin in a 15-minute retry loop.</li>
 * </ol>
 */
@SpringBootTest
@ActiveProfiles("test")
class PortfolioContextIsolationAndGoneRetryTest {

    @Autowired private UserRepository users;
    @Autowired private PortfolioRepository portfolios;
    @Autowired private HoldingRepository holdings;
    @Autowired private TransactionRepository txns;
    @Autowired private ProcessedEmailRepository processedEmails;
    @Autowired private PortfolioService portfolioService;
    @Autowired private PortfolioContextService portfolioContextService;
    @Autowired private MfRedemptionRepository realMfRedemptionRepo;
    @Autowired private PlatformTransactionManager txManager;

    private Long createdUserId;

    @AfterEach
    void cleanup() {
        ReflectionTestUtils.setField(portfolioContextService, "mfRedemptionRepository", realMfRedemptionRepo);
        ReflectionTestUtils.setField(portfolioService, "mfRedemptionRepository", realMfRedemptionRepo);
        if (createdUserId != null) {
            var tt = new TransactionTemplate(txManager);
            tt.executeWithoutResult(status -> {
                for (Portfolio p : portfolios.findByUserIdOrderByIdAsc(createdUserId)) {
                    for (Holding h : holdings.findByPortfolioId(p.getId())) {
                        txns.deleteAll(txns.findByHoldingIdOrderByTransactionDateAscIdAsc(h.getId()));
                    }
                    holdings.deleteAll(holdings.findByPortfolioId(p.getId()));
                }
                portfolios.deleteAll(portfolios.findByUserIdOrderByIdAsc(createdUserId));
                processedEmails.deleteAll(processedEmails.findByUserIdAndStatusInOrderByProcessedAtDesc(
                    createdUserId, List.of("GONE", "SKIPPED", "FAILED", "IMPORTED"),
                    org.springframework.data.domain.PageRequest.of(0, 100)));
                users.deleteById(createdUserId);
            });
            createdUserId = null;
        }
    }

    @Test
    @DisplayName("failing optional pending-proceeds query degrades gracefully without poisoning outer read-only transaction")
    void failingOptionalQueryDoesNotPoisonOuterTransaction() {
        var writeTx = new TransactionTemplate(txManager);
        Long uid = writeTx.execute(status -> {
            User u = users.save(User.builder()
                .email("iso-" + System.nanoTime() + "@test.local")
                .password("h").name("Isolation Test").build());
            Portfolio p = portfolios.save(Portfolio.builder().user(u).name("MF").build());
            AddHoldingRequest req = new AddHoldingRequest();
            req.setSymbol("HDFCFLEXICAP.MF");
            req.setName("HDFC Flexi Cap Fund");
            req.setQuantity(new BigDecimal("10.0000"));
            req.setPrice(new BigDecimal("2000.0000"));
            req.setTransactionDate(LocalDate.of(2026, 12, 1));
            req.setCharges(BigDecimal.ZERO);
            req.setProvenance(Provenance.manual());
            Holding h = portfolioService.addHolding(p.getId(), u.getId(), req);
            h.setCurrentPrice(new BigDecimal("2100.0000"));
            holdings.save(h);
            return u.getId();
        });
        createdUserId = uid;

        // Simulate the exact PostgreSQL error when proceeds_status is missing.
        MfRedemptionRepository failingRepo = mock(MfRedemptionRepository.class);
        BadSqlGrammarException sqlErr = new BadSqlGrammarException(
            "pendingProceeds", "SELECT sum(...) FROM mf_redemptions WHERE proceeds_status = 'IN_PROGRESS'",
            new SQLException("ERROR: column m1_0.proceeds_status does not exist"));
        when(failingRepo.sumPendingProceedsByUser(anyLong())).thenThrow(sqlErr);
        when(failingRepo.findByUserIdAndProceedsStatus(anyLong(), anyString())).thenThrow(sqlErr);
        ReflectionTestUtils.setField(portfolioContextService, "mfRedemptionRepository", failingRepo);
        ReflectionTestUtils.setField(portfolioService, "mfRedemptionRepository", failingRepo);

        // Execute inside an outer @Transactional(readOnly = true) transaction (as wealth-summary,
        // todays-actions, reconciliation-report and combined-summary do). Must NOT throw
        // UnexpectedRollbackException or abort the outer transaction!
        var outerReadTx = new TransactionTemplate(txManager);
        outerReadTx.setReadOnly(true);
        outerReadTx.executeWithoutResult(status -> {
            PortfolioContext ctx = portfolioContextService.build(uid);
            assertThat(ctx).isNotNull();
            assertThat(ctx.getMfValue()).isEqualByComparingTo("21000.00");
            assertThat(ctx.getRedemptionProceedsPending()).isEqualByComparingTo("0.00");
            assertThat(status.isRollbackOnly()).isFalse();

            PortfolioSummaryDto summary = portfolioService.getCombinedSummary(uid);
            assertThat(summary).isNotNull();
            assertThat(summary.getMfCurrentValue()).isEqualByComparingTo("21000.00");
            assertThat(summary.getRedemptionProceedsPending()).isEqualByComparingTo("0.00");
            assertThat(summary.getPendingRedemptionsCount()).isZero();
            assertThat(status.isRollbackOnly()).isFalse();
        });
    }

    @Test
    @DisplayName("GONE and legacy DELETED processed emails are excluded from all Gmail retry backlog queries")
    void goneAndDeletedEmailsAreExcludedFromRetryBacklog() {
        var writeTx = new TransactionTemplate(txManager);
        Long uid = writeTx.execute(status -> {
            User u = users.save(User.builder()
                .email("gone-" + System.nanoTime() + "@test.local")
                .password("h").name("Gone Test").build());
            processedEmails.save(ProcessedEmail.builder()
                .userId(u.getId()).gmailMessageId("msg-gone-404")
                .type("DELETED").status("GONE").retryCount(0).build());
            processedEmails.save(ProcessedEmail.builder()
                .userId(u.getId()).gmailMessageId("msg-legacy-deleted")
                .type("DELETED").status("SKIPPED").retryCount(0).build());
            processedEmails.save(ProcessedEmail.builder()
                .userId(u.getId()).gmailMessageId("msg-retry-me")
                .type("ERROR").status("FAILED").retryCount(1)
                .nextRetryAt(LocalDateTime.now().minusMinutes(5)).build());
            return u.getId();
        });
        createdUserId = uid;

        assertThat(processedEmails.findRetryableMessageIds(uid)).containsExactly("msg-retry-me");
        assertThat(processedEmails.findRetryable(uid))
            .extracting(ProcessedEmail::getGmailMessageId).containsExactly("msg-retry-me");
        assertThat(processedEmails.countRetryableDue(uid, LocalDateTime.now(), 5)).isEqualTo(1L);
    }
}
