package com.marketai.charges.service;

import com.marketai.charges.domain.ChargeCategory;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;

import static com.marketai.charges.service.ChargeTestData.charge;
import static com.marketai.charges.service.ChargeTestData.gst;
import static org.assertj.core.api.Assertions.assertThat;

class GstPairingTest {

    @Test @DisplayName("GST of about 18% on the same date and account joins its charge; GST and total are shown separately")
    void pairsGstWithItsCharge() {
        var fee = charge("HDFC Bank", "1234", ChargeCategory.SMS_ALERT_CHARGE, "2026-03-31", "100.00");
        var tax = gst("HDFC Bank", "1234", "2026-03-31", "18.00");
        GstPairing.pair(List.of(fee, tax));

        assertThat(tax.mergedIntoBase).isTrue();
        assertThat(fee.base).isEqualByComparingTo("100.00");
        assertThat(fee.gst).isEqualByComparingTo("18.00");
        assertThat(fee.total()).isEqualByComparingTo("118.00");
        assertThat(fee.gstSources.toString()).isEqualTo(tax.sourceKey());
    }

    @Test @DisplayName("GST that is not 18% of the charge is not paired; it stays its own row")
    void doesNotPairWhenTheAmountDoesNotFit() {
        var fee = charge("HDFC Bank", "1234", ChargeCategory.SMS_ALERT_CHARGE, "2026-03-31", "100.00");
        var tax = gst("HDFC Bank", "1234", "2026-03-31", "40.00");
        GstPairing.pair(List.of(fee, tax));

        assertThat(tax.mergedIntoBase).isFalse();
        assertThat(fee.gst).isEqualByComparingTo("0");
        assertThat(tax.total()).isEqualByComparingTo("40.00");
        assertThat(tax.base).isEqualByComparingTo("0");
    }

    @Test @DisplayName("GST on another account or another date is never paired")
    void respectsAccountAndDate() {
        var fee = charge("HDFC Bank", "1234", ChargeCategory.ATM_WITHDRAWAL_CHARGE, "2026-03-10", "21.00");
        var otherAccount = gst("ICICI Bank", "9999", "2026-03-10", "3.78");
        var otherDate = gst("HDFC Bank", "1234", "2026-03-20", "3.78");
        GstPairing.pair(List.of(fee, otherAccount, otherDate));
        assertThat(fee.gst).isEqualByComparingTo("0");
        assertThat(otherAccount.mergedIntoBase).isFalse();
        assertThat(otherDate.mergedIntoBase).isFalse();
    }

    @Test @DisplayName("one GST line covering two charges of the day is split between them")
    void splitsOneGstLineAcrossCharges() {
        var a = charge("HDFC Bank", "1234", ChargeCategory.ATM_WITHDRAWAL_CHARGE, "2026-04-02", "20.00");
        var b = charge("HDFC Bank", "1234", ChargeCategory.SMS_ALERT_CHARGE, "2026-04-02", "30.00");
        var tax = gst("HDFC Bank", "1234", "2026-04-02", "9.00");
        GstPairing.pair(List.of(a, b, tax));

        assertThat(tax.mergedIntoBase).isTrue();
        assertThat(a.gst.add(b.gst)).isEqualByComparingTo("9.00");
        assertThat(a.gst).isEqualByComparingTo("3.60");
        assertThat(b.gst).isEqualByComparingTo("5.40");
    }

    @Test @DisplayName("CGST and SGST of 9% each land on the same charge")
    void cgstAndSgst() {
        var fee = charge("Axis Bank", "5555", ChargeCategory.CHEQUE_RETURN, "2026-05-05", "300.00");
        var cgst = gst("Axis Bank", "5555", "2026-05-05", "27.00");
        var sgst = gst("Axis Bank", "5555", "2026-05-05", "27.00");
        GstPairing.pair(List.of(fee, cgst, sgst));

        assertThat(cgst.mergedIntoBase).isTrue();
        assertThat(sgst.mergedIntoBase).isTrue();
        assertThat(fee.gst).isEqualByComparingTo("54.00");
        assertThat(fee.total()).isEqualByComparingTo("354.00");
    }

    @Test @DisplayName("each GST line is used once, so two equal charges do not share one GST line")
    void gstIsNotReused() {
        var a = charge("HDFC Bank", "1234", ChargeCategory.SMS_ALERT_CHARGE, "2026-06-01", "100.00");
        var b = charge("HDFC Bank", "1234", ChargeCategory.SMS_ALERT_CHARGE, "2026-06-01", "100.00");
        var tax = gst("HDFC Bank", "1234", "2026-06-01", "18.00");
        GstPairing.pair(List.of(a, b, tax));
        assertThat(a.gst.add(b.gst)).isEqualByComparingTo("18.00");
        assertThat(a.gst.signum() == 0 || b.gst.signum() == 0).isTrue();
    }

    @Test @DisplayName("brokerage and statutory charges are not paired with GST lines")
    void brokerageIsLeftAlone() {
        var brokerage = charge("Zerodha", "", ChargeCategory.BROKERAGE_STATUTORY, "2026-06-01", "100.00");
        var tax = gst("Zerodha", "", "2026-06-01", "18.00");
        GstPairing.pair(List.of(brokerage, tax));
        assertThat(tax.mergedIntoBase).isFalse();
        assertThat(brokerage.gst).isEqualByComparingTo(BigDecimal.ZERO);
    }
}
