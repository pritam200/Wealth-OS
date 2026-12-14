package com.marketai.gmail.service;

import com.marketai.auth.entity.User;
import com.marketai.common.jobs.JobHealthRecorder;
import com.marketai.common.jobs.ScheduledJobHealthRepository;
import com.marketai.common.ledger.Provenance;
import com.marketai.gmail.dto.GmailSyncResult;
import com.marketai.gmail.entity.GmailToken;
import com.marketai.gmail.entity.ProcessedEmail;
import com.marketai.gmail.parser.DepositoryMovementParser;
import com.marketai.gmail.repository.GmailTokenRepository;
import com.marketai.gmail.repository.ProcessedEmailRepository;
import com.marketai.portfolio.entity.Holding;
import com.marketai.portfolio.entity.Portfolio;
import com.marketai.portfolio.entity.Transaction;
import com.marketai.portfolio.repository.HoldingRepository;
import com.marketai.portfolio.repository.TransactionRepository;
import com.marketai.portfolio.service.PortfolioService;
import com.marketai.reconciliation.service.BrokerHoldingsStatement;
import com.marketai.reconciliation.service.BrokerStatementResetService;
import com.marketai.reconciliation.service.ReconciliationIssueService;
import com.marketai.sync.entity.SyncJob;
import com.marketai.sync.entity.SyncJobStatus;
import com.marketai.sync.entity.SyncJobType;
import com.marketai.sync.entity.SyncTrigger;
import com.marketai.sync.repository.SyncJobRepository;
import com.marketai.sync.service.SyncJobService;
import com.marketai.sync.worker.SyncJobRunner;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@SpringBootTest
@ActiveProfiles("test")
class GmailHardeningP3Test {

    @Autowired private PortfolioService portfolioService;
    @Autowired private SyncJobService syncJobService;
    @Autowired private SyncJobRepository syncJobRepo;
    @Autowired private com.marketai.auth.repository.UserRepository userRepo;
    @Autowired private com.marketai.portfolio.repository.PortfolioRepository portfolioRepo;
    @Autowired private HoldingRepository holdingRepo;
    @Autowired private TransactionRepository transactionRepo;
    @Autowired private BrokerStatementResetService brokerStatementResetService;

    @Test
    @DisplayName("SyncJob exponential backoff delays failed jobs until nextRetryAt clears")
    void syncJobExponentialBackoffRespectsNextRetryAt() {
        User u = userRepo.save(User.builder()
            .name("P3 User").email("p3-" + System.nanoTime() + "@test.com")
            .password("hash").build());

        SyncJob job = syncJobService.enqueue(u, SyncJobType.GMAIL_FULL_SYNC, SyncTrigger.MANUAL, "14d");
        assertThat(syncJobService.nextQueued(10)).extracting(SyncJob::getId).contains(job.getId());

        assertThat(syncJobService.claim(job.getId(), "w-1")).isTrue();
        syncJobService.fail(job.getId(), "Gmail 503 transient");

        SyncJob afterFail = syncJobRepo.findById(job.getId()).orElseThrow();
        assertThat(afterFail.getStatus()).isEqualTo(SyncJobStatus.QUEUED);
        assertThat(afterFail.getNextRetryAt()).isAfter(LocalDateTime.now().plusSeconds(20));

        // While nextRetryAt is in the future, nextQueued must not re-pick it immediately
        assertThat(syncJobService.nextQueued(10)).extracting(SyncJob::getId).doesNotContain(job.getId());
    }

