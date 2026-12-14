package com.marketai.charges.service;

import com.marketai.charges.api.ChargeDtos.Summary;
import com.marketai.charges.domain.*;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;

class ChargeSummaryBuilderTest {

    private static final LocalDate TODAY = LocalDate.parse("2026-12-08");
    private static final AtomicLong IDS = new AtomicLong(1);

    private static DetectedCharge row(String bank, String mask, ChargeCategory cat, String date, String base, String gst) {
        BigDecimal b = new BigDecimal(base), g = new BigDecimal(gst);
        return DetectedCharge.builder().id(IDS.getAndIncrement()).userId(1L).sourceType(ChargeSourceType.EXPENSE).sourceId(IDS.get())
            .institution(bank).accountMask(mask).accountLabel(bank + " ••" + mask).description("x")
            .chargeDate(LocalDate.parse(date)).baseAmount(b).gstAmount(g).totalAmount(b.add(g)).category(cat)
            .ruleId("r").confidence(0.9).status(ChargeStatus.DETECTED).build();
    }

    @Test @DisplayName("totals split base and GST, exclude rejected and possible charges, and report the possible ones apart")
    void totalsExcludeUndecidedAndRejected() {
        var counted = row("HDFC Bank", "1234", ChargeCategory.SMS_ALERT_CHARGE, "2026-12-01", "15.00", "2.70");
        var older = row("HDFC Bank", "1234", ChargeCategory.SMS_ALERT_CHARGE, "2026-03-01", "15.00", "2.70");
        var possible = row("HDFC Bank", "1234", ChargeCategory.ATM_WITHDRAWAL_CHARGE, "2026-12-02", "100.00", "0");
        possible.setStatus(ChargeStatus.POSSIBLE);
        var rejected = row("HDFC Bank", "1234", ChargeCategory.ATM_WITHDRAWAL_CHARGE, "2026-12-03", "999.00", "0");
        rejected.setStatus(ChargeStatus.REJECTED);

        Summary s = ChargeSummaryBuilder.build(List.of(counted, older, possible, rejected), 2026, TODAY);

        assertThat(s.thisYear().total()).isEqualByComparingTo("35.40");
        assertThat(s.thisYear().base()).isEqualByComparingTo("30.00");
        assertThat(s.thisYear().gst()).isEqualByComparingTo("5.40");
        assertThat(s.thisMonth().total()).isEqualByComparingTo("17.70");
        assertThat(s.possibleCount()).isEqualTo(1);
        assertThat(s.possibleAmount()).isEqualByComparingTo("100.00");
        assertThat(s.byMonth()).hasSize(12);
        assertThat(s.byMonth().get(2).total()).isEqualByComparingTo("17.70");
        assertThat(s.byBank()).hasSize(1);
        assertThat(s.byCategory()).hasSize(1);
        assertThat(s.yearly()).hasSize(1);
    }

    @Test @DisplayName("an annual fee seen in the same month two years running has a confirmed anniversary; one sighting is only an estimate")
    void renewalDates() {
        var y1 = row("HDFC Bank", "4321", ChargeCategory.CREDIT_CARD_ANNUAL_FEE, "2025-11-10", "500.00", "90.00");
        var y2 = row("HDFC Bank", "4321", ChargeCategory.CREDIT_CARD_ANNUAL_FEE, "2026-11-12", "500.00", "90.00");
        var once = row("ICICI Bank", "1111", ChargeCategory.DEBIT_CARD_ANNUAL_FEE, "2026-05-02", "200.00", "36.00");

        var fees = ChargeSummaryBuilder.annualFees(List.of(y1, y2, once), TODAY);

        var hdfc = fees.stream().filter(f -> f.institution().equals("HDFC Bank")).findFirst().orElseThrow();
        assertThat(hdfc.lastChargeDate()).isEqualTo("2026-11-12");
        assertThat(hdfc.nextRenewal()).isEqualTo("2027-11-12");
        assertThat(hdfc.estimated()).isFalse();
        assertThat(hdfc.lastAmount()).isEqualByComparingTo("590.00");

        var icici = fees.stream().filter(f -> f.institution().equals("ICICI Bank")).findFirst().orElseThrow();
        assertThat(icici.nextRenewal()).isEqualTo("2027-05-02");
        assertThat(icici.estimated()).isTrue();
        assertThat(icici.renewalNote()).contains("Estimated");
    }

