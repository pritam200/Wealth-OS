package com.marketai.sync.worker;

import com.marketai.sync.entity.SyncJob;
import com.marketai.sync.service.SyncJobService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.SmartLifecycle;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;
import java.util.concurrent.*;

/**
 * Drains the sync-job queue on a bounded pool, off the request thread.
 *
 * Concurrency is deliberately small. The expensive step is the local LLM classifier (~8s per
 * unparsed email, measured), and running several of those at once on one machine makes every
 * one of them slower rather than finishing sooner. One in-flight job per user is also what
 * keeps Gmail's per-user quota (6,000 units/min) from being blown by parallel syncs.
 */
@Component
@Slf4j
public class SyncJobWorker implements SmartLifecycle {

    private final SyncJobService jobService;
    private final SyncJobRunner runner;

    @Value("${app.sync.worker.concurrency:2}")
    private int concurrency;

    /** A job claimed but not finished within this window is assumed dead and requeued. */
    @Value("${app.sync.worker.stale-after-minutes:90}")
    private int staleAfterMinutes;

    /** How long shutdown waits for in-flight jobs to notice the stop signal before interrupting them. */
    @Value("${app.sync.worker.shutdown-await-seconds:10}")
    private int shutdownAwaitSeconds;

    private ExecutorService pool;
    private volatile boolean stopping;
    private volatile boolean running;
    private final LocalDateTime startedAt = LocalDateTime.now();
    private final String workerId = "worker-" + java.util.UUID.randomUUID().toString().substring(0, 8);

    /** Jobs this JVM is currently running, so the poller doesn't re-dispatch them. */
    private final Set<Long> inFlight = ConcurrentHashMap.newKeySet();

    private final com.marketai.sync.service.SyncLockService syncLockService;
    private final com.marketai.sync.service.ShutdownSignal shutdownSignal;

    public SyncJobWorker(SyncJobService jobService, SyncJobRunner runner,
                         com.marketai.sync.service.SyncLockService syncLockService,
                         com.marketai.sync.service.ShutdownSignal shutdownSignal) {
        this.jobService = jobService;
        this.runner = runner;
        this.syncLockService = syncLockService;
        this.shutdownSignal = shutdownSignal;
    }

    @PostConstruct
    void init() {
        pool = new ThreadPoolExecutor(
            concurrency, concurrency, 0L, TimeUnit.MILLISECONDS,
            new LinkedBlockingQueue<>(),
            r -> {
                Thread t = new Thread(r, "sync-worker");
                t.setDaemon(true);   // never block JVM shutdown on ingestion work
                return t;
            });
        // Anything left RUNNING whose sync lock has gone stale belongs to a process that died —
        // reclaim it now so a crash mid-sync doesn't wedge that user's queue permanently. Jobs
        // another live instance is running keep their lock fresh and are left alone.
        int requeued = jobService.requeueStale(Duration.ZERO, syncLockService::isHeld);
        if (requeued > 0) log.info("Requeued {} job(s) orphaned by a previous run", requeued);
        log.info("Sync worker {} started with concurrency {}", workerId, concurrency);
    }

    @Override
    public void start() {
        running = true;
    }

    /**
     * Runs before the web server, JPA and the connection pool are closed (SmartLifecycle stops
     * highest phase first). Polling and submitting stop first; in-flight jobs are given a moment
     * to see the stop signal and requeue themselves, then interrupted. A job cut short stays
     * retryable — it is never marked failed.
     */
    @Override
    public void stop() {
        running = false;
        stopping = true;
        shutdownSignal.markStopping();
        if (pool == null || pool.isShutdown()) return;
        pool.shutdown();
        try {
            if (!pool.awaitTermination(shutdownAwaitSeconds, TimeUnit.SECONDS)) {
                log.warn("Sync worker {}: {} job(s) still running after {}s — interrupting",
                    workerId, inFlight.size(), shutdownAwaitSeconds);
                pool.shutdownNow();
                pool.awaitTermination(2, TimeUnit.SECONDS);
            }
        } catch (InterruptedException e) {
            pool.shutdownNow();
            Thread.currentThread().interrupt();
        }
        log.info("Sync worker {} stopped", workerId);
    }

    @Override
    public boolean isRunning() {
        return running;
    }

    @Override
    public int getPhase() {
        return Integer.MAX_VALUE;
    }

    /** Also covers a failed startup, where lifecycle stop is never called but beans are destroyed. */
    @PreDestroy
    void destroy() {
        stop();
    }

    /** Poll for work. Push/manual triggers enqueue instantly; this just picks jobs up. */
    @Scheduled(fixedDelay = 5_000, initialDelay = 10_000)
    public void poll() {
        if (stopping) return;
        try {
            int capacity = concurrency - inFlight.size();
            if (capacity <= 0) return;

            List<SyncJob> queued = jobService.nextQueued(capacity);
            for (SyncJob job : queued) {
                if (stopping) break;
                // One sync per user at a time: a second would only find the mailbox locked.
                if (job.getUser() != null && jobService.hasRunningJob(job.getUser().getId())) continue;
                if (!inFlight.add(job.getId())) continue;          // already running here
                if (!jobService.claim(job.getId(), workerId)) {     // lost the race
                    inFlight.remove(job.getId());
                    continue;
                }
                if (stopping) {
                    // Claimed in the instant before shutdown: hand it straight back.
                    inFlight.remove(job.getId());
                    jobService.release(job.getId());
                    break;
                }
                try {
                    submit(job);
                } catch (RejectedExecutionException rejected) {
                    inFlight.remove(job.getId());
                    jobService.release(job.getId());
                    break;
                }
            }
        } catch (Exception e) {
            if (stopping) return;
            log.error("Sync worker poll failed: {}", e.getMessage());
        }
    }

    private void submit(SyncJob job) {
        pool.submit(() -> {
            try {
                runner.run(job.getId());
            } catch (Throwable t) {
                // Caught here as well as in the runner: an error escaping this lambda
                // would kill the pool thread silently and shrink capacity for good.
                if (stopping) {
                    log.info("Sync job {} cut short by shutdown ({}); left for the next start", job.getId(), t.getMessage());
                    return;
                }
                log.error("Unhandled error in sync job {}", job.getId(), t);
                jobService.fail(job.getId(), t.getMessage());
            } finally {
                inFlight.remove(job.getId());
            }
        });
    }

    /**
     * Safety net for jobs whose worker died without releasing them. A job claimed before this
     * process started cannot be ours, so it is requeued as soon as its sync lock goes stale
     * (3 minutes) — a restart quicker than that used to leave it RUNNING for the full window,
     * with every job queued behind it, including the Full Sync the user had just asked for.
     */
    @Scheduled(fixedDelay = 120_000, initialDelay = 240_000)
    public void reclaimStale() {
        if (stopping) return;
        try {
            jobService.requeueStale(Duration.between(startedAt, LocalDateTime.now()), syncLockService::isHeld);
            jobService.requeueStale(Duration.ofMinutes(staleAfterMinutes), syncLockService::isHeld);
        } catch (Exception e) {
            log.warn("Stale-job reclaim failed: {}", e.getMessage());
        }
    }
}