    @Test
    @DisplayName("SyncJobRunner auto-schedules GMAIL_RETRY_FAILED when a sync has failed messages")
    void runnerSchedulesDelayedRetryOnPartialFailure() {
        SyncJobRepository jobRepo = mock(SyncJobRepository.class);
        SyncJobService jobService = mock(SyncJobService.class);
        GmailTokenRepository tokenRepo = mock(GmailTokenRepository.class);
        GmailClientService gmailClient = mock(GmailClientService.class);
        GmailSyncService gmailSyncService = mock(GmailSyncService.class);
        GmailIncrementalSyncService incService = mock(GmailIncrementalSyncService.class);
        ProcessedEmailRepository processedRepo = mock(ProcessedEmailRepository.class);

        User user = User.builder().id(51L).email("retry@test.com").name("Retry").password("x").build();
        SyncJob job = SyncJob.builder().id(99L).user(user).type(SyncJobType.GMAIL_FULL_SYNC).parameters("14d").build();
        when(jobRepo.findById(99L)).thenReturn(Optional.of(job));
        when(tokenRepo.findByUserId(51L)).thenReturn(Optional.of(GmailToken.builder().user(user).accessToken("tok").build()));
        when(gmailSyncService.syncForUser(51L, "14d"))
            .thenReturn(GmailSyncResult.builder().imported(2).skipped(1).failed(1).build());
        when(processedRepo.findRetryable(51L)).thenReturn(List.of(
            ProcessedEmail.builder().gmailMessageId("m-1").status("FAILED").retryCount(1)
                .nextRetryAt(LocalDateTime.now().plusMinutes(3)).build()));

        SyncJobRunner runner = new SyncJobRunner(jobRepo, jobService, tokenRepo, gmailClient, gmailSyncService,
            incService, processedRepo, mock(ReconciliationIssueService.class),
            new JobHealthRecorder(mock(ScheduledJobHealthRepository.class)));
        runner.run(99L);

        verify(jobService).complete(eq(99L), eq(SyncJobStatus.PARTIAL_SUCCESS), anyString(), eq(2));
        verify(jobService).enqueueWithDelay(eq(user), eq(SyncJobType.GMAIL_RETRY_FAILED), eq(SyncTrigger.SCHEDULED),
            contains("Auto-retry"), argThat(d -> d.toMinutes() >= 2 && d.toMinutes() <= 4),
            eq(SyncJobRunner.MAX_AUTO_RETRIES));
    }

    @Test
    @DisplayName("NSDL demat transaction alerts are detected and parsed without suppressing NSDL CAS statements")
    void nsdlDematNoticeDetectedAndParsedButCasNotSuppressed() {
        assertThat(EmailLLMParserService.isDepositoryMovementNotice(
            "nsdl.co.in", "NSDL Demat Account Transaction Alert")).isTrue();
        assertThat(EmailLLMParserService.isDepositoryMovementNotice(
            "nsdl.co.in", "NSDL e-CAS Consolidated Account Statement for Oct 2026")).isFalse();

        String nsdlBody = """
            Dear Investor,
            NSDL Demat Account ending with *87654321
            1 | RELIANCE INDUSTRIES LTD | INE002A01018 | 10.000 | Credit | 15/10/2026 17:30:00
            """;
        var parsed = DepositoryMovementParser.parse(nsdlBody);
        assertThat(parsed).isNotNull();
        assertThat(parsed.accountSuffix()).isEqualTo("4321");
        assertThat(parsed.movements()).hasSize(1);
        assertThat(parsed.movements().get(0).isin()).isEqualTo("INE002A01018");
        assertThat(parsed.movements().get(0).credit()).isTrue();
    }

