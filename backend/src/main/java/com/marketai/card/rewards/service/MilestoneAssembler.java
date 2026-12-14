package com.marketai.card.rewards.service;

import com.marketai.card.rewards.api.RewardDtos.MilestoneDto;
import com.marketai.card.rewards.domain.MilestoneKind;
import com.marketai.card.rewards.domain.RewardDataStatus;
import com.marketai.card.rewards.domain.ValuationMode;
import com.marketai.card.rewards.spi.Applicability;
import com.marketai.card.rewards.spi.MilestoneProgressProvider;
import com.marketai.card.rewards.spi.MilestoneProgressProvider.MilestoneProgress;
import com.marketai.card.rewards.spi.MilestoneStatus;
import com.marketai.card.rewards.valuation.PointValuation;
import com.marketai.card.rewards.valuation.RedemptionQuote;
import com.marketai.card.rewards.valuation.SpendContext;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.*;

/**
 * Turns raw milestone progress into what the app shows and what ranking counts. A milestone adds value
 * to a purchase only when all of this holds: it is verified, it applies to the card's confirmed variant,
 * it is in progress, the purchase counts toward it, and the purchase alone reaches the remaining
 * threshold. Anything short of that is shown with the reason it is not counted.
 */
@Component
@RequiredArgsConstructor
public class MilestoneAssembler {

    private final List<MilestoneProgressProvider> providers;

    public record Result(List<MilestoneDto> milestones, BigDecimal countedValue, List<String> caveats) {
        static Result empty() { return new Result(List.of(), BigDecimal.ZERO, List.of()); }
    }

    /**
     * @param valuation the programme's valuation at a reference balance, used to value points rewards; may be null
     * @param spend     the prospective purchase, or null to list progress with nothing counted (the wallet)
     */
    public Result assemble(Long userId, Long cardId, String programKey, boolean variantAssumed, LocalDate on,
                           PointValuation valuation, ValuationMode mode, SpendContext spend) {
        List<MilestoneProgress> all = new ArrayList<>();
        for (MilestoneProgressProvider p : providers) all.addAll(p.progressFor(userId, cardId, programKey, on, variantAssumed));
        if (all.isEmpty()) return Result.empty();

        BigDecimal perPoint = perPoint(valuation, mode);
        List<MilestoneDto> out = new ArrayList<>();
        List<String> caveats = new ArrayList<>();
        BigDecimal counted = BigDecimal.ZERO;
        boolean anyProgress = false, needsIssueDate = false, needsBillingDay = false, noData = false;

        for (MilestoneProgress p : all) {
            BigDecimal value = rewardValue(p, perPoint);
            boolean wouldUnlock = spend != null && wouldUnlock(p, spend);
            String reason = notCountedReason(p, value, mode);
            boolean count = wouldUnlock && reason == null;
            BigDecimal countedValue = count ? value : BigDecimal.ZERO;
            counted = counted.add(countedValue);
            anyProgress |= p.hasProgress();
            needsIssueDate |= p.status() == MilestoneStatus.NEEDS_ISSUE_DATE;
            needsBillingDay |= p.status() == MilestoneStatus.NEEDS_BILLING_DAY;
            noData |= p.status() == MilestoneStatus.NO_DATA;

            String note = conditionNote(p, value, count, wouldUnlock, reason);
            out.add(toDto(p, value, count, countedValue, wouldUnlock, note));

            if (spend != null && wouldUnlock) {
                if (count) {
                    caveats.add(String.format("Conditional: this purchase would complete \"%s\" (₹%s of ₹%s so far), worth ₹%s once claimed.",
                        p.name(), money(p.eligibleSpend()), money(p.thresholdInr()), money(value)));
                } else if (p.kind() == MilestoneKind.ACCESS_GATE) {
                    caveats.add(String.format("This purchase would meet the ₹%s gate for \"%s\" next period; no rupee value is counted.",
                        money(p.thresholdInr()), p.name()));
                } else if (value != null && value.signum() > 0) {
                    caveats.add(String.format("This purchase would complete \"%s\" but its ₹%s is not counted: %s.",
                        p.name(), money(value), reason));
                }
            }
        }
        if (!anyProgress) {
            if (noData) caveats.add("Milestone progress is not tracked for this card (no recent transactions), so no milestone value is counted.");
            else if (needsIssueDate) caveats.add("Set this card's issue date to track its welcome and card-year milestones.");
            else if (needsBillingDay) caveats.add("Save this card's billing day to track its statement-cycle milestones.");
            else caveats.add("Milestone progress is not tracked for this card (no recent transactions), so no milestone value is counted.");
        }
        return new Result(out, counted.setScale(2, RoundingMode.HALF_UP), caveats);
    }

