package com.marketai.card.rewards.service;

import com.marketai.card.rewards.api.RewardDtos.MilestoneDto;
import com.marketai.card.rewards.domain.ActionPerk;
import com.marketai.card.rewards.domain.ChargeKind;
import com.marketai.card.rewards.domain.FrictionCharge;
import com.marketai.card.rewards.domain.RewardDataStatus;
import com.marketai.card.rewards.repo.ActionPerkRepository;
import com.marketai.card.rewards.repo.FrictionChargeRepository;
import com.marketai.card.rewards.spi.MilestoneStatus;
import com.marketai.card.rewards.valuation.SpendContext;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.*;

/**
 * The two benefit buckets that sit beside earn and milestones: costs of using a card a certain way
 * (forex, DCC, category fees) and perks that need the cardholder to act. A cost that is not stored is
 * never assumed to be zero in silence — the ranking says it is missing.
 */
@Service
@RequiredArgsConstructor
public class CardTermsService {

    static final BigDecimal GST = new BigDecimal("0.18");
    /** A purchase this close to a milestone window's end may post after it. */
    static final int SETTLEMENT_RISK_DAYS = 3;

    private final ActionPerkRepository perks;
    private final FrictionChargeRepository charges;

    /** How the purchase is denominated, which decides the currency charges. */
    public enum ForeignSpend {
        NONE, FOREIGN_CURRENCY, DCC;

        public static ForeignSpend parse(String s) {
            if (s == null || s.isBlank()) return NONE;
            try { return valueOf(s.trim().toUpperCase(Locale.ROOT)); } catch (IllegalArgumentException e) { return NONE; }
        }
    }

    /** @param amount rupees deducted from the purchase's value, GST included; notes explain each charge or its absence */
    public record Friction(BigDecimal amount, List<String> notes) {
        static Friction none() { return new Friction(BigDecimal.ZERO, List.of()); }
    }

    public List<ActionPerk> perks(String programKey) {
        return programKey == null ? List.of() : perks.findByProgramKeyAndActiveTrue(programKey);
    }

    public List<FrictionCharge> charges(String programKey) {
        return programKey == null ? List.of() : charges.findByProgramKeyAndActiveTrue(programKey);
    }

    /**
     * @param earnSurcharge the fee the earn rule already charged for this kind of spend; a category fee is
     *                      not charged again on top of it
     */
    public Friction friction(String programKey, SpendContext ctx, ForeignSpend foreign, BigDecimal earnSurcharge) {
        List<FrictionCharge> all = charges(programKey).stream().filter(c -> c.inForce(ctx.date())).toList();
        return friction(all, ctx, foreign, earnSurcharge, programKey != null);
    }

    static Friction friction(List<FrictionCharge> all, SpendContext ctx, ForeignSpend foreign, BigDecimal earnSurcharge,
                             boolean programKnown) {
        BigDecimal total = BigDecimal.ZERO;
        List<String> notes = new ArrayList<>();
        BigDecimal amount = ctx.amount();

        if (foreign != ForeignSpend.NONE) {
            ChargeKind kind = foreign == ForeignSpend.DCC ? ChargeKind.DCC_MARKUP : ChargeKind.FOREX_MARKUP;
            String what = foreign == ForeignSpend.DCC ? "DCC markup" : "Forex markup";
            Optional<FrictionCharge> c = all.stream().filter(x -> x.getKind() == kind && x.getRatePct() != null).findFirst();
            if (c.isPresent()) {
                BigDecimal fee = withGst(pct(amount, c.get().getRatePct()), c.get().isGstApplies());
                total = total.add(fee);
                notes.add(what + " " + plain(c.get().getRatePct()) + "%" + (c.get().isGstApplies() ? " + GST" : "")
                    + ": ₹" + money(fee) + untrusted(c.get()) + ".");
            } else {
                notes.add(what + " for this card is " + (programKnown ? "not stored" : "unknown")
                    + ", so nothing is deducted for it; the real cost is higher. Check the card's MITC.");
            }
        }

        boolean earnCharged = earnSurcharge != null && earnSurcharge.signum() > 0;
        for (FrictionCharge c : all) {
            if (c.getKind() != ChargeKind.CATEGORY_FEE || c.getCategory() == null || c.getRatePct() == null) continue;
            if (!c.getCategory().equalsIgnoreCase(ctx.category())) continue;
            if (earnCharged) continue;
            if ("CALENDAR_MONTH".equals(c.getThresholdBasis())) {
                notes.add(c.getLabel() + ": " + plain(c.getRatePct()) + "% applies to the month's total once it passes ₹"
                    + money(c.getThresholdInr()) + " on this card; not deducted here.");
                continue;
            }
            if (c.getThresholdInr() != null && amount.compareTo(c.getThresholdInr()) <= 0) continue;
            BigDecimal fee = pct(amount, c.getRatePct());
            if (c.getCapInr() != null) fee = fee.min(c.getCapInr());
            fee = withGst(fee, c.isGstApplies());
            total = total.add(fee);
            notes.add(c.getLabel() + ": " + plain(c.getRatePct()) + "% fee" + (c.isGstApplies() ? " + GST" : "")
                + " = ₹" + money(fee) + untrusted(c) + ".");
        }
        return new Friction(total.setScale(2, RoundingMode.HALF_UP), notes);
    }

