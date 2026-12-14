package com.marketai.notification;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;

/** The one way the application tells a user something outside the screen they are on. */
@Service
@RequiredArgsConstructor
public class NotificationService {

    private final UserNotificationRepository repo;

    /** Stores the notification unless one with the same dedupe key already exists for the user. */
    @Transactional
    public boolean notify(Long userId, String type, String title, String body, String link, String dedupeKey) {
        if (dedupeKey != null && repo.existsByUserIdAndDedupeKey(userId, dedupeKey)) return false;
        repo.save(UserNotification.builder()
            .userId(userId).type(type).title(trim(title, 200)).body(body).link(trim(link, 200))
            .dedupeKey(trim(dedupeKey, 200)).build());
        return true;
    }

    @Transactional(readOnly = true)
    public List<UserNotification> recent(Long userId) {
        return repo.findTop100ByUserIdOrderByCreatedAtDesc(userId);
    }

    @Transactional(readOnly = true)
    public long unreadCount(Long userId) {
        return repo.countByUserIdAndReadAtIsNull(userId);
    }

    @Transactional
    public boolean markRead(Long userId, Long id) {
        return repo.findByIdAndUserId(id, userId).map(n -> {
            if (n.getReadAt() == null) n.setReadAt(Instant.now());
            return true;
        }).orElse(false);
    }

    @Transactional
    public int markAllRead(Long userId) {
        return repo.markAllRead(userId, Instant.now());
    }

    private static String trim(String s, int max) {
        return s == null || s.length() <= max ? s : s.substring(0, max - 1) + "…";
    }
}
