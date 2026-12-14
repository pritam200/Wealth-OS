package com.marketai.notification;

import jakarta.persistence.*;
import lombok.*;

import java.time.Instant;

/** An item in a user's inbox: something the application noticed and wants them to see. */
@Entity
@Table(name = "user_notifications",
    uniqueConstraints = @UniqueConstraint(name = "uq_user_notification_dedupe", columnNames = {"user_id", "dedupe_key"}),
    indexes = @Index(name = "idx_user_notification_user", columnList = "user_id, created_at"))
@Getter @Setter @Builder @NoArgsConstructor @AllArgsConstructor
public class UserNotification {

    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "user_id", nullable = false)
    private Long userId;

    @Column(nullable = false, length = 40)
    private String type;

    @Column(nullable = false, length = 200)
    private String title;

    @Column(columnDefinition = "TEXT")
    private String body;

    /** In-app destination, e.g. "/?tab=31". */
    @Column(length = 200)
    private String link;

    /** Makes a notification idempotent: the same key is never stored twice for a user. */
    @Column(name = "dedupe_key", length = 200)
    private String dedupeKey;

    @Column(name = "read_at")
    private Instant readAt;

    @Column(name = "created_at", nullable = false, updatable = false)
    @Builder.Default
    private Instant createdAt = Instant.now();
}