    @Test @DisplayName("a renewal that has already passed rolls forward and is marked as an estimate")
    void pastRenewalRollsForward() {
        var old = row("Axis Bank", "7777", ChargeCategory.CREDIT_CARD_ANNUAL_FEE, "2024-01-15", "500.00", "0");
        var fee = ChargeSummaryBuilder.annualFees(List.of(old), TODAY).get(0);
        assertThat(fee.nextRenewal()).isAfterOrEqualTo(TODAY);
        assertThat(fee.estimated()).isTrue();
    }

    @Test @DisplayName("comparison lists a charge category only when two or more accounts pay it, and names the dearest and cheapest")
    void crossAccountComparison() {
        var a1 = row("HDFC Bank", "1111", ChargeCategory.CREDIT_CARD_ANNUAL_FEE, "2026-02-01", "2500.00", "450.00");
        var b1 = row("SBI", "2222", ChargeCategory.CREDIT_CARD_ANNUAL_FEE, "2026-03-01", "499.00", "0");
        var solo = row("HDFC Bank", "1111", ChargeCategory.SMS_ALERT_CHARGE, "2026-04-01", "15.00", "0");
        var brokerage = row("Zerodha", "", ChargeCategory.BROKERAGE_STATUTORY, "2026-04-01", "50.00", "0");
        var brokerage2 = row("Upstox", "", ChargeCategory.BROKERAGE_STATUTORY, "2026-04-01", "70.00", "0");

        var cmp = ChargeSummaryBuilder.comparison(List.of(a1, b1, solo, brokerage, brokerage2));

        assertThat(cmp).hasSize(1);
        assertThat(cmp.get(0).category()).isEqualTo("CREDIT_CARD_ANNUAL_FEE");
        assertThat(cmp.get(0).accounts()).hasSize(2);
        assertThat(cmp.get(0).note()).contains("₹2,950").contains("₹499");
    }

    @Test @DisplayName("alerts carry the stored reason for NEW, INCREASED, UNUSUAL and DISPUTE flags, newest first, and skip old ones")
    void alertsCarryReasons() {
        var dispute = row("HDFC Bank", "4321", ChargeCategory.LATE_PAYMENT_FEE, "2026-11-01", "500.00", "0");
        dispute.setFlags("DISPUTE,AVOIDABLE");
        dispute.setFlagReasons("DISPUTE: Paid on time.\nAVOIDABLE: Pay by the due date.");
        var increased = row("HDFC Bank", "1234", ChargeCategory.SMS_ALERT_CHARGE, "2026-12-01", "20.00", "0");
        increased.setFlags("INCREASED");
        increased.setFlagReasons("INCREASED: Rose from ₹15 to ₹20.");
        var old = row("HDFC Bank", "1234", ChargeCategory.SMS_ALERT_CHARGE, "2025-01-01", "20.00", "0");
        old.setFlags("INCREASED");
        old.setFlagReasons("INCREASED: Rose.");

        List<DetectedCharge> rows = new ArrayList<>(List.of(dispute, increased, old));
        var alerts = ChargeSummaryBuilder.alerts(rows, TODAY);

        assertThat(alerts).extracting("flag").containsExactly("INCREASED", "DISPUTE");
        assertThat(alerts.get(1).message()).isEqualTo("Paid on time.");
        Summary s = ChargeSummaryBuilder.build(rows, 2026, TODAY);
        assertThat(s.flaggedCount()).isEqualTo(2);
        assertThat(s.avoidableCount()).isEqualTo(1);
        assertThat(s.avoidableAmount()).isEqualByComparingTo("500.00");
    }
}
