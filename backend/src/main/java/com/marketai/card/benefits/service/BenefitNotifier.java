package com.marketai.card.benefits.service;

import com.marketai.card.benefits.detect.DetectionResult;
import com.marketai.card.benefits.product.CardProduct;
import com.marketai.notification.NotificationService;
import org.springframework.stereotype.Component;

import java.util.List;

/** Tells the users who hold a card what changed in its benefits. */
@Component
public class BenefitNotifier {

    public static final String TYPE = "CARD_BENEFIT_CHANGE";
    /** Where the benefits screen lives; see frontend/src/navigation/registry.tsx. */
    public static final String LINK = "/?tab=31";

    private static final int MAX_LINES = 8;

    private final NotificationService notifications;

    public BenefitNotifier(NotificationService notifications) { this.notifications = notifications; }

    /** A holder of the card: {@code confirmed} false when their variant is a guess. */
    public record Holder(Long userId, boolean confirmed) {}

    /** @return how many users were notified */
    public int notifyChanges(CardProduct product, List<DetectionResult.Event> material, List<Holder> holders, Long runId) {
        if (material.isEmpty() || holders.isEmpty()) return 0;
        StringBuilder body = new StringBuilder();
        int shown = 0;
        for (DetectionResult.Event e : material) {
            if (shown++ >= MAX_LINES) break;
            body.append("• ").append(e.summary()).append('\n');
        }
        if (material.size() > MAX_LINES) body.append("• and ").append(material.size() - MAX_LINES).append(" more changes\n");
        int count = 0;
        for (Holder h : holders) {
            String title = (material.size() == 1 ? "Card benefit changed: " : "Card benefits changed: ") + product.cardName();
            String text = h.confirmed() ? body.toString()
                : "Confirm which variant your card is to see if this applies to you.\n" + body;
            if (notifications.notify(h.userId(), TYPE, title, text.trim(), LINK, "card-benefits:" + product.key() + ":" + runId)) count++;
        }
        return count;
    }

}
