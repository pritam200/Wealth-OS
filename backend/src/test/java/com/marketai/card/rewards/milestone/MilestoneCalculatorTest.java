package com.marketai.card.rewards.milestone;

import com.marketai.card.rewards.milestone.MilestoneWindows.Inputs;
import com.marketai.card.rewards.service.SeedViews;
import com.marketai.card.rewards.spi.Applicability;
import com.marketai.card.rewards.spi.MilestoneProgressProvider.MilestoneProgress;
import com.marketai.card.rewards.spi.MilestoneStatus;
import com.marketai.card.rewards.spi.MilestoneView;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class MilestoneCalculatorTest {

    private static final LocalDate ON = LocalDate.of(2026, 12, 8);

    static MilestoneView milestone(String program, String key) {
        return SeedViews.program(program).milestones().stream().filter(m -> m.milestoneKey().equals(key)).findFirst().orElseThrow();
    }

    static CardTxn txn(LocalDate date, String amount) { return txn(date, amount, TxnKind.SPEND, "Other", "Store"); }

    static CardTxn txn(LocalDate date, String amount, TxnKind kind, String category, String merchant) {
        return new CardTxn(date, new BigDecimal(amount), kind, category, merchant, merchant, null, false);
    }

    private static MilestoneProgress run(MilestoneView m, List<CardTxn> ledger, Inputs in) {
        return MilestoneCalculator.compute(m, ledger, ON, in, Applicability.CONFIRMED, true);
    }

    private static final Inputs NONE = new Inputs(null, null, null, null);

    @Test
    @DisplayName("HDFC MoneyBack+ quarter: progress, amount still needed, days left and the ₹500 at stake")
    void quarterlyProgress() {
        MilestoneProgress p = run(milestone("HDFC_MONEYBACK_PLUS", "quarterly_voucher"),
            List.of(txn(LocalDate.of(2026, 10, 5), "30000"), txn(LocalDate.of(2026, 11, 20), "12000"),
                txn(LocalDate.of(2026, 9, 30), "90000")), NONE);
        assertThat(p.status()).isEqualTo(MilestoneStatus.IN_PROGRESS);
        assertThat(p.eligibleSpend()).isEqualByComparingTo("42000");
        assertThat(p.spendRemaining()).isEqualByComparingTo("8000");
        assertThat(p.progressPct()).isEqualByComparingTo("84.0");
        assertThat(p.windowStart()).isEqualTo(LocalDate.of(2026, 10, 1));
        assertThat(p.windowEnd()).isEqualTo(LocalDate.of(2026, 12, 31));
        assertThat(p.daysLeft()).isEqualTo(23);
        assertThat(p.rewardInr()).isEqualByComparingTo("500");
        assertThat(p.dataThrough()).isEqualTo(LocalDate.of(2026, 11, 20));
    }

    @Test
    @DisplayName("Refunds net against spend, and a refund larger than the window's spend floors at zero")
    void refundNetting() {
        MilestoneView m = milestone("HDFC_MONEYBACK_PLUS", "quarterly_voucher");
        assertThat(run(m, List.of(txn(LocalDate.of(2026, 11, 1), "60000"), txn(LocalDate.of(2026, 11, 9), "-15000")), NONE)
            .eligibleSpend()).isEqualByComparingTo("45000");
        MilestoneProgress met = run(m, List.of(txn(LocalDate.of(2026, 11, 1), "52000"), txn(LocalDate.of(2026, 11, 9), "-4000")), NONE);
        assertThat(met.status()).isEqualTo(MilestoneStatus.IN_PROGRESS);
        assertThat(run(m, List.of(txn(LocalDate.of(2026, 11, 1), "1000"), txn(LocalDate.of(2026, 11, 9), "-4000")), NONE)
            .eligibleSpend()).isEqualByComparingTo("0");
        assertThat(run(m, List.of(txn(LocalDate.of(2026, 11, 1), "50000")), NONE).status()).isEqualTo(MilestoneStatus.ACHIEVED);
    }

    @Test
    @DisplayName("Fees, ATM cash and EMI never count toward a milestone that does not take them")
    void exclusions() {
        MilestoneView m = milestone("HDFC_MONEYBACK_PLUS", "quarterly_voucher");
        MilestoneProgress p = run(m, List.of(txn(LocalDate.of(2026, 11, 1), "10000"),
            txn(LocalDate.of(2026, 11, 2), "590", TxnKind.FEE, "Other", "Annual fee"),
            txn(LocalDate.of(2026, 11, 3), "20000", TxnKind.CASH, "Other", "ATM"),
            txn(LocalDate.of(2026, 11, 4), "15000", TxnKind.EMI, "Online Shopping", "Croma EMI")), NONE);
        assertThat(p.eligibleSpend()).isEqualByComparingTo("10000");
        assertThat(p.exclusions()).contains("Fees, charges and interest", "Cash advances and ATM withdrawals", "EMI-converted spends");
    }

    @Test
    @DisplayName("IDFC lounge gate counts ATM cash (the page says cash withdrawals count) but not fees or EMI")
    void cashCountsWhereStated() {
        MilestoneView m = milestone("IDFC_FIRST_REWARDS", "lounge_domestic_gate");
        MilestoneProgress p = run(m, List.of(txn(LocalDate.of(2026, 12, 2), "9000"),
            txn(LocalDate.of(2026, 12, 3), "6000", TxnKind.CASH, "Other", "ATM"),
            txn(LocalDate.of(2026, 12, 4), "5000", TxnKind.EMI, "Other", "EMI"),
            txn(LocalDate.of(2026, 12, 5), "300", TxnKind.FEE, "Other", "Late fee")), NONE);
        assertThat(p.eligibleSpend()).isEqualByComparingTo("15000");
    }

    @Test
    @DisplayName("Excluded categories and merchant keywords do not count: ICICI rent and education, IDFC UPI")
    void categoryAndKeywordExclusions() {
        MilestoneView icici = milestone("ICICI_REWARDS", "lounge_domestic_gate");
        MilestoneProgress p = run(icici, List.of(txn(LocalDate.of(2026, 10, 10), "40000"),
            txn(LocalDate.of(2026, 10, 11), "30000", TxnKind.SPEND, "Rent", "Landlord"),
            txn(LocalDate.of(2026, 10, 12), "20000", TxnKind.SPEND, "Other", "City College tuition"),
            txn(LocalDate.of(2026, 10, 13), "25000", TxnKind.SPEND, "Other", "Govt tax payment")), new Inputs(null, 26, null, null));
        assertThat(p.eligibleSpend()).isEqualByComparingTo("40000");

        MilestoneView welcome = milestone("IDFC_FIRST_REWARDS", "welcome_voucher");
        MilestoneProgress w = run(welcome, List.of(txn(LocalDate.of(2026, 12, 2), "3000"),
            txn(LocalDate.of(2026, 12, 3), "2500", TxnKind.SPEND, "UPI", "UPI transfer"),
            txn(LocalDate.of(2026, 12, 4), "1000", TxnKind.SPEND, "Other", "Paytm wallet load")), new Inputs(30, null, null, LocalDate.of(2026, 12, 1)));
        assertThat(w.eligibleSpend()).isEqualByComparingTo("3000");
    }

    @Test
    @DisplayName("MCC exclusions apply only where a transaction carries an MCC, and a malformed range never matches")
    void mccExclusions() {
        assertThat(MilestoneCalculator.mccExcluded("5411,6000-6999", "6012")).isTrue();
        assertThat(MilestoneCalculator.mccExcluded("5411,6000-6999", "5812")).isFalse();
        assertThat(MilestoneCalculator.mccExcluded("5411", null)).isFalse();
        assertThat(MilestoneCalculator.mccExcluded("abc-def,", "5411")).isFalse();
    }

    @Test
    @DisplayName("Welcome offer: counted from the issue date, MISSED once the 30 days close unmet, ACHIEVED once met")
    void welcomeWindow() {
        MilestoneView m = milestone("IDFC_FIRST_REWARDS", "welcome_voucher");
        Inputs in = new Inputs(30, null, null, LocalDate.of(2026, 12, 1));
        MilestoneProgress open = run(m, List.of(txn(LocalDate.of(2026, 12, 2), "3200"), txn(LocalDate.of(2026, 11, 28), "9000")), in);
        assertThat(open.status()).isEqualTo(MilestoneStatus.IN_PROGRESS);
        assertThat(open.eligibleSpend()).isEqualByComparingTo("3200");
        assertThat(open.spendRemaining()).isEqualByComparingTo("1800");
        assertThat(open.daysLeft()).isEqualTo(22);

        Inputs closed = new Inputs(30, null, null, LocalDate.of(2026, 10, 1));
        assertThat(run(m, List.of(txn(LocalDate.of(2026, 10, 5), "3000"), txn(LocalDate.of(2026, 12, 5), "9000")), closed).status())
            .isEqualTo(MilestoneStatus.MISSED);
        assertThat(run(m, List.of(txn(LocalDate.of(2026, 10, 5), "5000")), closed).status()).isEqualTo(MilestoneStatus.ACHIEVED);
    }

    @Test
    @DisplayName("Without the card's issue date a welcome or card-year milestone reports that it needs it, not a guess")
    void needsIssueDate() {
        assertThat(run(milestone("IDFC_FIRST_REWARDS", "welcome_voucher"), List.of(txn(ON, "100")), NONE).status())
            .isEqualTo(MilestoneStatus.NEEDS_ISSUE_DATE);
        assertThat(run(milestone("HDFC_MONEYBACK_PLUS", "renewal_fee_waiver"), List.of(txn(ON, "100")), NONE).status())
            .isEqualTo(MilestoneStatus.NEEDS_ISSUE_DATE);
        assertThat(run(milestone("INDUSIND_PINNACLE", "golf_gate"), List.of(txn(ON, "100")), NONE).status())
            .isEqualTo(MilestoneStatus.NEEDS_BILLING_DAY);
    }

    @Test
    @DisplayName("Card-year fee waiver measures the current card year only")
    void feeWaiverCardYear() {
        MilestoneView m = milestone("HDFC_MONEYBACK_PLUS", "renewal_fee_waiver");
        Inputs in = new Inputs(null, null, null, LocalDate.of(2025, 6, 10));
        MilestoneProgress p = run(m, List.of(txn(LocalDate.of(2026, 6, 9), "99000"), txn(LocalDate.of(2026, 7, 1), "20000"),
            txn(LocalDate.of(2026, 12, 1), "15000")), in);
        assertThat(p.windowStart()).isEqualTo(LocalDate.of(2026, 6, 10));
        assertThat(p.eligibleSpend()).isEqualByComparingTo("35000");
        assertThat(p.spendRemaining()).isEqualByComparingTo("15000");
        assertThat(p.rewardInr()).isEqualByComparingTo("590");
    }

    @Test
    @DisplayName("Gates unlock from the previous window: IDFC needs last month's ₹20,000, and this month's spend only unlocks next month")
    void accessGate() {
        MilestoneView m = milestone("IDFC_FIRST_REWARDS", "lounge_domestic_gate");
        MilestoneProgress p = run(m, List.of(txn(LocalDate.of(2026, 11, 14), "21000"), txn(LocalDate.of(2026, 12, 2), "4000")), NONE);
        assertThat(p.unlockedNow()).isTrue();
        assertThat(p.previousSpend()).isEqualByComparingTo("21000");
        assertThat(p.eligibleSpend()).isEqualByComparingTo("4000");
        assertThat(p.status()).isEqualTo(MilestoneStatus.IN_PROGRESS);

        MilestoneProgress locked = run(m, List.of(txn(LocalDate.of(2026, 11, 14), "19999"), txn(LocalDate.of(2026, 12, 2), "25000")), NONE);
        assertThat(locked.unlockedNow()).isFalse();
        assertThat(locked.status()).isEqualTo(MilestoneStatus.ACHIEVED);
    }

    @Test
    @DisplayName("IndusInd Pinnacle golf: the last statement cycle decides, not the calendar month")
    void golfStatementCycle() {
        MilestoneView m = milestone("INDUSIND_PINNACLE", "golf_gate");
        Inputs in = new Inputs(null, null, 5, null);
        List<CardTxn> ledger = new ArrayList<>(List.of(txn(LocalDate.of(2026, 11, 8), "26000"), txn(LocalDate.of(2026, 12, 4), "3000")));
        MilestoneProgress p = run(m, ledger, in);
        assertThat(p.previousSpend()).isEqualByComparingTo("29000");
        assertThat(p.unlockedNow()).isTrue();
        assertThat(p.windowStart()).isEqualTo(LocalDate.of(2026, 12, 6));
    }

    @Test
    @DisplayName("No recorded transactions: NO_DATA with no spend figure, rather than a made-up 0%")
    void noDataFallback() {
        MilestoneProgress p = MilestoneCalculator.compute(milestone("HDFC_MONEYBACK_PLUS", "quarterly_voucher"), List.of(), ON, NONE,
            Applicability.CONFIRMED, false);
        assertThat(p.status()).isEqualTo(MilestoneStatus.NO_DATA);
        assertThat(p.eligibleSpend()).isNull();
        assertThat(p.spendRemaining()).isNull();
        assertThat(p.hasProgress()).isFalse();
    }

    @Test
    @DisplayName("A dated-out offer is NOT_IN_FORCE: IDFC Wealth's movie offer starts on 18 Jun 2026")
    void notInForce() {
        MilestoneProgress p = MilestoneCalculator.compute(milestone("IDFC_FIRST_REWARDS", "movie_bogo_wealth"), List.of(txn(ON, "100")),
            LocalDate.of(2026, 6, 1), NONE, Applicability.CONFIRMED, true);
        assertThat(p.status()).isEqualTo(MilestoneStatus.NOT_IN_FORCE);
    }

    @Test
    @DisplayName("Unverified thresholds carry their status and source through, so the UI can label them")
    void verificationCarried() {
        MilestoneProgress p = run(milestone("INDUSIND_LEGEND", "first_year_bonus"), List.of(txn(LocalDate.of(2026, 12, 1), "100000")),
            new Inputs(365, null, null, LocalDate.of(2026, 3, 1)));
        assertThat(p.verification().name()).isEqualTo("PARTIAL");
        assertThat(p.sourceUrl()).startsWith("https://");
        assertThat(p.rewardPoints()).isEqualTo(3000L);
        assertThat(p.rewardInr()).isNull();
        assertThat(p.spendRemaining()).isEqualByComparingTo("400000");
    }
}
