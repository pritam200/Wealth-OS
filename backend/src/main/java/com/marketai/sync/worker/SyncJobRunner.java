package com.marketai.sync.worker;

import com.marketai.sync.entity.SyncJobStatus;

import com.google.api.services.gmail.Gmail;
import com.marketai.gmail.dto.GmailSyncResult;
import com.marketai.gmail.entity.GmailToken;
import com.marketai.gmail.repository.GmailTokenRepository;
import com.marketai.gmail.repository.ProcessedEmailRepository;
import com.marketai.gmail.service.GmailClientService;
import com.marketai.gmail.service.GmailIncrementalSyncService;
import com.marketai.gmail.service.GmailSyncService;
import com.marketai.sync.entity.SyncJob;
import com.marketai.sync.entity.SyncJobType;
import com.marketai.sync.repository.SyncJobRepository;
import com.marketai.sync.service.SyncJobService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.List;

/**
 * Executes one sync job.
 *
 * Holds the watermark discipline for incremental sync, because this is the only place that
 * knows whether the delta was fully drained. The rules are not defensive extras — each one
 * corresponds to a documented way of permanently losing a user's transactions.
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class SyncJobRunner {

    public static final int MAX_AUTO_RETRIES = 6;

    private final SyncJobRepository jobRepo;
    private final SyncJobService jobService;
    private final GmailTokenRepository tokenRepo;
    private final GmailClientService gmailClient;
    private final GmailSyncService gmailSyncService;
    private final GmailIncrementalSyncService incrementalService;
    private final ProcessedEmailRepository processedEmailRepo;
    private final com.marketai.reconciliation.service.ReconciliationIssueService issueService;
    private final com.marketai.common.jobs.JobHealthRecorder jobHealth;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.marketai.sync.service.ShutdownSignal shutdown;

    public void run(Long jobId) {
        SyncJob job = jobRepo.findById(jobId).orElse(null);
        if (job == null) {
            log.warn("Sync job {} vanished before it could run", jobId);
            return;
        }
        if (shutdown != null && shutdown.isStopping()) {
            log.info("Sync job {} not started — application is shutting down", jobId);
            releaseForShutdown(jobId);
            return;
        }
        Long userId = job.getUser().getId();
        log.info("Running sync job {} ({}) for user {}", jobId, job.getType(), userId);

        try {
            GmailSyncResult result;
            switch (job.getType()) {
                case GMAIL_INCREMENTAL_SYNC:
                    result = runIncremental(jobId, userId);
                    break;
                case GMAIL_RETRY_FAILED:
                    result = runRetryBacklog(userId);
                    break;
                case GMAIL_FULL_SYNC:
                default:
                    result = runFull(userId, job.getParameters());
                    break;
            }

            if (result != null && GmailSyncService.SYNC_IN_PROGRESS.equals(result.getError())) {
                // Another sync for this mailbox is running (a manual sync, or another instance).
                // Not a failure: the job waits its turn without using up a retry.
                log.info("Sync job {} deferred — a sync for user {} is already running", jobId, userId);
                jobService.release(jobId);
                return;
            }
            if (result != null && GmailSyncService.SYNC_INTERRUPTED.equals(result.getError())) {
                // Shutdown, not a failure: the job goes back in the queue with its attempt
                // returned, and the messages not yet reached stay as they were.
                log.info("Sync job {} interrupted by shutdown — requeued for the next start", jobId);
                releaseForShutdown(jobId);
                return;
            }
            if (result != null && result.getError() != null) {
                jobService.fail(jobId, result.getError());
                return;
            }
            int imported = result != null ? result.getImported() : 0;
            jobService.complete(jobId, outcomeOf(result), summarize(result), imported);
            if (result != null && result.getFailed() > 0 && job.getUser() != null) {
                scheduleFailedMessageRetry(userId, job.getUser(), job.getType());
            }
            // What the sync changed is checked straight away, so the Reconciliation Center
            // reflects it without waiting for the nightly sweep.
            jobHealth.record("reconciliation-after-sync", run -> {
                try {
                    issueService.refresh(userId);
                } catch (org.springframework.dao.DataIntegrityViolationException e) {
                    // The Reconciliation Center refreshed at the same moment and stored the same
                    // new issue first; nothing is lost.
                }
            });

        } catch (Exception e) {
            if (shutdown != null && shutdown.isShutdownFailure(e)) {
                log.info("Sync job {} stopped by shutdown ({}) — requeued for the next start", jobId, e.getClass().getSimpleName());
                releaseForShutdown(jobId);
                return;
            }
            log.error("Sync job {} threw: {}", jobId, e.getMessage(), e);
            jobService.fail(jobId, e.getClass().getSimpleName() + ": " + e.getMessage());
        }
    }

    /** Best effort: the database may already be closing, in which case the stale-job reclaim requeues it. */
    private void releaseForShutdown(Long jobId) {
        try {
            jobService.release(jobId);
        } catch (Exception e) {
            log.info("Sync job {} could not be released during shutdown ({}); stale-job reclaim will requeue it",
                jobId, e.getMessage());
        }
    }

    /**
     * Re-attempts every backlog email (FAILED, a genuine parser gap, or still awaiting review)
     * directly by message id, with no date window — unlike {@link #runFull}, which only rescans
     * a fixed lookback and would never reach a message that first failed months ago. Safe to run
     * repeatedly: {@code doSyncForUser}'s own retry guard is what actually decides which of these
     * ids get re-processed, and downstream dedup (fingerprints, {@code EmailReviewService}'s
     * already-judged guard) prevents a successful retry from double-booking anything.
     */
    private GmailSyncResult runRetryBacklog(Long userId) {
        List<String> messageIds = backlogInPriorityOrder(userId);
        if (messageIds.isEmpty()) {
            log.info("No backlog emails to retry for user {}", userId);
            return null;
        }
        log.info("Retrying {} backlog email(s) for user {}", messageIds.size(), userId);
        return gmailSyncService.syncSpecificMessages(userId, messageIds);
    }

    private void scheduleFailedMessageRetry(Long userId, com.marketai.auth.entity.User user, SyncJobType sourceType) {
        LocalDateTime now = LocalDateTime.now();
        List<com.marketai.gmail.entity.ProcessedEmail> failed = processedEmailRepo.findRetryable(userId).stream()
            .filter(e -> "FAILED".equals(e.getStatus())
                && (e.getRetryCount() == null || e.getRetryCount() < MAX_AUTO_RETRIES))
            .toList();
        if (failed.isEmpty() && sourceType == SyncJobType.GMAIL_RETRY_FAILED) {
            return;
        }
        java.time.Duration delay = failed.stream()
            .map(com.marketai.gmail.entity.ProcessedEmail::getNextRetryAt)
            .filter(java.util.Objects::nonNull)
            .min(LocalDateTime::compareTo)
            .map(at -> {
                java.time.Duration d = java.time.Duration.between(now, at);
                return d.isNegative() || d.isZero() ? java.time.Duration.ofMinutes(1) : d;
            })
            .orElse(java.time.Duration.ofMinutes(1));
        jobService.enqueueWithDelay(user, SyncJobType.GMAIL_RETRY_FAILED, com.marketai.sync.entity.SyncTrigger.SCHEDULED,
            "Auto-retry " + failed.size() + " failed message(s)", delay, MAX_AUTO_RETRIES);
    }

    /**
     * A free-tier Gemini key reads a limited number of emails a day, so the backlog is ordered
     * by what is worth that budget: mail from a known bank, broker, fund house or RTA first, then
     * other mail that was queued for review, then the rest; newest first within each.
     */
    private List<String> backlogInPriorityOrder(Long userId) {
        LocalDateTime now = LocalDateTime.now();
        List<com.marketai.gmail.entity.ProcessedEmail> rows = new java.util.ArrayList<>(processedEmailRepo.findRetryable(userId));
        rows.removeIf(e -> "FAILED".equals(e.getStatus())
            && ((e.getRetryCount() != null && e.getRetryCount() >= MAX_AUTO_RETRIES)
                || (e.getNextRetryAt() != null && e.getNextRetryAt().isAfter(now))));
        rows.sort(java.util.Comparator.comparingInt(SyncJobRunner::backlogRank)); // stable: keeps newest first
        return rows.stream().map(com.marketai.gmail.entity.ProcessedEmail::getGmailMessageId).toList();
    }

    static int backlogRank(com.marketai.gmail.entity.ProcessedEmail e) {
        String domain = com.marketai.document.classify.ClassificationCandidate.email(e.getSender(), e.getSubject(), null).senderDomain();
        if (domain != null && com.marketai.document.classify.IssuerDomainRegistry.issuerFor(domain).isPresent()) return 0;
        if ("UNKNOWN".equals(e.getType()) || "FAILED".equals(e.getStatus())) return 1;
        return 2;
    }

    /** Full window scan. Captures a fresh baseline watermark so later runs can go incremental. */
    private GmailSyncResult runFull(Long userId, String lookback) {
        String window = (lookback == null || lookback.trim().isEmpty()) ? "14d" : lookback.trim();

        // Read the mailbox's current historyId BEFORE scanning. Anything that arrives while the
        // scan runs then falls after this mark and is picked up next time, rather than landing
        // in the gap between "scan finished" and "watermark written".
        String baseline = currentHistoryId(userId);

        GmailSyncResult result = gmailSyncService.syncForUser(userId, window);

        if (result != null && result.getError() == null && baseline != null) {
            persistWatermark(userId, baseline, "baseline captured before full sync");
        }
        return result;
    }

    /**
     * Delta sync. Falls back to a full scan whenever the delta cannot be trusted, and only
     * advances the watermark when every page was drained.
     */
    private GmailSyncResult runIncremental(Long jobId, Long userId) {
        GmailToken token = tokenRepo.findByUserId(userId).orElse(null);
        if (token == null) {
            return errorResult("Gmail not connected.");
        }

        Gmail gmail;
        try {
            gmail = buildGmail(token, userId);
        } catch (Exception e) {
            return errorResult("Could not open Gmail: " + e.getMessage());
        }

        GmailIncrementalSyncService.Delta delta =
            incrementalService.fetchDelta(gmail, token.getLastHistoryId());

        if (!delta.isUsable()) {
            // Documented recovery for an aged-out historyId is a full sync. Anything else
            // would skip every message between the stale mark and now.
            log.info("Incremental sync unusable for user {} ({}) — running full sync", userId, delta.getReason());
            return runFull(userId, "60d"); // watermark may be weeks old; dedupe makes a wide rescan safe
        }

        List<String> ids = delta.getAddedMessageIds();
        jobService.progress(jobId, 0, ids.size());

        GmailSyncResult result = ids.isEmpty() ? null : gmailSyncService.syncSpecificMessages(userId, ids);

        // The watermark moves ONLY on a fully drained delta. A partial read that advanced the
        // mark would permanently skip whatever was left undrained.
        if (delta.isComplete() && (result == null || result.getError() == null)) {
            persistWatermark(userId, delta.getNewHistoryId(), delta.getReason());
        } else if (!delta.isComplete()) {
            log.warn("Delta incomplete for user {} — watermark left at {} so the remainder is retried: {}",
                userId, token.getLastHistoryId(), delta.getReason());
        }

        if (result == null) {
            // Nothing new. Still a successful run — Gmail's history index often lags a
            // notification, and an empty delta is the normal steady state.
            return GmailSyncResult.builder()
                .imported(0).skipped(0).failed(0)
                .summaries(new java.util.ArrayList<>())
                .logEntries(new java.util.ArrayList<>())
                .error(null)
                .build();
        }
        return result;
    }

    private Gmail buildGmail(GmailToken token, Long userId) throws Exception {
        return gmailClient.buildGmailService(token.getAccessToken(), token.getRefreshToken(),
            (newAccess, newRefresh, expiresIn) -> {
                token.setAccessToken(newAccess);
                if (newRefresh != null) token.setRefreshToken(newRefresh);
                token.setExpiresAt(LocalDateTime.now().plusSeconds(expiresIn != null ? expiresIn : 3600));
                tokenRepo.save(token);
            });
    }

    /** Reads the mailbox's current historyId from the profile, or null if unavailable. */
    private String currentHistoryId(Long userId) {
        try {
            GmailToken token = tokenRepo.findByUserId(userId).orElse(null);
            if (token == null) return null;
            Gmail gmail = buildGmail(token, userId);
            java.math.BigInteger id = gmail.users().getProfile("me").execute().getHistoryId();
            return id != null ? id.toString() : null;
        } catch (Exception e) {
            // Not fatal: without a baseline the next run simply stays on the full path.
            log.warn("Could not read profile historyId for user {}: {}", userId, e.getMessage());
            return null;
        }
    }

    /** Applies the monotonic-advance rule and persists. */
    private void persistWatermark(Long userId, String candidate, String why) {
        if (candidate == null) return;
        tokenRepo.findByUserId(userId).ifPresent(t -> {
            String next = incrementalService.advanceWatermark(t.getLastHistoryId(), candidate);
            if (next == null) {
                log.debug("Watermark for user {} not advanced (stored={}, candidate={})",
                    userId, t.getLastHistoryId(), candidate);
                return;
            }
            t.setLastHistoryId(next);
            t.setHistoryIdUpdatedAt(LocalDateTime.now());
            tokenRepo.save(t);
            log.info("Watermark for user {} advanced to {} ({})", userId, next, why);
        });
    }

    private GmailSyncResult errorResult(String error) {
        return GmailSyncResult.builder()
            .imported(0).skipped(0).failed(0)
            .summaries(new java.util.ArrayList<>())
            .logEntries(new java.util.ArrayList<>())
            .error(error)
            .build();
    }

    /** A run that failed some messages, or left something for the user, is not a success. */
    static SyncJobStatus outcomeOf(GmailSyncResult r) {
        if (r == null) return SyncJobStatus.SUCCEEDED;
        if (r.getFailed() > 0) return SyncJobStatus.PARTIAL_SUCCESS;
        if (r.getReconciliation() != null && !"OK".equals(r.getReconciliation().getStatus())) {
            return SyncJobStatus.RECONCILIATION_REQUIRED;
        }
        return SyncJobStatus.SUCCEEDED;
    }

    private String summarize(GmailSyncResult r) {
        if (r == null) return "No new messages.";
        return String.format("imported=%d skipped=%d failed=%d", r.getImported(), r.getSkipped(), r.getFailed());
    }
}
