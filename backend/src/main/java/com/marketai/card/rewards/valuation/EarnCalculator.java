package com.marketai.card.rewards.valuation;

import com.marketai.card.rewards.domain.CapMode;
import com.marketai.card.rewards.domain.RewardDataStatus;
import com.marketai.card.rewards.domain.RuleKind;
import com.marketai.card.rewards.spi.EarnRuleView;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.*;

/**
 * Works out how many points one purchase earns on one card.
 *
 * <p>Three behaviours here decide whether the ranking is right or only plausible:
 * <ul>
 *   <li><b>Specific beats general, not richer beats poorer.</b> A card paying 1 point per ₹100 on
 *       insurance and 3 points on everything else must pay 1 on insurance. Rules are picked by
 *       priority; the rate never decides.</li>
 *   <li><b>Points are earned in whole blocks.</b> ₹499 at 1 point per ₹100 is 4 points. Issuers
 *       round down and the difference is real money at scale.</li>
 *   <li><b>Caps clip points, not spend.</b> A bonus capped at 5,000 points a month still earns the
 *       base rate beyond it when the issuer says so ({@link CapMode#BONUS_ONLY}); when it does not,
 *       the capped category simply stops earning ({@link CapMode#TOTAL}).</li>
 * </ul>
 */
public final class EarnCalculator {

    /** GST charged on issuer fees. */
    public static final BigDecimal GST = new BigDecimal("0.18");

    private EarnCalculator() {}

    public static EarnResult compute(List<EarnRuleView> rules, SpendContext ctx, Map<String, Long> capUsed) {
        if (rules == null || rules.isEmpty()) return EarnResult.none("No earn rules stored for this programme.");
        BigDecimal amount = ctx.amount() == null ? BigDecimal.ZERO : ctx.amount();
        LocalDate date = ctx.date() == null ? LocalDate.now() : ctx.date();
        Map<String, Long> used = capUsed == null ? Map.of() : capUsed;
        List<String> notes = new ArrayList<>();

        List<EarnRuleView> matching = new ArrayList<>();
        boolean channelUnknownSkipped = false;
        for (EarnRuleView r : rules) {
            if (!r.effectiveOn(date)) continue;
            if (!dayMatches(r.dayType(), date)) continue;
            if (!channelMatches(r.channel(), ctx.online())) {
                channelUnknownSkipped |= ctx.online() == null;
                continue;
            }
            if (!slabMatches(r, ctx.annualCardSpend())) continue;
            if (!selectorMatches(r, ctx)) continue;
            matching.add(r);
        }
        if (channelUnknownSkipped) {
            notes.add("Online/offline was not specified, so rules that depend on the channel were skipped.");
        }
        if (matching.isEmpty()) return EarnResult.none("No earn rule matches this spend.");

        matching.sort(Comparator.comparingInt(EarnRuleView::priority).reversed()
            .thenComparing(EarnRuleView::ruleKey));
        EarnRuleView winner = matching.get(0);

        List<String> unverified = new ArrayList<>();
        if (winner.status() != RewardDataStatus.VERIFIED) unverified.add(winner.label());
        BigDecimal surcharge = surcharge(winner, amount);

        if (winner.kind() == RuleKind.EXCLUDED) {
            return new EarnResult(0, 0, winner.ruleKey(), winner.label(), true, winner.label(),
                false, null, surcharge, unverified, notes);
        }

        long raw = pointsFor(winner, amount);
        long base = raw;
        if (winner.kind() == RuleKind.ACCELERATED) {
            base = matching.stream().filter(r -> r.kind() == RuleKind.BASE).findFirst()
                .map(r -> pointsFor(r, amount)).orElse(0L);
        }
        if (winner.annualSpendFrom() != null && ctx.annualCardSpend() == null) {
            notes.add("Earn depends on this card's anniversary-year spend, which is not tracked; "
                + "the lowest slab is assumed.");
        }

        long points = raw;
        boolean capReached = false;
        Long remainingAfter = null;
        if (winner.monthlyCapPoints() != null) {
            long usedSoFar = Math.max(0, used.getOrDefault(winner.effectiveCapGroup(), 0L));
            long remaining = Math.max(0, winner.monthlyCapPoints() - usedSoFar);
            CapMode mode = winner.capMode() == null ? CapMode.TOTAL : winner.capMode();
            if (mode == CapMode.BONUS_ONLY) {
                long bonus = Math.max(0, raw - base);
                long granted = Math.min(bonus, remaining);
                points = base + granted;
                capReached = granted < bonus;
                remainingAfter = remaining - granted;
            } else {
                points = Math.min(raw, remaining);
                capReached = points < raw;
                remainingAfter = remaining - points;
            }
            if (capReached) {
                notes.add(String.format("Capped at %,d points a month (%,d already used): this spend earns %,d of the %,d it would otherwise.",
                    winner.monthlyCapPoints(), usedSoFar, points, raw));
            }
        }
        return new EarnResult(points, base, winner.ruleKey(), winner.label(), false, null, capReached, remainingAfter, surcharge,
            unverified, notes);
    }

    static long pointsFor(EarnRuleView rule, BigDecimal amount) {
        if (rule.pointsPerBlock() == null || rule.blockAmount() == null || rule.blockAmount().signum() <= 0) return 0;
        if (rule.minTxnAmount() != null && amount.compareTo(rule.minTxnAmount()) < 0) return 0;
        BigDecimal blocks = amount.divide(rule.blockAmount(), 0, RoundingMode.DOWN);
        return blocks.multiply(rule.pointsPerBlock()).setScale(0, RoundingMode.DOWN).longValue();
    }

    private static BigDecimal surcharge(EarnRuleView rule, BigDecimal amount) {
        if (rule.surchargePct() == null || rule.surchargePct().signum() <= 0) return BigDecimal.ZERO;
        return amount.multiply(rule.surchargePct()).divide(BigDecimal.valueOf(100), 4, RoundingMode.HALF_UP)
            .multiply(BigDecimal.ONE.add(GST)).setScale(2, RoundingMode.HALF_UP);
    }

    private static boolean dayMatches(String dayType, LocalDate date) {
        if (dayType == null || dayType.equalsIgnoreCase("ANY")) return true;
        boolean weekend = date.getDayOfWeek() == DayOfWeek.SATURDAY || date.getDayOfWeek() == DayOfWeek.SUNDAY;
        return dayType.equalsIgnoreCase("WEEKEND") ? weekend : !weekend;
    }

    private static boolean channelMatches(String channel, Boolean online) {
        if (channel == null || channel.equalsIgnoreCase("ANY")) return true;
        if (online == null) return false;
        return channel.equalsIgnoreCase("ONLINE") == online;
    }

    private static boolean slabMatches(EarnRuleView r, BigDecimal annualSpend) {
        if (r.annualSpendFrom() == null && r.annualSpendTo() == null) return true;
        BigDecimal s = annualSpend == null ? BigDecimal.ZERO : annualSpend;
        if (r.annualSpendFrom() != null && s.compareTo(r.annualSpendFrom()) < 0) return false;
        return r.annualSpendTo() == null || s.compareTo(r.annualSpendTo()) < 0;
    }

    private static boolean selectorMatches(EarnRuleView r, SpendContext ctx) {
        if (!r.hasSelector()) return true;
        if (r.category() != null && !r.category().isBlank()
            && r.category().equalsIgnoreCase(ctx.category())) return true;
        if (ctx.merchant() != null) {
            String m = ctx.merchant().toLowerCase(Locale.ROOT);
            for (String k : r.merchantList()) if (m.contains(k)) return true;
        }
        return r.mccMatches(ctx.mcc());
    }
}
