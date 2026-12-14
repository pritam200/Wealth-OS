package com.marketai.card.benefits.service;

import com.marketai.card.benefits.CardBenefitsProperties;
import com.marketai.card.benefits.domain.CardBenefitRefreshRun;
import com.marketai.card.benefits.domain.RefreshStatus;
import com.marketai.card.benefits.schedule.CardBenefitRefreshScheduler;
import com.marketai.common.jobs.JobHealthRecorder;
import com.marketai.common.jobs.ScheduledJobHealthRepository;
import com.marketai.sync.service.ShutdownSignal;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.scheduling.annotation.Scheduled;

import java.lang.reflect.Method;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@DisplayName("Card benefits scheduler")
class CardBenefitRefreshSchedulerTest {

    private CardBenefitRefreshService service;
    private CardBenefitsProperties props;
    private ShutdownSignal shutdown;
    private ScheduledJobHealthRepository healthRepo;
    private CardBenefitRefreshScheduler scheduler;

    @BeforeEach
    void setUp() {
        service = mock(CardBenefitRefreshService.class);
        props = new CardBenefitsProperties();
        shutdown = new ShutdownSignal();
        healthRepo = mock(ScheduledJobHealthRepository.class);
        scheduler = new CardBenefitRefreshScheduler(service, props, new JobHealthRecorder(healthRepo), shutdown);
    }

    @Test
    void defaultsToWeeklySundayThreeAmKolkata() throws Exception {
        Method m = CardBenefitRefreshScheduler.class.getMethod("scheduledRefresh");
        Scheduled s = m.getAnnotation(Scheduled.class);
        assertThat(s.cron()).isEqualTo("${cards.benefits.refresh.cron:0 0 3 * * SUN}");
        assertThat(s.zone()).isEqualTo("${cards.benefits.refresh.zone:Asia/Kolkata}");
        assertThat(props.getRefresh().getCron()).isEqualTo("0 0 3 * * SUN");
        assertThat(props.getRefresh().getZone()).isEqualTo("Asia/Kolkata");
        assertThat(org.springframework.scheduling.support.CronExpression.parse("0 0 3 * * SUN")).isNotNull();
        assertThat(org.springframework.scheduling.support.CronExpression.parse("0 0 3 * * *")).as("daily option").isNotNull();
    }

    @Test
    void runsTheRefreshWhenEnabled() {
        when(service.runScheduled()).thenReturn(Optional.of(run(RefreshStatus.SUCCEEDED)));
        scheduler.scheduledRefresh();
        verify(service).runScheduled();
    }

    @Test
    void doesNothingWhenDisabled() {
        props.setEnabled(false);
        scheduler.scheduledRefresh();
        verify(service, never()).runScheduled();
    }

    @Test
    void doesNothingWhileTheApplicationIsStopping() {
        shutdown.markStopping();
        scheduler.scheduledRefresh();
        verify(service, never()).runScheduled();
    }

    @Test
    void aFailingRunIsRecordedNotThrownToTheScheduler() {
        when(service.runScheduled()).thenReturn(Optional.of(run(RefreshStatus.FAILED)));
        scheduler.scheduledRefresh();   // must not throw
        verify(healthRepo).save(any());
    }

    @Test
    void anOverlappingTickThatTheServiceDeclinesIsHarmless() {
        when(service.runScheduled()).thenReturn(Optional.empty());
        scheduler.scheduledRefresh();
        verify(service).runScheduled();
    }

    private static CardBenefitRefreshRun run(RefreshStatus status) {
        return CardBenefitRefreshRun.builder().id(1L).status(status).errors("x").build();
    }
}
