package com.marketai.mf.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class MfRedemptionPricingTest {

    private static MfRedemptionPricing.Priced price(String proceeds, String nav, String held) {
        return MfRedemptionPricing.price(new BigDecimal(proceeds), new BigDecimal(nav), new BigDecimal(held), null);
    }

    @Test
    @DisplayName("₹3,28,797.46 at the NAV of 6 Nov is 140.75 units against 133.081 held: the whole holding, 5.8% over")
    void aSmallOvershootIsTheWholeHolding() {
        var p = price("328797.46", "2335.942", "133.0810");
        assertThat(p.kind()).isEqualTo(MfRedemptionPricing.Kind.FULL);
        assertThat(p.units()).isEqualByComparingTo("133.0810");
        assertThat(p.units().multiply(p.price())).isCloseTo(new BigDecimal("328797.46"), org.assertj.core.data.Offset.offset(new BigDecimal("0.05")));
    }

    @Test
    @DisplayName("a quotient a hair under the holding is the whole holding")
    void roundingSlack() {
        assertThat(price("311000", "2336", "133.1000").kind()).isEqualTo(MfRedemptionPricing.Kind.FULL);
    }

    @Test
    @DisplayName("a clearly smaller amount is a partial redemption at the published NAV")
    void partial() {
        var p = price("100000", "2335.942", "133.0810");
        assertThat(p.kind()).isEqualTo(MfRedemptionPricing.Kind.PARTIAL);
        assertThat(p.units()).isEqualByComparingTo("42.8093");
        assertThat(p.price()).isCloseTo(new BigDecimal("2335.942"), org.assertj.core.data.Offset.offset(new BigDecimal("0.01")));
    }

    @Test
    @DisplayName("far more than was held is never clamped")
    void exceeds() {
        var p = price("328797.46", "2335.942", "100");
        assertThat(p.kind()).isEqualTo(MfRedemptionPricing.Kind.EXCEEDS_HOLDING);
        assertThat(p.units()).isEqualByComparingTo("140.7558");
    }

    @Test
    @DisplayName("nothing held on the day is a missing purchase")
    void nothingHeld() {
        assertThat(price("5000", "100", "0").kind()).isEqualTo(MfRedemptionPricing.Kind.EXCEEDS_HOLDING);
    }

    @Test
    @DisplayName("no NAV, no estimate")
    void needsAPositiveNav() {
        assertThatThrownBy(() -> price("5000", "0", "10")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @org.junit.jupiter.api.DisplayName("a request for all units redeems the whole holding even when proceeds ÷ NAV falls a little short of it")
    void allUnitsLeavesNoResidue() {
        java.math.BigDecimal proceeds = new java.math.BigDecimal("328797.46");
        java.math.BigDecimal nav = new java.math.BigDecimal("2335.942");
        java.math.BigDecimal held = new java.math.BigDecimal("141.7000");

        var stated = MfRedemptionPricing.price(proceeds, nav, held, MfRedemptionPricing.DEFAULT_OVERSHOOT, false);
        org.assertj.core.api.Assertions.assertThat(stated.kind()).as("a quotient 0.7% short reads as a part-redemption without the request's words")
            .isEqualTo(MfRedemptionPricing.Kind.PARTIAL);

        var all = MfRedemptionPricing.price(proceeds, nav, held, MfRedemptionPricing.DEFAULT_OVERSHOOT, true);
        org.assertj.core.api.Assertions.assertThat(all.kind()).isEqualTo(MfRedemptionPricing.Kind.FULL);
        org.assertj.core.api.Assertions.assertThat(all.units()).isEqualByComparingTo(held);
        org.assertj.core.api.Assertions.assertThat(all.units().multiply(all.price()))
            .isCloseTo(proceeds, org.assertj.core.data.Offset.offset(new java.math.BigDecimal("0.05")));
    }

    @Test
    @org.junit.jupiter.api.DisplayName("all units still refuses a quotient far from the holding: that is a missing purchase, not a full redemption")
    void allUnitsDoesNotHideAMissingPurchase() {
        java.math.BigDecimal nav = new java.math.BigDecimal("100");
        var tooMany = MfRedemptionPricing.price(new java.math.BigDecimal("30000"), nav, new java.math.BigDecimal("100"),
            MfRedemptionPricing.DEFAULT_OVERSHOOT, true);
        org.assertj.core.api.Assertions.assertThat(tooMany.kind()).isEqualTo(MfRedemptionPricing.Kind.EXCEEDS_HOLDING);
        var tooFew = MfRedemptionPricing.price(new java.math.BigDecimal("5000"), nav, new java.math.BigDecimal("100"),
            MfRedemptionPricing.DEFAULT_OVERSHOOT, true);
        org.assertj.core.api.Assertions.assertThat(tooFew.kind()).isEqualTo(MfRedemptionPricing.Kind.PARTIAL);
    }
}
