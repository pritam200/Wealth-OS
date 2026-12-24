package com.marketai.notification;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.Instant;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class NotificationServiceTest {

    private UserNotificationRepository repo;
    private NotificationService service;

    @BeforeEach
    void setUp() {
        repo = mock(UserNotificationRepository.class);
        service = new NotificationService(repo);
    }

    @Test
    void aNotificationWithAnExistingDedupeKeyIsNotStoredTwice() {
        when(repo.existsByUserIdAndDedupeKey(1L, "bill-42-due")).thenReturn(true);

        assertThat(service.notify(1L, "BILL_DUE", "Card bill due", "₹12,000 due on 5 Jan", "/cards", "bill-42-due")).isFalse();
        verify(repo, never()).save(any());
    }

    @Test
    void longFieldsAreTrimmedToTheirColumnsWithAnEllipsis() {
        String title = "t".repeat(250);
        String link = "/x/" + "y".repeat(300);

        assertThat(service.notify(1L, "INFO", title, "body", link, null)).isTrue();

        ArgumentCaptor<UserNotification> saved = ArgumentCaptor.forClass(UserNotification.class);
        verify(repo).save(saved.capture());
        assertThat(saved.getValue().getTitle()).hasSize(200).endsWith("…");
        assertThat(saved.getValue().getLink()).hasSize(200).endsWith("…");
        assertThat(saved.getValue().getUserId()).isEqualTo(1L);
        assertThat(saved.getValue().getDedupeKey()).isNull();
    }

    @Test
    void markReadOnlyTouchesTheUsersOwnUnreadNotificationAndKeepsTheFirstReadTime() {
        Instant firstRead = Instant.parse("2026-12-01T00:00:00Z");
        UserNotification read = UserNotification.builder().id(5L).userId(1L).readAt(firstRead).build();
        UserNotification unread = UserNotification.builder().id(6L).userId(1L).build();
        when(repo.findByIdAndUserId(5L, 1L)).thenReturn(Optional.of(read));
        when(repo.findByIdAndUserId(6L, 1L)).thenReturn(Optional.of(unread));
        when(repo.findByIdAndUserId(7L, 1L)).thenReturn(Optional.empty());

        assertThat(service.markRead(1L, 5L)).isTrue();
        assertThat(read.getReadAt()).isEqualTo(firstRead);
        assertThat(service.markRead(1L, 6L)).isTrue();
        assertThat(unread.getReadAt()).isNotNull();
        assertThat(service.markRead(1L, 7L)).isFalse();
    }
}
