package com.marketai.notification;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

public interface UserNotificationRepository extends JpaRepository<UserNotification, Long> {
    List<UserNotification> findTop100ByUserIdOrderByCreatedAtDesc(Long userId);
    Optional<UserNotification> findByIdAndUserId(Long id, Long userId);
    boolean existsByUserIdAndDedupeKey(Long userId, String dedupeKey);
    long countByUserIdAndReadAtIsNull(Long userId);

    @Modifying
    @Query("update UserNotification n set n.readAt = :at where n.userId = :userId and n.readAt is null")
    int markAllRead(Long userId, Instant at);
}