    @Test
    @Transactional
    @DisplayName("Cross-source trade and MF redemption dedup handles T vs T+1, gross vs net charges, and distinct refs")
    void crossSourceTradeAndMfRedeemDedup() {
        User u = userRepo.save(User.builder()
            .name("Dedup User").email("dedup-" + System.nanoTime() + "@test.com")
            .password("hash").build());
        Portfolio p = portfolioRepo.save(Portfolio.builder().user(u).name("Zerodha").build());
        Holding stock = holdingRepo.save(Holding.builder().portfolio(p).symbol("TCS.NS").name("TCS")
            .quantity(new BigDecimal("10")).averageCost(new BigDecimal("3500")).build());
        transactionRepo.save(Transaction.builder()
            .holding(stock).type(Transaction.TransactionType.BUY)
            .quantity(new BigDecimal("10")).price(new BigDecimal("3500.00"))
            .charges(new BigDecimal("45.00"))
            .transactionDate(LocalDate.of(2026, 9, 10))
            .provenance(Provenance.builder().sourceEmailId("email-contract-note").sourceReference("TRD-101").build())
            .build());

        // Second source (settlement/summary email on T+1 quoting gross price 3504.50) -> duplicate
        assertThat(portfolioService.isCrossSourceDuplicateTrade(p.getId(), "TCS.NS", false,
            LocalDate.of(2026, 9, 11), new BigDecimal("10"), new BigDecimal("3504.50"),
            BigDecimal.ZERO, null, "email-summary-t1")).isTrue();

        // Different trade reference on same day -> separate real fill, NOT duplicate
        assertThat(portfolioService.isCrossSourceDuplicateTrade(p.getId(), "TCS.NS", false,
            LocalDate.of(2026, 9, 10), new BigDecimal("10"), new BigDecimal("3500.00"),
            BigDecimal.ZERO, "TRD-102", "email-other")).isFalse();

        // Opposite side (SELL) -> NOT duplicate
        assertThat(portfolioService.isCrossSourceDuplicateTrade(p.getId(), "TCS.NS", true,
            LocalDate.of(2026, 9, 10), new BigDecimal("10"), new BigDecimal("3500.00"),
            BigDecimal.ZERO, null, "email-other")).isFalse();

        // MF redemption across T vs T+1 and 3dp vs 4dp units
        Holding mf = holdingRepo.save(Holding.builder().portfolio(p).symbol("PPFC.MF").name("PPFC")
            .quantity(new BigDecimal("50")).averageCost(new BigDecimal("70")).build());
        transactionRepo.save(Transaction.builder()
            .holding(mf).type(Transaction.TransactionType.SELL)
            .quantity(new BigDecimal("12.3456")).price(new BigDecimal("82.15"))
            .transactionDate(LocalDate.of(2026, 9, 15)).build());

        assertThat(portfolioService.isDuplicateFundRedemption(p.getId(), "PPFC.MF",
            LocalDate.of(2026, 9, 16), new BigDecimal("12.346"), new BigDecimal("82.15"))).isTrue();
    }

    @Test
    @Transactional
    @DisplayName("BrokerStatementResetService saves a statement without rewriting dated FIFO lots")
    void brokerResetPreservesKeepHoldingDates() {
        User u = userRepo.save(User.builder()
            .name("Reset User").email("reset-" + System.nanoTime() + "@test.com")
            .password("hash").build());
        Portfolio p = portfolioRepo.save(Portfolio.builder().user(u).name("Zerodha").build());
        Holding infy = holdingRepo.save(Holding.builder().portfolio(p).symbol("INFY.NS").name("INFY")
            .quantity(new BigDecimal("20")).averageCost(new BigDecimal("1500.00")).broker("Zerodha").build());
        LocalDate originalBuyDate = LocalDate.of(2024, 5, 10);
        transactionRepo.save(Transaction.builder()
            .holding(infy).type(Transaction.TransactionType.BUY)
            .quantity(new BigDecimal("20")).price(new BigDecimal("1500.00"))
            .transactionDate(originalBuyDate).acquisitionDateUnknown(false).build());
        List<BrokerHoldingsStatement.Row> rows = List.of(
            new BrokerHoldingsStatement.Row("INFY", new BigDecimal("20"), new BigDecimal("1500.00"),
                new BigDecimal("1620.00")));
        LocalDate asOf = LocalDate.of(2026, 10, 15);
        var preview = brokerStatementResetService.preview(u.getId(), p.getId(), asOf, rows);
        assertThat(preview.getLines().get(0).getStatus())
            .isEqualTo(com.marketai.reconciliation.service.BrokerStatementDiffService.Status.MATCH);
        assertThat(preview.getDifferences()).isZero();

        brokerStatementResetService.apply(u.getId(), p.getId(), asOf, rows);
        List<Transaction> after = transactionRepo.findByHoldingIdOrderByTransactionDateAscIdAsc(infy.getId());
        assertThat(after).hasSize(1);
        assertThat(after.get(0).getTransactionDate()).isEqualTo(originalBuyDate);
        assertThat(after.get(0).isAcquisitionDateUnknown()).isFalse();
    }
}
