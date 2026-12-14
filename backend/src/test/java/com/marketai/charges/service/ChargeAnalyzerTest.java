package com.marketai.charges.service;

import com.marketai.charges.domain.ChargeCategory;
import com.marketai.charges.domain.ChargeFlag;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static com.marketai.charges.service.ChargeTestData.charge;
import static org.assertj.core.api.Assertions.assertThat;

class ChargeAnalyzerTest {

    private static final LocalDate TODAY = LocalDate.parse("2026-12-08");
    private static final LocalDate HISTORY = LocalDate.parse("2025-01-01");

    private static ChargeAnalyzer.Context ctx() {
        return new ChargeAnalyzer.Context(Map.of(), List.of(), List.of(), TODAY, HISTORY);
    }

    private static ChargeAnalyzer.Context ctx(Map<Long, ChargeAnalyzer.CardInfo> cards, List<ChargeAnalyzer.StatementInfo> st,
                                              List<ChargeAnalyzer.PaymentInfo> pay) {
        return new ChargeAnalyzer.Context(cards, st, pay, TODAY, HISTORY);
    }

    private static ChargeCandidate sms(String date, String amount) {
        return charge("HDFC Bank", "1234", ChargeCategory.SMS_ALERT_CHARGE, date, amount);
    }

    private static void run(ChargeCandidate... cs) { ChargeAnalyzer.analyse(List.of(cs), ctx()); }

    // ------------------------------------------------------------------ recurring and expected

    @Test @DisplayName("a charge that repeats in different months at a similar amount is recurring and expected")
    void recurringIsExpected() {
        var a = sms("2026-01-15", "17.70");
        var b = sms("2026-04-15", "17.70");
        var once = charge("HDFC Bank", "1234", ChargeCategory.ATM_WITHDRAWAL_CHARGE, "2026-04-20", "23.60");
        run(a, b, once);
        assertThat(a.recurring).isTrue();
        assertThat(b.recurring).isTrue();
        assertThat(a.expected).isTrue();
        assertThat(once.recurring).isFalse();
        assertThat(once.expected).isFalse();
    }

    @Test @DisplayName("brokerage and statutory charges are always expected and never flagged new")
    void brokerageIsExpected() {
        var b = charge("Zerodha", "", ChargeCategory.BROKERAGE_STATUTORY, "2026-12-01", "42.00");
        run(b);
        assertThat(b.expected).isTrue();
        assertThat(b.flags).doesNotContainKey(ChargeFlag.NEW);
    }

    @Test @DisplayName("penalties such as late fees and interest are never called expected, even when they repeat")
    void penaltiesAreNotExpected() {
        var a = charge("HDFC Bank", "4321", ChargeCategory.LATE_PAYMENT_FEE, "2026-01-20", "500.00");
        var b = charge("HDFC Bank", "4321", ChargeCategory.LATE_PAYMENT_FEE, "2026-03-20", "500.00");
        run(a, b);
        assertThat(a.recurring).isTrue();
        assertThat(a.expected).isFalse();
    }

    @Test @DisplayName("an annual fee equal to the fee set on the card is expected")
    void configuredAnnualFeeIsExpected() {
        var fee = charge("HDFC Bank", "4321", ChargeCategory.CREDIT_CARD_ANNUAL_FEE, "2026-11-20", "500.00");
        fee.cardId = 7L;
        fee.gst = new BigDecimal("90.00");
        var card = new ChargeAnalyzer.CardInfo(7L, "HDFC Millennia", "HDFC", "4321", new BigDecimal("500"), "5% cashback");
        ChargeAnalyzer.analyse(List.of(fee), ctx(Map.of(7L, card), List.of(), List.of()));
        assertThat(fee.expected).isTrue();
        assertThat(fee.flags).doesNotContainKey(ChargeFlag.NEW);
    }

    // ------------------------------------------------------------------ NEW and INCREASED

    @Test @DisplayName("NEW: the first time a kind of charge appears recently, after months of other records")
    void newCharge() {
        var c = charge("ICICI Bank", "7777", ChargeCategory.PROCESSING_FEE, "2026-11-20", "250.00");
        run(c);
        assertThat(c.flags).containsKey(ChargeFlag.NEW);
        assertThat(c.flags.get(ChargeFlag.NEW)).contains("First");
    }

    @Test @DisplayName("not NEW when the records are too short to know, or the charge is old")
    void notNewWithoutEvidence() {
        var shortHistory = charge("ICICI Bank", "7777", ChargeCategory.PROCESSING_FEE, "2025-02-01", "250.00");
        ChargeAnalyzer.analyse(List.of(shortHistory), new ChargeAnalyzer.Context(Map.of(), List.of(), List.of(), TODAY, LocalDate.parse("2025-01-10")));
        assertThat(shortHistory.flags).doesNotContainKey(ChargeFlag.NEW);

        var old = charge("ICICI Bank", "7777", ChargeCategory.PROCESSING_FEE, "2026-03-01", "250.00");
        run(old);
        assertThat(old.flags).doesNotContainKey(ChargeFlag.NEW);
    }

