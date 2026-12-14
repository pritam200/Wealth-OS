package com.marketai.card.benefits.schedule;

import com.marketai.card.benefits.CardBenefitsProperties;
import com.marketai.card.benefits.domain.CardBenefitRefreshRun;
import com.marketai.card.benefits.domain.RefreshStatus;
import com.marketai.card.benefits.service.CardBenefitRefreshService;
import com.marketai.common.jobs.JobHealthRecorder;
import com.marketai.sync.service.ShutdownSignal;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * The timer. Weekly by default (Sunday 03:00 Asia/Kolkata); set
 * {@code cards.benefits.refresh.cron=0 0 3 * * *} for daily, or {@code -} to switch the timer off
 * and refresh only on demand. The run itself is {@link CardBenefitRefreshService}'s, which refuses to
 * overlap another run, so a slow run never stacks up behind the next tick.
 */
@Component
public class CardBenefitRefreshScheduler {

    private static final Logger log = LoggerFactory.getLogger(CardBenefitRefreshScheduler.class);

    private final CardBenefitRefreshService service;
    private final CardBenefitsProperties props;
    private final JobHealthRecorder jobHealth;
    private final ShutdownSignal shutdown;

    public CardBenefitRefreshScheduler(CardBenefitRefreshService service, CardBenefitsProperties props,
                                       JobHealthRecorder jobHealth, ShutdownSignal shutdown) {
        this.service = service; this.props = props; this.jobHealth = jobHealth; this.shutdown = shutdown;
    }

    @Scheduled(cron = "${cards.benefits.refresh.cron:0 0 3 * * SUN}", zone = "${cards.benefits.refresh.zone:Asia/Kolkata}")
    public void scheduledRefresh() {
        if (!props.isEnabled()) {
            log.debug("Card benefits refresh is disabled (cards.benefits.enabled=false)");
            return;
        }
        if (shutdown.isStopping()) return;
        jobHealth.record("card-benefits-refresh", run -> {
            CardBenefitRefreshRun result = service.runScheduled().orElse(null);
            if (result == null) return;
            if (result.getStatus() == RefreshStatus.FAILED) {
                throw new IllegalStateException("refresh failed: " + firstLine(result.getErrors()));
            }
            if (result.getStatus() == RefreshStatus.PARTIAL) {
                run.failed("run " + result.getId(), new RuntimeException(result.getSourcesFailed() + " source(s) unavailable or unreadable"));
            }
        });
    }

    private static String firstLine(String s) {
        if (s == null) return "no detail recorded";
        int i = s.indexOf('\n');
        return i < 0 ? s : s.substring(0, i);
    }
}
