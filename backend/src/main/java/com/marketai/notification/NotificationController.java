package com.marketai.notification;

import com.marketai.auth.entity.User;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.time.Instant;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/notifications")
public class NotificationController {

    public record NotificationDto(Long id, String type, String title, String body, String link, Instant createdAt, boolean read) {}

    private final NotificationService service;

    public NotificationController(NotificationService service) { this.service = service; }

    @GetMapping
    public Map<String, Object> list(@AuthenticationPrincipal User user) {
        List<NotificationDto> items = service.recent(user.getId()).stream()
            .map(n -> new NotificationDto(n.getId(), n.getType(), n.getTitle(), n.getBody(), n.getLink(), n.getCreatedAt(), n.getReadAt() != null))
            .toList();
        return Map.of("unread", service.unreadCount(user.getId()), "items", items);
    }

    @PostMapping("/{id}/read")
    public ResponseEntity<Void> read(@AuthenticationPrincipal User user, @PathVariable Long id) {
        return service.markRead(user.getId(), id) ? ResponseEntity.noContent().build() : ResponseEntity.notFound().build();
    }

    @PostMapping("/read-all")
    public Map<String, Integer> readAll(@AuthenticationPrincipal User user) {
        return Map.of("marked", service.markAllRead(user.getId()));
    }
}