    @Test @DisplayName("INCREASED: a recurring charge that rose by at least 10% and ₹5 says from what to what")
    void increasedCharge() {
        var a = sms("2026-01-15", "100.00");
        var b = sms("2026-04-15", "100.00");
        var c = sms("2026-07-15", "130.00");
        run(a, b, c);
        assertThat(c.flags).containsKey(ChargeFlag.INCREASED);
        assertThat(c.flags.get(ChargeFlag.INCREASED)).contains("₹100").contains("₹130").contains("+30%");
        assertThat(a.flags).doesNotContainKey(ChargeFlag.INCREASED);
        assertThat(b.flags).doesNotContainKey(ChargeFlag.INCREASED);
    }

    @Test @DisplayName("a small change is not an increase, and amounts that vary with spend are never compared")
    void smallOrVariableChangesAreNotIncreases() {
        var a = sms("2026-01-15", "100.00");
        var b = sms("2026-04-15", "104.00");
        run(a, b);
        assertThat(b.flags).doesNotContainKey(ChargeFlag.INCREASED);

        var i1 = charge("HDFC Bank", "4321", ChargeCategory.INTEREST_CHARGES, "2026-01-20", "100.00");
        var i2 = charge("HDFC Bank", "4321", ChargeCategory.INTEREST_CHARGES, "2026-04-20", "900.00");
        run(i1, i2);
        assertThat(i2.flags).doesNotContainKey(ChargeFlag.INCREASED);
    }

    @Test @DisplayName("UNUSUAL only appears in a series of three or more, when one is far above the usual amount")
    void unusualCharge() {
        var a = charge("HDFC Bank", "1234", ChargeCategory.ACCOUNT_MAINTENANCE, "2026-01-05", "100.00");
        var b = charge("HDFC Bank", "1234", ChargeCategory.ACCOUNT_MAINTENANCE, "2026-02-05", "100.00");
        var c = charge("HDFC Bank", "1234", ChargeCategory.ACCOUNT_MAINTENANCE, "2026-03-05", "100.00");
        var d = charge("HDFC Bank", "1234", ChargeCategory.ACCOUNT_MAINTENANCE, "2026-04-05", "100.00");
        var odd = charge("HDFC Bank", "1234", ChargeCategory.ACCOUNT_MAINTENANCE, "2026-04-20", "400.00");
        var back = charge("HDFC Bank", "1234", ChargeCategory.ACCOUNT_MAINTENANCE, "2026-05-05", "100.00");
        run(a, b, c, d, odd, back);
        assertThat(odd.flags).as("a one-off spike is unusual, not a price rise").doesNotContainKey(ChargeFlag.INCREASED);
        assertThat(odd.flags).containsKey(ChargeFlag.UNUSUAL);
        assertThat(odd.flags.get(ChargeFlag.UNUSUAL)).contains("₹400").contains("₹100");
        assertThat(a.flags).doesNotContainKey(ChargeFlag.UNUSUAL);

        var x = sms("2026-01-15", "17.70");
        var y = sms("2026-04-15", "17.70");
        run(x, y);
        assertThat(x.flags.keySet()).containsOnly(ChargeFlag.AVOIDABLE);
        assertThat(y.flags).doesNotContainKey(ChargeFlag.UNUSUAL);
    }

    // ------------------------------------------------------------------ AVOIDABLE

    @Test @DisplayName("AVOIDABLE comes with the concrete way to avoid it, and only for charges that have one")
    void avoidable() {
        var late = charge("HDFC Bank", "4321", ChargeCategory.LATE_PAYMENT_FEE, "2026-08-20", "500.00");
        var interest = charge("HDFC Bank", "4321", ChargeCategory.INTEREST_CHARGES, "2026-08-20", "800.00");
        var annual = charge("HDFC Bank", "4321", ChargeCategory.CREDIT_CARD_ANNUAL_FEE, "2026-08-20", "500.00");
        var brokerage = charge("Zerodha", "", ChargeCategory.BROKERAGE_STATUTORY, "2026-08-20", "30.00");
        var upi = charge("HDFC Bank", "1234", ChargeCategory.UPI_CHARGE, "2026-08-20", "5.00");
        run(late, interest, annual, brokerage, upi);

        assertThat(late.flags.get(ChargeFlag.AVOIDABLE)).contains("due date");
        assertThat(interest.flags.get(ChargeFlag.AVOIDABLE)).contains("total due");
        assertThat(annual.flags).doesNotContainKey(ChargeFlag.AVOIDABLE);
        assertThat(brokerage.flags).doesNotContainKey(ChargeFlag.AVOIDABLE);
        assertThat(upi.flags).doesNotContainKey(ChargeFlag.AVOIDABLE);
    }

