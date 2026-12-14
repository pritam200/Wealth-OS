package com.marketai.gmail.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class GmailRetryBackoffTest {

    @Test
    @DisplayName("failed messages retry after 5 minutes, then 30 minutes, then 6 hours")
    void backoffScheduleIsFiveThirtyMinutesSixHours() {
        assertThat(GmailSyncService.retryBackoffSeconds(1)).isEqualTo(5 * 60L);
        assertThat(GmailSyncService.retryBackoffSeconds(2)).isEqualTo(30 * 60L);
        assertThat(GmailSyncService.retryBackoffSeconds(3)).isEqualTo(6 * 60 * 60L);
        assertThat(GmailSyncService.retryBackoffSeconds(6)).isEqualTo(6 * 60 * 60L);
    }
}
