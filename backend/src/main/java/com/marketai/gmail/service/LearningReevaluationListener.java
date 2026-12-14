package com.marketai.gmail.service;

import com.marketai.auth.repository.UserRepository;
import com.marketai.learning.LearningChanged;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * Reads the review queue again whenever something the importer learned (or was told to forget) changes, so a
 * correction made on one item settles the others like it without waiting for the next sync. From stored data only:
 * no Gmail call and no model call.
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class LearningReevaluationListener {

    private final ReviewReevaluationService reevaluation;
    private final UserRepository users;

    @org.springframework.beans.factory.annotation.Value("${app.learning.reevaluate-on-change:true}")
    private boolean enabled = true;

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onLearningChanged(LearningChanged event) {
        if (!enabled) return;
        // Own thread: the answer that taught something must return at once, however long the queue is.
        Thread t = new Thread(() -> handle(event.userId(), event.what()), "learning-reevaluation");
        t.setDaemon(true);
        t.start();
    }

    void handle(Long userId, String what) {
        try {
            users.findById(userId).ifPresent(user -> {
                log.info("Re-evaluating the review queue for user {} after: {}", userId, what);
                reevaluation.reevaluate(user, true);
            });
        } catch (RuntimeException e) {
            log.warn("Re-evaluation after learning ({}) failed: {}", what, e.toString());
        }
    }
}