    static boolean wouldUnlock(MilestoneProgress p, SpendContext spend) {
        if (p.status() != MilestoneStatus.IN_PROGRESS || p.spendRemaining() == null || p.spendRemaining().signum() <= 0) return false;
        if (spend.amount() == null || spend.date() == null || p.windowStart() == null) return false;
        if (spend.date().isBefore(p.windowStart()) || spend.date().isAfter(p.windowEnd())) return false;
        if (!spendCounts(p, spend)) return false;
        return spend.amount().compareTo(p.spendRemaining()) >= 0;
    }

    static boolean spendCounts(MilestoneProgress p, SpendContext spend) {
        String category = spend.category() == null ? "" : spend.category().toLowerCase(Locale.ROOT);
        if (p.excludedCategories().contains(category)) return false;
        String merchant = spend.merchant() == null ? "" : spend.merchant().toLowerCase(Locale.ROOT);
        for (String k : p.excludedKeywords()) if (!merchant.isEmpty() && merchant.contains(k)) return false;
        return true;
    }

    /** Why a reached milestone's value is left out of ranking, or null when it is counted. */
    static String notCountedReason(MilestoneProgress p, BigDecimal value, ValuationMode mode) {
        if (p.verification() != RewardDataStatus.VERIFIED) {
            return "the threshold is " + p.verification().name().toLowerCase(Locale.ROOT).replace('_', ' ') + ", not fully backed by the issuer's pages";
        }
        if (p.applicability() != Applicability.CONFIRMED) return "this card's variant is not confirmed";
        if (value == null || value.signum() <= 0) return "no rupee value is stated for it";
        if (mode == ValuationMode.CASH_FLOOR && p.rewardPoints() == null && !p.rewardIsCash()) {
            return "a voucher is not cash, and the cash floor counts only money against your bill";
        }
        return null;
    }

    private static String conditionNote(MilestoneProgress p, BigDecimal value, boolean counted, boolean wouldUnlock, String reason) {
        switch (p.status()) {
            case NO_DATA: return "No recent transactions recorded for this card, so progress is unknown.";
            case NEEDS_ISSUE_DATE: return "Needs the card's issue date.";
            case NEEDS_BILLING_DAY: return "Needs the card's billing day.";
            case NOT_IN_FORCE: return "Not in force on this date.";
            default: break;
        }
        List<String> parts = new ArrayList<>();
        if (p.verification() != RewardDataStatus.VERIFIED) parts.add("Unverified: shown for information");
        if (p.applicability() != Applicability.CONFIRMED) parts.add("Depends on card variant");
        if (counted) parts.add("Conditional: counted because this purchase completes it");
        else if (wouldUnlock && reason != null) parts.add("Not counted: " + reason);
        return parts.isEmpty() ? null : String.join(". ", parts) + ".";
    }

    private static MilestoneDto toDto(MilestoneProgress p, BigDecimal value, boolean counted, BigDecimal countedValue,
                                      boolean wouldUnlock, String note) {
        return new MilestoneDto(p.milestoneKey(), p.name(), p.kind().name(), p.status().name(), p.applicability().name(),
            p.verification().name(), p.thresholdInr(), p.eligibleSpend(), p.spendRemaining(), p.progressPct(),
            p.windowStart(), p.windowEnd(), p.daysLeft(), value == null ? null : value.setScale(2, RoundingMode.HALF_UP),
            p.rewardPoints(), p.rewardLabel(), p.rewardIsCash(), p.unlockedNow(), p.previousSpend(), p.dataThrough(),
            counted, countedValue.setScale(2, RoundingMode.HALF_UP), wouldUnlock, note, p.exclusions(), p.notes(),
            p.sourceUrl(), p.lastVerifiedAt());
    }

    private static BigDecimal rewardValue(MilestoneProgress p, BigDecimal perPoint) {
        if (p.rewardInr() != null) return p.rewardInr();
        if (p.rewardPoints() != null && perPoint != null) return perPoint.multiply(BigDecimal.valueOf(p.rewardPoints()));
        return null;
    }

    /** Rupees per point through the route the chosen mode uses, falling back to the cash floor. */
    static BigDecimal perPoint(PointValuation v, ValuationMode mode) {
        if (v == null) return null;
        RedemptionQuote q = mode == ValuationMode.CASH_FLOOR ? v.cashFloor() : v.chosen();
        if (q == null) q = v.cashFloor();
        return q == null ? null : q.netPerPoint();
    }

    private static String money(BigDecimal v) {
        return v == null ? "0" : String.format("%,.0f", v.setScale(0, RoundingMode.HALF_UP));
    }
}
