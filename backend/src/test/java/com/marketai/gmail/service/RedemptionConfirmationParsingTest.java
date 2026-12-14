package com.marketai.gmail.service;

import com.marketai.gmail.ledger.EmailFinancialEvent;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** Units, reference numbers and the confirmation test, read from the wording AMC and registrar emails use. */
class RedemptionConfirmationParsingTest {

    private static EmailFinancialEvent ev(String type, String evidence) {
        return EmailFinancialEvent.builder().eventType(type).evidence(evidence).build();
    }

    @Test
    @DisplayName("unit counts as HDFC and CAMS state them")
    void explicitUnits() {
        assertThat(RedemptionInProgressService.extractExplicitUnits(ev("MF/REDEMPTION",
            "Units redeemed: 2,494.112 Reference No: UT0176069511"), null)).isEqualByComparingTo("2494.112");
        assertThat(RedemptionInProgressService.extractExplicitUnits(ev("MF/REDEMPTION",
            "Redemption of 132.008 units processed"), null)).isEqualByComparingTo("132.008");
        assertThat(RedemptionInProgressService.extractExplicitUnits(ev("MF/REDEMPTION",
            "No. of Units: 1,200.803"), null)).isEqualByComparingTo("1200.803");
        assertThat(RedemptionInProgressService.extractExplicitUnits(ev("MF/REDEMPTION",
            "Units All Free Units Transaction Initiated Date 09-Dec-2026 11:13:40 AM"), null)).isNull();
        assertThat(RedemptionInProgressService.extractExplicitUnits(ev("MF/REDEMPTION",
            "Folio Number 23326883 Units: All Free Units"), null)).isNull();
    }

    @Test
    @DisplayName("reference numbers: HDFC UT refs and CAMS numeric refs, never a folio or a date")
    void references() {
        assertThat(RedemptionInProgressService.referenceOf(ev("MF/REDEMPTION",
            "Transaction Reference Number: UT0175913999"), null)).isEqualTo("UT0175913999");
        assertThat(RedemptionInProgressService.referenceOf(ev("MF/REDEMPTION",
            "Ref No. UT0175240738"), null)).isEqualTo("UT0175240738");
        assertThat(RedemptionInProgressService.referenceOf(ev("MF/REDEMPTION",
            "CAMS Reference Number 3806768187"), null)).isEqualTo("3806768187");
        assertThat(RedemptionInProgressService.referenceOf(ev("MF/REDEMPTION",
            "Folio Number 23326883 Transaction Initiated Date 09-Dec-2026"), null)).isNull();
    }

    @Test
    @DisplayName("a SIP or mandate debit misfiled as a redemption is not a unit confirmation")
    void debitsAreNotConfirmations() {
        assertThat(RedemptionInProgressService.isUnitConfirmation(ev("MF/REDEMPTION",
            "Redemption processed: Units redeemed 132.008"), null)).isTrue();
        assertThat(RedemptionInProgressService.isUnitConfirmation(ev("MF/REDEMPTION",
            "Rs 5000 has been debited towards HDFC Mutual Fund OTM, 25.4 units"), null)).isFalse();
        assertThat(RedemptionInProgressService.isUnitConfirmation(ev("MF/REDEMPTION",
            "Redemption processed: Units redeemed 132.008"),
            "From: alerts@axis.bank.in\nRedemption processed: Units redeemed 132.008")).isFalse();
    }
}