    // ------------------------------------------------------------------ DISPUTE

    @Test @DisplayName("DISPUTE: the same periodic charge taken twice on one day flags the second, with the reason")
    void sameDayDuplicate() {
        var first = charge("HDFC Bank", "1234", ChargeCategory.ACCOUNT_MAINTENANCE, "2026-09-30", "177.00");
        var second = charge("HDFC Bank", "1234", ChargeCategory.ACCOUNT_MAINTENANCE, "2026-09-30", "177.00");
        run(first, second);
        assertThat(first.flags).doesNotContainKey(ChargeFlag.DISPUTE);
        assertThat(second.flags.get(ChargeFlag.DISPUTE)).contains("appears 2 times").contains("30 Sept".substring(0, 2));
    }

    @Test @DisplayName("two ATM charges on the same day are normal and are not a dispute")
    void repeatableChargesAreNotDuplicates() {
        var a = charge("HDFC Bank", "1234", ChargeCategory.ATM_WITHDRAWAL_CHARGE, "2026-09-30", "23.60");
        var b = charge("HDFC Bank", "1234", ChargeCategory.ATM_WITHDRAWAL_CHARGE, "2026-09-30", "23.60");
        run(a, b);
        assertThat(b.flags).doesNotContainKey(ChargeFlag.DISPUTE);
    }

    @Test @DisplayName("DISPUTE: an annual fee charged twice within a year flags the second one")
    void annualFeeTwice() {
        var a = charge("HDFC Bank", "4321", ChargeCategory.CREDIT_CARD_ANNUAL_FEE, "2026-01-10", "500.00");
        var b = charge("HDFC Bank", "4321", ChargeCategory.CREDIT_CARD_ANNUAL_FEE, "2026-07-12", "500.00");
        run(a, b);
        assertThat(b.flags.get(ChargeFlag.DISPUTE)).contains("again on").contains("once a year");
        assertThat(a.flags).doesNotContainKey(ChargeFlag.DISPUTE);
    }

    @Test @DisplayName("annual fees a year apart are normal: recurring, expected and not a dispute")
    void annualFeeYearly() {
        var a = charge("HDFC Bank", "4321", ChargeCategory.CREDIT_CARD_ANNUAL_FEE, "2025-11-10", "500.00");
        var b = charge("HDFC Bank", "4321", ChargeCategory.CREDIT_CARD_ANNUAL_FEE, "2026-11-12", "500.00");
        run(a, b);
        assertThat(b.flags).doesNotContainKey(ChargeFlag.DISPUTE);
        assertThat(b.recurring).isTrue();
        assertThat(b.expected).isTrue();
    }

    @Test @DisplayName("DISPUTE: a fee on a card recorded as lifetime free")
    void feeOnLifetimeFreeCard() {
        var fee = charge("ICICI Bank", "1111", ChargeCategory.CREDIT_CARD_ANNUAL_FEE, "2026-10-01", "499.00");
        fee.cardId = 3L;
        var free = new ChargeAnalyzer.CardInfo(3L, "ICICI Amazon Pay", "ICICI", "1111", BigDecimal.ZERO, "Lifetime free card. 5% back on Amazon");
        ChargeAnalyzer.analyse(List.of(fee), ctx(Map.of(3L, free), List.of(), List.of()));
        assertThat(fee.flags.get(ChargeFlag.DISPUTE)).contains("lifetime free");

        var fee2 = charge("HDFC Bank", "2222", ChargeCategory.CREDIT_CARD_ANNUAL_FEE, "2026-10-01", "499.00");
        fee2.cardId = 4L;
        var normal = new ChargeAnalyzer.CardInfo(4L, "HDFC Regalia", "HDFC", "2222", new BigDecimal("2500"), "Lounge access");
        ChargeAnalyzer.analyse(List.of(fee2), ctx(Map.of(4L, normal), List.of(), List.of()));
        assertThat(fee2.flags).doesNotContainKey(ChargeFlag.DISPUTE);

        var feeNoText = charge("HDFC Bank", "3333", ChargeCategory.CREDIT_CARD_ANNUAL_FEE, "2026-10-01", "499.00");
        feeNoText.cardId = 5L;
        var zeroButNotStated = new ChargeAnalyzer.CardInfo(5L, "HDFC Card", "HDFC", "3333", BigDecimal.ZERO, null);
        ChargeAnalyzer.analyse(List.of(feeNoText), ctx(Map.of(5L, zeroButNotStated), List.of(), List.of()));
        assertThat(feeNoText.flags).as("a zero fee alone is not evidence the card is lifetime free").doesNotContainKey(ChargeFlag.DISPUTE);
    }

