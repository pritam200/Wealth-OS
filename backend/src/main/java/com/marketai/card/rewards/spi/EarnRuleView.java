package com.marketai.card.rewards.spi;

import com.marketai.card.rewards.domain.CapMode;
import com.marketai.card.rewards.domain.RewardDataStatus;
import com.marketai.card.rewards.domain.RuleKind;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/** Read model of one earn rule; see {@link com.marketai.card.rewards.domain.RewardEarnRule}. */
public record EarnRuleView(String ruleKey, String label, RuleKind kind, String category,
                           String merchantKeywords, String mccRanges, String channel, String dayType,
                           BigDecimal pointsPerBlock, BigDecimal blockAmount, BigDecimal minTxnAmount,
                           Long monthlyCapPoints, String capGroup, CapMode capMode,
                           BigDecimal annualSpendFrom, BigDecimal annualSpendTo, BigDecimal surchargePct,
                           int priority, LocalDate effectiveFrom, LocalDate effectiveTo,
                           RewardDataStatus status, String sourceUrl, String notes) {

    public boolean hasSelector() {
        return notBlank(category) || notBlank(merchantKeywords) || notBlank(mccRanges);
    }

    public boolean effectiveOn(LocalDate date) {
        if (effectiveFrom != null && date.isBefore(effectiveFrom)) return false;
        return effectiveTo == null || !date.isAfter(effectiveTo);
    }

    public List<String> merchantList() {
        if (!notBlank(merchantKeywords)) return List.of();
        return Arrays.stream(merchantKeywords.split(",")).map(s -> s.trim().toLowerCase(Locale.ROOT))
            .filter(s -> !s.isEmpty()).toList();
    }

    public boolean mccMatches(String mcc) {
        if (!notBlank(mccRanges) || mcc == null || mcc.isBlank()) return false;
        int code;
        try { code = Integer.parseInt(mcc.trim()); } catch (NumberFormatException e) { return false; }
        for (String part : mccRanges.split(",")) {
            String p = part.trim();
            if (p.isEmpty()) continue;
            try {
                if (p.contains("-")) {
                    String[] ends = p.split("-");
                    if (code >= Integer.parseInt(ends[0].trim()) && code <= Integer.parseInt(ends[1].trim())) return true;
                } else if (code == Integer.parseInt(p)) {
                    return true;
                }
            } catch (NumberFormatException ignored) {
                // A malformed range from a data update must not break ranking; it simply never matches.
            }
        }
        return false;
    }

    /** Cap group that bounds this rule, defaulting to the rule itself. */
    public String effectiveCapGroup() {
        return notBlank(capGroup) ? capGroup : ruleKey;
    }

    private static boolean notBlank(String s) { return s != null && !s.isBlank(); }
}
