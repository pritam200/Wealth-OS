package com.marketai.card.rewards.milestone;

import com.marketai.card.rewards.domain.MilestoneKind;
import com.marketai.card.rewards.domain.RewardDataStatus;
import com.marketai.card.rewards.domain.WindowKind;
import com.marketai.card.rewards.spi.Applicability;
import com.marketai.card.rewards.spi.MilestoneProgressProvider.MilestoneProgress;
import com.marketai.card.rewards.spi.MilestoneStatus;
import com.marketai.card.rewards.spi.MilestoneView;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.*;

/** Progress on one milestone from a card's ledger. Pure: every date and fact it needs is passed in. */
public final class MilestoneCalculator {

    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);

    private MilestoneCalculator() {}

    public static MilestoneProgress compute(MilestoneView m, List<CardTxn> ledger, LocalDate on,
                                            MilestoneWindows.Inputs in, Applicability applicability, boolean hasData) {
        BigDecimal threshold = m.thresholdInr();
        BigDecimal rewardInr = "FIXED_INR".equals(m.rewardBasis()) ? m.rewardInr() : null;
        Long rewardPoints = "POINTS".equals(m.rewardBasis()) ? m.rewardPoints() : null;
        List<String> exclusions = exclusionLabels(m);
        List<String> notes = new ArrayList<>();
        if (m.notes() != null && !m.notes().isBlank()) notes.add(m.notes());
        if (applicability == Applicability.DEPENDS_ON_VARIANT) {
            notes.add(0, "Applies to " + (m.appliesNote() == null || m.appliesNote().isBlank() ? "some variants only" : m.appliesNote())
                + "; this card's variant is not confirmed, so the benefit may not apply.");
        }
        Builder b = new Builder(m, applicability, rewardInr, rewardPoints, exclusions, notes);

        if (!m.effectiveOn(on)) return b.status(MilestoneStatus.NOT_IN_FORCE).build();
        Optional<MilestoneWindows.Window> current = MilestoneWindows.current(m.windowKind(), in, on);
        if (current.isEmpty()) {
            return b.status(m.windowKind() == WindowKind.STATEMENT_CYCLE ? MilestoneStatus.NEEDS_BILLING_DAY
                : MilestoneStatus.NEEDS_ISSUE_DATE).build();
        }
        MilestoneWindows.Window w = current.get();
        b.window(w, on);
        if (!hasData || threshold == null || threshold.signum() <= 0) return b.status(MilestoneStatus.NO_DATA).build();

        BigDecimal spend = eligibleSpend(m, ledger, w);
        b.spend(spend, threshold, latest(ledger, on));
        boolean met = spend.compareTo(threshold) >= 0;

        if (m.kind() == MilestoneKind.ACCESS_GATE) {
            Optional<MilestoneWindows.Window> prev = MilestoneWindows.previous(m.windowKind(), in, on);
            BigDecimal prevSpend = prev.map(p -> eligibleSpend(m, ledger, p)).orElse(null);
            b.gate(prevSpend, prevSpend != null && prevSpend.compareTo(threshold) >= 0);
            return b.status(met ? MilestoneStatus.ACHIEVED : MilestoneStatus.IN_PROGRESS).build();
        }
        if (met) return b.status(MilestoneStatus.ACHIEVED).build();
        return b.status(w.end().isBefore(on) ? MilestoneStatus.MISSED : MilestoneStatus.IN_PROGRESS).build();
    }

    /** Net spend counted toward {@code m} inside the window. */
    public static BigDecimal eligibleSpend(MilestoneView m, List<CardTxn> ledger, MilestoneWindows.Window w) {
        BigDecimal sum = BigDecimal.ZERO;
        for (CardTxn t : ledger) {
            if (t.date() == null || !w.contains(t.date())) continue;
            if (counts(m, t)) sum = sum.add(t.amount());
        }
        return sum.max(BigDecimal.ZERO).setScale(2, RoundingMode.HALF_UP);
    }

    static boolean counts(MilestoneView m, CardTxn t) {
        switch (t.kind()) {
            case FEE: return false;
            case CASH: return m.countsCash();
            case EMI: return m.countsEmi();
            default: break;
        }
        if (inList(m.categoryList(), t.category())) return false;
        String text = t.text() == null ? "" : t.text().toLowerCase(Locale.ROOT);
        for (String k : m.keywordList()) if (text.contains(k)) return false;
        return !mccExcluded(m.excludedMccs(), t.mcc());
    }

    private static boolean inList(List<String> list, String value) {
        if (value == null) return false;
        String v = value.toLowerCase(Locale.ROOT);
        return list.stream().anyMatch(v::equals);
    }

    static boolean mccExcluded(String ranges, String mcc) {
        if (ranges == null || ranges.isBlank() || mcc == null || mcc.isBlank()) return false;
        int code;
        try { code = Integer.parseInt(mcc.trim()); } catch (NumberFormatException e) { return false; }
        for (String part : ranges.split(",")) {
            String p = part.trim();
            try {
                if (p.contains("-")) {
                    String[] ends = p.split("-");
                    if (code >= Integer.parseInt(ends[0].trim()) && code <= Integer.parseInt(ends[1].trim())) return true;
                } else if (!p.isEmpty() && code == Integer.parseInt(p)) {
                    return true;
                }
            } catch (NumberFormatException ignored) {
                // A malformed range from a data update never matches rather than breaking progress.
            }
        }
        return false;
    }

    private static LocalDate latest(List<CardTxn> ledger, LocalDate on) {
        LocalDate latest = null;
        for (CardTxn t : ledger) {
            if (t.date() != null && !t.date().isAfter(on) && (latest == null || t.date().isAfter(latest))) latest = t.date();
        }
        return latest;
    }

    static List<String> exclusionLabels(MilestoneView m) {
        List<String> out = new ArrayList<>();
        out.add("Fees, charges and interest");
        if (!m.countsCash()) out.add("Cash advances and ATM withdrawals");
        if (!m.countsEmi()) out.add("EMI-converted spends");
        for (String c : m.categoryList()) out.add(c.substring(0, 1).toUpperCase(Locale.ROOT) + c.substring(1) + " spends");
        if (!m.keywordList().isEmpty()) out.add("Merchants matching: " + String.join(", ", m.keywordList()));
        if (m.excludedMccs() != null && !m.excludedMccs().isBlank()) out.add("MCCs " + m.excludedMccs());
        return out;
    }

    private static final class Builder {
        private final MilestoneView m;
        private final Applicability applicability;
        private final BigDecimal rewardInr;
        private final Long rewardPoints;
        private final List<String> exclusions;
        private final List<String> notes;
        private MilestoneStatus status;
        private LocalDate start, end;
        private Long daysLeft;
        private BigDecimal spend, remaining, pct, prevSpend;
        private boolean unlocked;
        private LocalDate dataThrough;

        Builder(MilestoneView m, Applicability applicability, BigDecimal rewardInr, Long rewardPoints,
                List<String> exclusions, List<String> notes) {
            this.m = m; this.applicability = applicability; this.rewardInr = rewardInr;
            this.rewardPoints = rewardPoints; this.exclusions = exclusions; this.notes = notes;
        }

        Builder status(MilestoneStatus s) { this.status = s; return this; }

        Builder window(MilestoneWindows.Window w, LocalDate on) {
            start = w.start(); end = w.end();
            daysLeft = Math.max(0, ChronoUnit.DAYS.between(on, w.end()));
            return this;
        }

        Builder spend(BigDecimal spend, BigDecimal threshold, LocalDate dataThrough) {
            this.spend = spend;
            this.remaining = threshold.subtract(spend).max(BigDecimal.ZERO).setScale(2, RoundingMode.HALF_UP);
            this.pct = spend.multiply(HUNDRED).divide(threshold, 1, RoundingMode.DOWN).min(HUNDRED);
            this.dataThrough = dataThrough;
            return this;
        }

        Builder gate(BigDecimal prevSpend, boolean unlocked) { this.prevSpend = prevSpend; this.unlocked = unlocked; return this; }

        MilestoneProgress build() {
            RewardDataStatus verification = m.status();
            return new MilestoneProgress(m.milestoneKey(), m.name(), m.kind(), status, applicability, verification,
                m.thresholdInr(), spend, remaining, pct, start, end, daysLeft, rewardInr, rewardPoints,
                m.rewardIsCash(), m.rewardLabel(), unlocked, prevSpend, dataThrough, exclusions, notes,
                m.sourceUrl(), m.lastVerifiedAt(), m.categoryList(), m.keywordList());
        }
    }
}