    @Test @DisplayName("DISPUTE: a late fee although the minimum due was paid before the due date")
    void lateFeeDespitePayment() {
        var late = charge("HDFC Bank", "4321", ChargeCategory.LATE_PAYMENT_FEE, "2026-09-25", "500.00");
        late.cardId = 9L;
        var statement = new ChargeAnalyzer.StatementInfo(9L, LocalDate.parse("2026-08-20"), LocalDate.parse("2026-09-08"),
            new BigDecimal("1500.00"), new BigDecimal("30000.00"));
        var paid = new ChargeAnalyzer.PaymentInfo(9L, LocalDate.parse("2026-09-05"), new BigDecimal("30000.00"));
        ChargeAnalyzer.analyse(List.of(late), ctx(Map.of(), List.of(statement), List.of(paid)));
        assertThat(late.flags.get(ChargeFlag.DISPUTE)).contains("minimum due").contains("5 Sep 2026").contains("late fee");
    }

    @Test @DisplayName("a late fee is not disputed when the payment came after the due date or fell short of the minimum due")
    void lateFeeIsFairWhenPaymentWasLateOrShort() {
        var statement = new ChargeAnalyzer.StatementInfo(9L, LocalDate.parse("2026-08-20"), LocalDate.parse("2026-09-08"),
            new BigDecimal("1500.00"), new BigDecimal("30000.00"));

        var late = charge("HDFC Bank", "4321", ChargeCategory.LATE_PAYMENT_FEE, "2026-09-25", "500.00");
        late.cardId = 9L;
        var tooLate = new ChargeAnalyzer.PaymentInfo(9L, LocalDate.parse("2026-09-12"), new BigDecimal("30000.00"));
        ChargeAnalyzer.analyse(List.of(late), ctx(Map.of(), List.of(statement), List.of(tooLate)));
        assertThat(late.flags).doesNotContainKey(ChargeFlag.DISPUTE);

        var short1 = charge("HDFC Bank", "4321", ChargeCategory.LATE_PAYMENT_FEE, "2026-09-25", "500.00");
        short1.cardId = 9L;
        var tooSmall = new ChargeAnalyzer.PaymentInfo(9L, LocalDate.parse("2026-09-05"), new BigDecimal("500.00"));
        ChargeAnalyzer.analyse(List.of(short1), ctx(Map.of(), List.of(statement), List.of(tooSmall)));
        assertThat(short1.flags).doesNotContainKey(ChargeFlag.DISPUTE);

        var none = charge("HDFC Bank", "4321", ChargeCategory.LATE_PAYMENT_FEE, "2026-09-25", "500.00");
        none.cardId = 9L;
        ChargeAnalyzer.analyse(List.of(none), ctx(Map.of(), List.of(statement), List.of()));
        assertThat(none.flags).as("no payment on record is not proof the bill was paid").doesNotContainKey(ChargeFlag.DISPUTE);
    }

    @Test @DisplayName("charges the user has rejected or not yet confirmed take no part in the analysis")
    void possibleAndRejectedAreIgnored() {
        var real = sms("2026-01-15", "100.00");
        var possible = sms("2026-04-15", "100.00");
        possible.status = com.marketai.charges.domain.ChargeStatus.POSSIBLE;
        var rejected = sms("2026-07-15", "100.00");
        rejected.status = com.marketai.charges.domain.ChargeStatus.REJECTED;
        run(real, possible, rejected);
        assertThat(real.recurring).isFalse();
        assertThat(possible.flags).isEmpty();
        assertThat(rejected.flags).isEmpty();
    }

    @Test @DisplayName("an ordinary fee gets no flag at all: it is not called unusual, avoidable or disputable without a reason")
    void ordinaryFeeStaysUnflagged() {
        var fee = charge("HDFC Bank", "1234", ChargeCategory.ACCOUNT_MAINTENANCE, "2026-03-01", "118.00");
        run(fee);
        assertThat(fee.flags).isEmpty();
        List<ChargeCandidate> all = new ArrayList<>(List.of(fee));
        assertThat(all.get(0).flags).isEmpty();
    }

    @Test @DisplayName("flag reasons survive being stored and read back")
    void reasonsRoundTrip() {
        var a = sms("2026-01-15", "100.00");
        var b = sms("2026-04-15", "150.00");
        run(a, b);
        String stored = ChargeAnalyzer.writeReasons(b.flags);
        assertThat(ChargeAnalyzer.parseReasons(stored)).isEqualTo(b.flags);
        assertThat(ChargeAnalyzer.parseReasons(null)).isEmpty();
    }
}