    /** Things to do so the purchase's value is not lost: perks the purchase can trigger, windows about to close. */
    public List<String> reminders(String programKey, SpendContext ctx, List<MilestoneDto> milestones) {
        List<ActionPerk> list = perks(programKey).stream().filter(p -> p.inForce(ctx.date())).toList();
        return reminders(list, ctx, milestones);
    }

    static List<String> reminders(List<ActionPerk> list, SpendContext ctx, List<MilestoneDto> milestones) {
        List<String> out = new ArrayList<>();
        for (ActionPerk p : list) {
            if (!triggeredBy(p, ctx.category())) continue;
            out.add(perkReminder(p));
        }
        for (MilestoneDto m : milestones == null ? List.<MilestoneDto>of() : milestones) {
            if (!MilestoneStatus.IN_PROGRESS.name().equals(m.status()) || m.daysLeft() == null || m.windowEnd() == null) continue;
            if (m.daysLeft() < 0 || m.daysLeft() > SETTLEMENT_RISK_DAYS) continue;
            out.add("\"" + m.name() + "\" closes on " + m.windowEnd() + ". Spend counts by posting date, so a purchase "
                + "made now may post after that and count toward the next window instead.");
        }
        return out;
    }

    static boolean triggeredBy(ActionPerk p, String category) {
        if (p.getTriggerCategories() == null || category == null) return false;
        for (String c : p.getTriggerCategories().split(",")) if (c.trim().equalsIgnoreCase(category)) return true;
        return false;
    }

    static String perkReminder(ActionPerk p) {
        StringBuilder s = new StringBuilder(p.getName()).append(": ").append(p.getTriggerAction());
        if (p.getWindowDaysBefore() != null || p.getWindowDaysAfter() != null) {
            s.append(" Window: ").append(p.getWindowDaysBefore() == null ? 0 : p.getWindowDaysBefore()).append(" days before to ")
                .append(p.getWindowDaysAfter() == null ? 0 : p.getWindowDaysAfter()).append(" days after the trip.");
        }
        if (p.getQuota() != null && p.getQuotaWindow() != null) {
            s.append(" ").append(p.getQuota()).append(" per ").append(windowWord(p.getQuotaWindow())).append(".");
        }
        if (p.isPrimaryOnly()) s.append(" Primary cardholder only.");
        if (p.getVerificationStatus() != RewardDataStatus.VERIFIED) s.append(" (Not fully confirmed by the issuer.)");
        return s.toString();
    }

    static String windowWord(com.marketai.card.rewards.domain.WindowKind w) {
        return switch (w) {
            case CALENDAR_MONTH -> "calendar month";
            case CALENDAR_QUARTER -> "calendar quarter";
            case OFFSET_QUARTER -> "spends quarter";
            case STATEMENT_CYCLE -> "statement cycle";
            case CARD_YEAR -> "card year";
            case DAYS_FROM_ISSUE -> "welcome period";
        };
    }

    private static String untrusted(FrictionCharge c) {
        return c.getVerificationStatus() == RewardDataStatus.VERIFIED ? "" : " (not fully confirmed by the issuer)";
    }

    private static BigDecimal pct(BigDecimal amount, BigDecimal ratePct) {
        return amount.multiply(ratePct).divide(BigDecimal.valueOf(100), 2, RoundingMode.HALF_UP);
    }

    private static BigDecimal withGst(BigDecimal fee, boolean gst) {
        return gst ? fee.multiply(BigDecimal.ONE.add(GST)).setScale(2, RoundingMode.HALF_UP) : fee;
    }

    private static String plain(BigDecimal v) { return v.stripTrailingZeros().toPlainString(); }

    private static String money(BigDecimal v) { return v == null ? "?" : v.setScale(2, RoundingMode.HALF_UP).toPlainString(); }
}
