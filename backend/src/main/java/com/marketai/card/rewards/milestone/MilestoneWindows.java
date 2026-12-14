package com.marketai.card.rewards.milestone;

import com.marketai.card.rewards.domain.WindowKind;

import java.time.LocalDate;
import java.time.YearMonth;
import java.util.Optional;

/**
 * Places a milestone's measuring period on the calendar. Windows are inclusive at both ends, and a
 * window that cannot be placed because a date it depends on is unknown is empty rather than guessed.
 */
public final class MilestoneWindows {

    private MilestoneWindows() {}

    public record Window(LocalDate start, LocalDate end) {
        public boolean contains(LocalDate d) { return !d.isBefore(start) && !d.isAfter(end); }
    }

    /** What a window needs that the card may not have. */
    public record Inputs(Integer windowDays, Integer anchorDay, Integer billingDay, LocalDate issueDate) {}

    /** The window containing {@code on}; for DAYS_FROM_ISSUE the fixed window from the issue date, which may be over. */
    public static Optional<Window> current(WindowKind kind, Inputs in, LocalDate on) {
        return switch (kind) {
            case CALENDAR_MONTH -> Optional.of(month(YearMonth.from(on)));
            case CALENDAR_QUARTER -> Optional.of(quarter(on));
            case OFFSET_QUARTER -> Optional.of(offsetQuarter(on, in.anchorDay()));
            case STATEMENT_CYCLE -> in.billingDay() == null ? Optional.empty() : Optional.of(cycle(on, in.billingDay()));
            case CARD_YEAR -> in.issueDate() == null ? Optional.empty() : Optional.of(cardYear(on, in.issueDate()));
            case DAYS_FROM_ISSUE -> in.issueDate() == null || in.windowDays() == null || in.windowDays() <= 0
                ? Optional.empty()
                : Optional.of(new Window(in.issueDate(), in.issueDate().plusDays(in.windowDays() - 1L)));
        };
    }

    /** The window just before the current one; empty for fixed windows, which have no predecessor. */
    public static Optional<Window> previous(WindowKind kind, Inputs in, LocalDate on) {
        if (kind == WindowKind.DAYS_FROM_ISSUE) return Optional.empty();
        return current(kind, in, on).flatMap(cur -> current(kind, in, cur.start().minusDays(1))
            .filter(prev -> prev.end().isBefore(cur.start())));
    }

    static Window month(YearMonth ym) { return new Window(ym.atDay(1), ym.atEndOfMonth()); }

    static Window quarter(LocalDate on) {
        int firstMonth = ((on.getMonthValue() - 1) / 3) * 3 + 1;
        LocalDate start = LocalDate.of(on.getYear(), firstMonth, 1);
        return new Window(start, start.plusMonths(3).minusDays(1));
    }

    /** Quarters that start on {@code anchorDay} of Dec, Mar, Jun and Sep (the 26th gives ICICI's 26th to 25th). */
    static Window offsetQuarter(LocalDate on, Integer anchorDay) {
        int anchor = anchorDay == null ? 1 : Math.max(1, Math.min(28, anchorDay));
        LocalDate start = null;
        for (int year = on.getYear(); year >= on.getYear() - 1 && start == null; year--) {
            for (int month : new int[] {12, 9, 6, 3}) {
                LocalDate candidate = LocalDate.of(year, month, anchor);
                if (!candidate.isAfter(on)) { start = candidate; break; }
            }
        }
        return new Window(start, start.plusMonths(3).minusDays(1));
    }

    /** The billing cycle containing {@code on}: it ends on the statement day and starts the day after the one before. */
    static Window cycle(LocalDate on, int billingDay) {
        YearMonth ym = YearMonth.from(on);
        LocalDate end = statementDay(ym, billingDay);
        if (on.isAfter(end)) {
            ym = ym.plusMonths(1);
            end = statementDay(ym, billingDay);
        }
        LocalDate start = statementDay(ym.minusMonths(1), billingDay).plusDays(1);
        return new Window(start, end);
    }

    private static LocalDate statementDay(YearMonth ym, int billingDay) {
        return ym.atDay(Math.min(Math.max(billingDay, 1), ym.lengthOfMonth()));
    }

    /** The year that starts on the latest anniversary of the issue date on or before {@code on}. */
    static Window cardYear(LocalDate on, LocalDate issued) {
        if (on.isBefore(issued)) return new Window(issued, issued.plusYears(1).minusDays(1));
        LocalDate start = issued;
        while (!issued.plusYears(yearsBetween(issued, start) + 1L).isAfter(on)) {
            start = issued.plusYears(yearsBetween(issued, start) + 1L);
        }
        return new Window(start, start.plusYears(1).minusDays(1));
    }

    private static long yearsBetween(LocalDate issued, LocalDate anniversary) {
        return anniversary.getYear() - issued.getYear();
    }
}
