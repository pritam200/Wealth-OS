package com.marketai.gmail.service;

import com.marketai.ai.review.entity.ReviewStatus;
import com.marketai.ai.review.repository.EmailReviewItemRepository;
import com.marketai.auth.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * After an upgrade, settles the review queue that older readers left behind — from stored data only,
 * so it needs neither Gmail nor a model, and runs without waiting for the next sync. Safe to run on
 * every start: closed items stay closed and the work per start is bounded.
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class ReviewReevaluationStartup {

    private final ReviewReevaluationService reevaluation;
    private final EmailReviewItemRepository items;
    private final UserRepository users;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private DuplicateEventReplayService duplicateReplay;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private StoredEmailRereader storedRereader;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private MfFlowRepairService mfRepair;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private RedemptionInProgressService redemptionInProgress;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private MfRedemptionBackfillService redemptionBackfill;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.marketai.dataplatform.service.TransactionProvenanceRepairService provenanceRepair;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private OwnFolioReversalPlanner ownFolioReversalPlanner;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private ExcludedAccounts excludedAccounts;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private FamilyIncomeExclusionService familyIncomeExclusion;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.marketai.sync.service.ShutdownSignal shutdown;

    @Value("${app.review.reevaluate-on-startup:true}")
    private boolean enabled;

    /** Lets the fund-NAV and market caches, which load in the background at start, fill first. */
    @Value("${app.review.reevaluate-startup-delay-seconds:60}")
    private long delaySeconds;

    private boolean stopping() {
        return Thread.currentThread().isInterrupted() || (shutdown != null && shutdown.isStopping());
    }

    @EventListener(ApplicationReadyEvent.class)
    public void onReady() {
        if (!enabled) return;
        // Own thread: there is no @EnableAsync here, and a long queue must not hold up startup.
        Thread t = new Thread(() -> {
            try {
                if (delaySeconds > 0) Thread.sleep(delaySeconds * 1000);
                runStartupPass();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } catch (RuntimeException e) {
                if (shutdown != null && shutdown.isShutdownFailure(e)) {
                    log.info("Startup review re-evaluation stopped cleanly for shutdown");
                } else {
                    log.warn("Startup review re-evaluation failed: {}", e.toString());
                }
            }
        }, "review-reevaluation-startup");
        t.setDaemon(true);
        t.start();
    }

    /**
     * Executes each startup repair & re-evaluation step independently (each step runs in its own
     * transaction and is idempotent on rerun), stopping cleanly between steps if shutdown begins.
     */
    void runStartupPass() {
        if (stopping()) return;
        var allUsers = users.findAll();
        if (ownFolioReversalPlanner != null && excludedAccounts != null) {
            var disowned = excludedAccounts.familyFolioSuffixes();
            for (var user : allUsers) {
                for (String suffix : disowned) {
                    if (stopping()) return;
                    try {
                        ownFolioReversalPlanner.applyDisowned(user.getId(), suffix);
                    } catch (RuntimeException ex) {
                        if (shutdown != null && shutdown.isShutdownFailure(ex)) return;
                        log.warn("Startup disowned-folio reversal failed for user {} suffix {}: {}",
                            user.getId(), suffix, ex.toString());
                    }
                }
            }
        }
        if (familyIncomeExclusion != null) {
            for (var user : allUsers) {
                if (stopping()) return;
                try {
                    familyIncomeExclusion.apply(user.getId());
                } catch (RuntimeException ex) {
                    if (shutdown != null && shutdown.isShutdownFailure(ex)) return;
                    log.warn("Startup family income exclusion failed for user {}: {}", user.getId(), ex.toString());
                }
            }
        }
        if (stopping()) return;
        for (Long userId : items.findUserIdsWithStatus(ReviewStatus.PENDING)) {
            if (stopping()) return;
            try {
                users.findById(userId).ifPresent(user -> reevaluation.reevaluate(user, false));
            } catch (RuntimeException ex) {
                if (shutdown != null && shutdown.isShutdownFailure(ex)) return;
                log.warn("Startup review re-evaluation failed for user {}: {}", userId, ex.toString());
            }
        }
        for (var user : allUsers) {
            if (stopping()) return;
            if (mfRepair != null) {
                try { mfRepair.bookRecentMandateDebits(user, null); }
                catch (RuntimeException ex) {
                    if (shutdown != null && shutdown.isShutdownFailure(ex)) return;
                    log.warn("Startup mandate SIP booking failed for user {}: {}", user.getId(), ex.toString());
                }
            }
            if (stopping()) return;
            if (duplicateReplay != null) {
                try { duplicateReplay.replayForUser(user.getId()); }
                catch (RuntimeException ex) {
                    if (shutdown != null && shutdown.isShutdownFailure(ex)) return;
                    log.warn("Startup duplicate replay failed for user {}: {}", user.getId(), ex.toString());
                }
            }
            if (stopping()) return;
            if (redemptionBackfill != null) {
                try { redemptionBackfill.backfillForUser(user); }
                catch (RuntimeException ex) {
                    if (shutdown != null && shutdown.isShutdownFailure(ex)) return;
                    log.warn("Startup redemption backfill failed for user {}: {}", user.getId(), ex.toString());
                }
            } else if (redemptionInProgress != null) {
                try { redemptionInProgress.processForUser(user); }
                catch (RuntimeException ex) {
                    if (shutdown != null && shutdown.isShutdownFailure(ex)) return;
                    log.warn("Startup redemption-in-progress check failed for user {}: {}", user.getId(), ex.toString());
                }
            }
            if (stopping()) return;
            if (storedRereader != null) {
                try { storedRereader.rereadMismatchedStatements(user); }
                catch (RuntimeException ex) {
                    if (shutdown != null && shutdown.isShutdownFailure(ex)) return;
                    log.warn("Startup statement totals re-read failed for user {}: {}", user.getId(), ex.toString());
                }
            }
            if (stopping()) return;
            if (provenanceRepair != null) {
                try { provenanceRepair.repairForUser(user.getId()); }
                catch (RuntimeException ex) {
                    if (shutdown != null && shutdown.isShutdownFailure(ex)) return;
                    log.warn("Startup provenance repair failed for user {}: {}", user.getId(), ex.toString());
                }
            }
        }
    }
}
