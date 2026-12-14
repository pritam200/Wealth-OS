package com.marketai.card.rewards.milestone;

import com.marketai.card.entity.CreditCard;
import com.marketai.card.repository.CreditCardRepository;
import com.marketai.card.rewards.service.RewardCatalogService;
import com.marketai.card.rewards.spi.CapUsageProvider;
import com.marketai.card.rewards.spi.EarnRuleView;
import com.marketai.card.rewards.spi.RewardProgramView;
import com.marketai.card.rewards.valuation.EarnCalculator;
import com.marketai.card.rewards.valuation.EarnResult;
import com.marketai.card.rewards.valuation.SpendContext;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.util.*;

/**
 * Month-to-date points under each capped earn rule, found by replaying the month's real purchases
 * through the same earn engine that prices a new one. The ledger records neither the channel nor the
 * merchant category code of a purchase, so a rule that depends on either is not applied to history;
 * where that matters the used figure is a floor. Refunds are not netted, as issuers' point reversals
 * are not predictable.
 */
@Component
@RequiredArgsConstructor
public class TransactionCapUsageProvider implements CapUsageProvider {

    /** A card with a transaction in this many days is one whose empty month really is empty. */
    static final int TRACKED_WITHIN_DAYS = 90;

    private final RewardCatalogService catalogService;
    private final CreditCardRepository cards;
    private final CardTransactionService transactions;

    @Override
    public Map<String, Long> pointsUsedThisMonth(Long userId, Long cardId, String programKey, LocalDate on) {
        Optional<CreditCard> card = cards.findByIdAndUserId(cardId, userId);
        if (card.isEmpty()) return Map.of();
        RewardProgramView program = catalogService.load().programs().get(programKey);
        if (program == null || program.earnRules().stream().noneMatch(r -> r.monthlyCapPoints() != null)) return Map.of();
        LocalDate asOf = cap(on);
        List<CardTxn> ledger = transactions.ledger(userId, card.get(), asOf.withDayOfMonth(1), asOf);
        return replay(program.earnRules(), ledger);
    }

    @Override
    public boolean tracked(Long userId, Long cardId, LocalDate on) {
        Optional<CreditCard> card = cards.findByIdAndUserId(cardId, userId);
        if (card.isEmpty()) return false;
        LocalDate asOf = cap(on);
        return !transactions.ledger(userId, card.get(), asOf.minusDays(TRACKED_WITHIN_DAYS), asOf).isEmpty();
    }

    /** Uses today when {@code on} is a future date, as history ends today. */
    private static LocalDate cap(LocalDate on) {
        LocalDate today = LocalDate.now();
        return on == null || on.isAfter(today) ? today : on;
    }

    /** Points each cap group has paid out over the ledger, oldest purchase first. Pure, for tests. */
    static Map<String, Long> replay(List<EarnRuleView> rules, List<CardTxn> ledger) {
        Map<String, EarnRuleView> byKey = new HashMap<>();
        for (EarnRuleView r : rules) byKey.put(r.ruleKey(), r);
        Map<String, Long> used = new HashMap<>();
        for (CardTxn t : ledger) {
            if (t.kind() != TxnKind.SPEND || t.amount().signum() <= 0) continue;
            SpendContext ctx = new SpendContext(t.amount(), t.category(), t.merchant(), t.mcc(), null, t.date(), null);
            EarnResult r = EarnCalculator.compute(rules, ctx, used);
            if (r.ruleKey() == null || r.capRemainingAfter() == null) continue;
            EarnRuleView rule = byKey.get(r.ruleKey());
            if (rule == null || rule.monthlyCapPoints() == null) continue;
            used.put(rule.effectiveCapGroup(), Math.max(0, rule.monthlyCapPoints() - r.capRemainingAfter()));
        }
        return used;
    }
}
