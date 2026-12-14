package com.marketai.card.rewards.milestone;

import com.marketai.card.rewards.domain.WindowKind;
import com.marketai.card.rewards.milestone.MilestoneWindows.Inputs;
import com.marketai.card.rewards.milestone.MilestoneWindows.Window;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

class MilestoneWindowsTest {

    private static LocalDate d(int y, int m, int day) { return LocalDate.of(y, m, day); }

    private static Window cur(WindowKind k, Inputs in, LocalDate on) { return MilestoneWindows.current(k, in, on).orElseThrow(); }

    private static final Inputs NONE = new Inputs(null, null, null, null);

    @Test
    @DisplayName("Calendar month and quarter windows cover whole months, including leap-year February")
    void calendarWindows() {
        assertThat(cur(WindowKind.CALENDAR_MONTH, NONE, d(2028, 2, 10))).isEqualTo(new Window(d(2028, 2, 1), d(2028, 2, 29)));
        assertThat(cur(WindowKind.CALENDAR_QUARTER, NONE, d(2026, 12, 8))).isEqualTo(new Window(d(2026, 10, 1), d(2026, 12, 31)));
        assertThat(cur(WindowKind.CALENDAR_QUARTER, NONE, d(2026, 4, 1))).isEqualTo(new Window(d(2026, 4, 1), d(2026, 6, 30)));
        assertThat(MilestoneWindows.previous(WindowKind.CALENDAR_QUARTER, NONE, d(2026, 1, 15)).orElseThrow())
            .isEqualTo(new Window(d(2025, 10, 1), d(2025, 12, 31)));
    }

    @Test
    @DisplayName("ICICI's spends quarter runs 26th to 25th: 8 Dec sits in 26 Sep - 25 Dec, and 26 Dec starts the next quarter")
    void iciciOffsetQuarter() {
        Inputs in = new Inputs(null, 26, null, null);
        assertThat(cur(WindowKind.OFFSET_QUARTER, in, d(2026, 12, 8))).isEqualTo(new Window(d(2026, 9, 26), d(2026, 12, 25)));
        assertThat(cur(WindowKind.OFFSET_QUARTER, in, d(2026, 12, 25))).isEqualTo(new Window(d(2026, 9, 26), d(2026, 12, 25)));
        assertThat(cur(WindowKind.OFFSET_QUARTER, in, d(2026, 12, 26))).isEqualTo(new Window(d(2026, 12, 26), d(2027, 3, 25)));
        assertThat(cur(WindowKind.OFFSET_QUARTER, in, d(2027, 1, 3))).isEqualTo(new Window(d(2026, 12, 26), d(2027, 3, 25)));
        assertThat(cur(WindowKind.OFFSET_QUARTER, in, d(2026, 3, 1))).isEqualTo(new Window(d(2025, 12, 26), d(2026, 3, 25)));
        assertThat(MilestoneWindows.previous(WindowKind.OFFSET_QUARTER, in, d(2027, 1, 3)).orElseThrow())
            .isEqualTo(new Window(d(2026, 9, 26), d(2026, 12, 25)));
    }

    @Test
    @DisplayName("Statement cycle ends on the billing day; a day-31 billing day lands on the month's last day")
    void statementCycle() {
        Inputs in = new Inputs(null, null, 5, null);
        assertThat(cur(WindowKind.STATEMENT_CYCLE, in, d(2026, 12, 8))).isEqualTo(new Window(d(2026, 12, 6), d(2027, 1, 5)));
        assertThat(cur(WindowKind.STATEMENT_CYCLE, in, d(2026, 12, 5))).isEqualTo(new Window(d(2026, 11, 6), d(2026, 12, 5)));
        assertThat(MilestoneWindows.previous(WindowKind.STATEMENT_CYCLE, in, d(2026, 12, 8)).orElseThrow())
            .isEqualTo(new Window(d(2026, 11, 6), d(2026, 12, 5)));
        Inputs endOfMonth = new Inputs(null, null, 31, null);
        assertThat(cur(WindowKind.STATEMENT_CYCLE, endOfMonth, d(2027, 2, 10))).isEqualTo(new Window(d(2027, 2, 1), d(2027, 2, 28)));
    }

    @Test
    @DisplayName("Card year starts on the latest anniversary of the issue date; before the first anniversary it is year one")
    void cardYear() {
        Inputs in = new Inputs(null, null, null, d(2025, 3, 15));
        assertThat(cur(WindowKind.CARD_YEAR, in, d(2026, 12, 8))).isEqualTo(new Window(d(2026, 3, 15), d(2027, 3, 14)));
        assertThat(cur(WindowKind.CARD_YEAR, in, d(2026, 3, 14))).isEqualTo(new Window(d(2025, 3, 15), d(2026, 3, 14)));
        assertThat(cur(WindowKind.CARD_YEAR, in, d(2026, 3, 15))).isEqualTo(new Window(d(2026, 3, 15), d(2027, 3, 14)));
        assertThat(MilestoneWindows.previous(WindowKind.CARD_YEAR, in, d(2025, 6, 1))).isEmpty();
        assertThat(MilestoneWindows.previous(WindowKind.CARD_YEAR, in, d(2026, 12, 8)).orElseThrow())
            .isEqualTo(new Window(d(2025, 3, 15), d(2026, 3, 14)));
    }

    @Test
    @DisplayName("First 30 days after issue: the issue day is day one, the window has no predecessor, and it stays put after it closes")
    void daysFromIssue() {
        Inputs in = new Inputs(30, null, null, d(2026, 12, 1));
        assertThat(cur(WindowKind.DAYS_FROM_ISSUE, in, d(2026, 12, 8))).isEqualTo(new Window(d(2026, 12, 1), d(2026, 12, 30)));
        assertThat(cur(WindowKind.DAYS_FROM_ISSUE, in, d(2027, 2, 1))).isEqualTo(new Window(d(2026, 12, 1), d(2026, 12, 30)));
        assertThat(MilestoneWindows.previous(WindowKind.DAYS_FROM_ISSUE, in, d(2026, 12, 8))).isEmpty();
    }

    @Test
    @DisplayName("Windows that need a date the card lacks are empty, never guessed")
    void missingInputs() {
        assertThat(MilestoneWindows.current(WindowKind.CARD_YEAR, NONE, d(2026, 12, 8))).isEqualTo(Optional.empty());
        assertThat(MilestoneWindows.current(WindowKind.DAYS_FROM_ISSUE, NONE, d(2026, 12, 8))).isEmpty();
        assertThat(MilestoneWindows.current(WindowKind.STATEMENT_CYCLE, NONE, d(2026, 12, 8))).isEmpty();
        assertThat(WindowKind.CARD_YEAR.needsIssueDate()).isTrue();
        assertThat(WindowKind.CALENDAR_QUARTER.needsIssueDate()).isFalse();
    }
}
