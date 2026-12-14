package com.marketai.sync.worker;

import com.marketai.auth.entity.User;
import com.marketai.gmail.dto.GmailSyncResult;
import com.marketai.gmail.repository.GmailTokenRepository;
import com.marketai.gmail.repository.ProcessedEmailRepository;
import com.marketai.gmail.service.GmailClientService;
import com.marketai.gmail.service.GmailIncrementalSyncService;
import com.marketai.gmail.service.GmailSyncService;
import com.marketai.sync.entity.SyncJob;
import com.marketai.sync.entity.SyncJobType;
import com.marketai.sync.repository.SyncJobRepository;
import com.marketai.sync.service.ShutdownSignal;
import com.marketai.sync.service.SyncJobService;
import com.marketai.sync.service.SyncLockService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * A shutdown mid-backlog used to fail every remaining message with "EntityManagerFactory is
 * closed" and mark each as failed. It must instead stop cleanly and leave the job retryable.
 */
class SyncJobShutdownTest {

    private static final Long USER_ID = 7L;
    private static final Long JOB_ID = 42L;

    private SyncJobService jobService;
    private ProcessedEmailRepository processedEmailRepo;
    private GmailSyncService gmailSyncService;
    private ShutdownSignal shutdown;
    private SyncJobRunner runner;

    @BeforeEach
    void setUp() {
        SyncJobRepository jobRepo = mock(SyncJobRepository.class);
        jobService = mock(SyncJobService.class);
        processedEmailRepo = mock(ProcessedEmailRepository.class);
        gmailSyncService = mock(GmailSyncService.class);
        shutdown = new ShutdownSignal();

        runner = new SyncJobRunner(jobRepo, jobService, mock(GmailTokenRepository.class),
            mock(GmailClientService.class), gmailSyncService, mock(GmailIncrementalSyncService.class),
            processedEmailRepo, mock(com.marketai.reconciliation.service.ReconciliationIssueService.class),
            new com.marketai.common.jobs.JobHealthRecorder(mock(com.marketai.common.jobs.ScheduledJobHealthRepository.class)));
        ReflectionTestUtils.setField(runner, "shutdown", shutdown);

        User user = new User();
        user.setId(USER_ID);
        SyncJob job = SyncJob.builder().id(JOB_ID).user(user).type(SyncJobType.GMAIL_RETRY_FAILED).build();
        when(jobRepo.findById(JOB_ID)).thenReturn(Optional.of(job));
        when(processedEmailRepo.findRetryable(USER_ID)).thenReturn(List.of(
            com.marketai.gmail.entity.ProcessedEmail.builder().gmailMessageId("m1").status("FAILED").type("ERROR").build()));
    }

    @Test
    @DisplayName("a sync interrupted by shutdown requeues the job without failing it")
    void interruptedSyncReleasesJob() {
        when(gmailSyncService.syncSpecificMessages(eq(USER_ID), anyList()))
            .thenReturn(GmailSyncResult.builder().error(GmailSyncService.SYNC_INTERRUPTED).build());

        runner.run(JOB_ID);

        verify(jobService).release(JOB_ID);
        verify(jobService, never()).fail(any(), any());
        verify(jobService, never()).complete(any(), any(), any(), any());
    }

    @Test
    @DisplayName("an 'EntityManagerFactory is closed' error during shutdown is not recorded as a job failure")
    void closedFactoryErrorReleasesJob() {
        shutdown.markStopping();
        when(processedEmailRepo.findRetryable(USER_ID))
            .thenThrow(new IllegalStateException("EntityManagerFactory is closed"));

        runner.run(JOB_ID);

        verify(jobService, never()).fail(any(), any());
    }

    @Test
    @DisplayName("a job picked up after shutdown began is handed back without running")
    void jobNotStartedWhenStopping() {
        shutdown.markStopping();

        runner.run(JOB_ID);

        verify(jobService).release(JOB_ID);
        verify(gmailSyncService, never()).syncSpecificMessages(any(), any());
    }

    @Test
    @DisplayName("a genuine error while running still fails the job")
    void genuineErrorStillFails() {
        when(gmailSyncService.syncSpecificMessages(eq(USER_ID), anyList())).thenThrow(new RuntimeException("boom"));

        runner.run(JOB_ID);

        verify(jobService).fail(eq(JOB_ID), contains("boom"));
        verify(jobService, never()).release(any());
    }

    @Test
    @DisplayName("shutdown failures are recognised by flag, interruption and closed-factory cause chain")
    void shutdownFailureDetection() {
        assertThat(new ShutdownSignal().isShutdownFailure(new RuntimeException("boom"))).isFalse();
        assertThat(new ShutdownSignal().isShutdownFailure(
            new RuntimeException("wrapped", new IllegalStateException("EntityManagerFactory is closed")))).isTrue();
        assertThat(new ShutdownSignal().isShutdownFailure(
            new RuntimeException(new InterruptedException()))).isTrue();
        ShutdownSignal stopping = new ShutdownSignal();
        stopping.markStopping();
        assertThat(stopping.isShutdownFailure(new RuntimeException("anything"))).isTrue();
    }

    @Test
    @DisplayName("a stopped worker neither polls nor accepts work, and signals running syncs to stop")
    void stoppedWorkerDoesNotPoll() {
        SyncJobService service = mock(SyncJobService.class);
        ShutdownSignal signal = new ShutdownSignal();
        SyncJobWorker worker = new SyncJobWorker(service, runner, mock(SyncLockService.class), signal);
        ReflectionTestUtils.setField(worker, "concurrency", 1);
        ReflectionTestUtils.setField(worker, "shutdownAwaitSeconds", 1);
        worker.init();
        worker.start();
        assertThat(worker.isRunning()).isTrue();

        worker.stop();

        assertThat(worker.isRunning()).isFalse();
        assertThat(signal.isStopping()).isTrue();
        worker.poll();
        verify(service, never()).nextQueued(anyInt());
    }
}
