package com.marketai.card.rewards.service;

import com.marketai.card.rewards.api.RewardDtos.MilestoneDto;
import com.marketai.card.rewards.domain.ActionPerk;
import com.marketai.card.rewards.domain.FrictionCharge;
import com.marketai.card.rewards.domain.RewardDataStatus;
import com.marketai.card.rewards.service.CardTermsService.ForeignSpend;
import com.marketai.card.rewards.valuation.SpendContext;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class CardTermsServiceTest {

    private static final LocalDate DAY = LocalDate.of(2026, 12, 24);
    private final CardTermsService terms = BestCardServiceTest.seededTerms();

    private static SpendContext spend(String amount, String category) {
        return new SpendContext(new BigDecimal(amount), category, null, null, null, DAY, null);
    }

    @Test
    @DisplayName("₹10,000 charged in dollars on Regalia Gold costs 2% + GST = ₹236")
    void forexMarkupWithGst() {
        CardTermsService.Friction f = terms.friction("HDFC_REGALIA_GOLD", spend("10000", "Travel"), ForeignSpend.FOREIGN_CURRENCY, BigDecimal.ZERO);
        assertThat(f.amount()).isEqualByComparingTo("236.00");
        assertThat(f.notes()).singleElement().asString().contains("Forex markup 2% + GST");
    }

    @Test
    @DisplayName("Paying a foreign merchant in rupees uses the DCC markup: 1.75% + GST = ₹206.50")
    void dccMarkup() {
        CardTermsService.Friction f = terms.friction("HDFC_REGALIA_GOLD", spend("10000", "Travel"), ForeignSpend.DCC, BigDecimal.ZERO);
        assertThat(f.amount()).isEqualByComparingTo("206.50");
    }

    @Test
    @DisplayName("DCC before 15 May 2026 is not priced from the newer rate")
    void dccBeforeItsEffectiveDate() {
        SpendContext early = new SpendContext(new BigDecimal("10000"), "Travel", null, null, null, LocalDate.of(2026, 3, 1), null);
        CardTermsService.Friction f = terms.friction("HDFC_REGALIA_GOLD", early, ForeignSpend.DCC, BigDecimal.ZERO);
        assertThat(f.amount()).isZero();
        assertThat(f.notes()).singleElement().asString().contains("not stored");
    }

    @Test
    @DisplayName("MoneyBack+'s forex markup is not stated, so nothing is deducted and the ranking says so")
    void missingForexIsNeverAssumedZeroSilently() {
        CardTermsService.Friction f = terms.friction("HDFC_MONEYBACK_PLUS", spend("10000", "Travel"), ForeignSpend.FOREIGN_CURRENCY, BigDecimal.ZERO);
        assertThat(f.amount()).isZero();
        assertThat(f.notes()).singleElement().asString().contains("not stored").contains("real cost is higher");
    }

    @Test
    @DisplayName("Fuel: 1% + GST only on a transaction above ₹15,000")
    void fuelFeeAboveThreshold() {
        assertThat(terms.friction("HDFC_REGALIA_GOLD", spend("15000", "Fuel"), ForeignSpend.NONE, BigDecimal.ZERO).amount()).isZero();
        assertThat(terms.friction("HDFC_REGALIA_GOLD", spend("20000", "Fuel"), ForeignSpend.NONE, BigDecimal.ZERO).amount())
            .isEqualByComparingTo("236.00");
    }

    @Test
    @DisplayName("Rent's fee is capped at ₹4,999 before GST, and is not charged twice when the earn rule already took it")
    void rentCapAndNoDoubleCharge() {
        assertThat(terms.friction("HDFC_REGALIA_GOLD", spend("1000000", "Rent"), ForeignSpend.NONE, BigDecimal.ZERO).amount())
            .isEqualByComparingTo("5898.82");
        assertThat(terms.friction("HDFC_REGALIA_GOLD", spend("50000", "Rent"), ForeignSpend.NONE, new BigDecimal("590")).amount()).isZero();
    }

    @Test
    @DisplayName("Utilities: a monthly threshold cannot be judged from one purchase, so it is a note, not a deduction")
    void monthlyThresholdIsANote() {
        CardTermsService.Friction f = terms.friction("HDFC_REGALIA_GOLD", spend("60000", "Utilities"), ForeignSpend.NONE, BigDecimal.ZERO);
        assertThat(f.amount()).isZero();
        assertThat(f.notes()).singleElement().asString().contains("month's total").contains("50000");
    }

    @Test
    @DisplayName("A travel purchase on Regalia Gold reminds the cardholder of the Boarding Edge upload window")
    void boardingEdgeReminder() {
        List<String> r = terms.reminders("HDFC_REGALIA_GOLD", spend("20000", "Travel"), List.of());
        assertThat(r).anyMatch(s -> s.startsWith("Boarding Edge") && s.contains("3 days before to 6 days after")
            && s.contains("2 per calendar quarter") && s.contains("Primary cardholder only"));
        assertThat(terms.reminders("HDFC_REGALIA_GOLD", spend("20000", "Dining"), List.of())).isEmpty();
    }

    @Test
    @DisplayName("A milestone window closing within 3 days warns that the purchase may post into the next window")
    void settlementNearWindowEnd() {
        List<String> r = terms.reminders("HDFC_REGALIA_GOLD", spend("5000", "Dining"),
            List.of(milestone("IN_PROGRESS", 2L), milestone("IN_PROGRESS", 10L), milestone("ACHIEVED", 1L)));
        assertThat(r).singleElement().asString().contains("posting date").contains("2026-12-26");
    }

    @Test
    @DisplayName("Every curated perk and charge names its source, date checked and status, with unique keys")
    void seedRowsAreSourced() {
        Set<String> keys = new HashSet<>();
        for (ActionPerk p : CardTermsSeedData.perks()) {
            assertThat(keys.add(p.getProgramKey() + "/" + p.getPerkKey())).as(p.getPerkKey()).isTrue();
            assertThat(p.getSourceUrl()).startsWith("https://www.hdfc.bank.in/");
            assertThat(p.getLastVerifiedAt()).isEqualTo(CardTermsSeedData.READ_ON);
            assertThat(p.getVerificationStatus()).isNotNull();
        }
        for (FrictionCharge c : CardTermsSeedData.charges()) {
            assertThat(keys.add(c.getProgramKey() + "/" + c.getChargeKey())).as(c.getChargeKey()).isTrue();
            assertThat(c.getSourceUrl()).startsWith("https://www.hdfc.bank.in/");
            assertThat(c.getLastVerifiedAt()).isEqualTo(CardTermsSeedData.READ_ON);
            assertThat(c.getRatePct() != null || c.getUsdAmount() != null || c.getMinInr() != null)
                .as(c.getChargeKey() + " states an amount").isTrue();
        }
        assertThat(CardTermsSeedData.charges()).noneMatch(c -> "HDFC_MONEYBACK_PLUS".equals(c.getProgramKey())
            && c.getKind() == com.marketai.card.rewards.domain.ChargeKind.FOREX_MARKUP);
    }

    @Test
    @DisplayName("Regalia Gold milestones: the ₹5 lakh voucher is shown but not counted; the terms-backed ones are verified")
    void regaliaMilestones() {
        var rg = RewardMilestoneSeedData.milestones().stream().filter(m -> "HDFC_REGALIA_GOLD".equals(m.getProgramKey())).toList();
        assertThat(rg).extracting(m -> m.getMilestoneKey()).contains("quarterly_voucher", "annual_flight_voucher_750k",
            "annual_flight_voucher_500k", "renewal_fee_waiver", "welcome_memberships", "lounge_domestic_gate");
        assertThat(rg).filteredOn(m -> m.getMilestoneKey().equals("annual_flight_voucher_500k"))
            .singleElement().extracting(m -> m.getVerificationStatus()).isEqualTo(RewardDataStatus.PARTIAL);
        assertThat(rg).filteredOn(m -> !m.getMilestoneKey().equals("annual_flight_voucher_500k"))
            .allMatch(m -> m.getVerificationStatus() == RewardDataStatus.VERIFIED && m.getSourceUrl() != null
                && CardTermsSeedData.READ_ON.equals(m.getLastVerifiedAt()));
        assertThat(rg).filteredOn(m -> m.getMilestoneKey().equals("renewal_fee_waiver"))
            .singleElement().satisfies(m -> assertThat(m.getRewardInr()).isEqualByComparingTo("2950"));
    }

    private static MilestoneDto milestone(String status, Long daysLeft) {
        return new MilestoneDto("k" + daysLeft + status, "Quarterly spends voucher", "SPEND_REWARD", status, "APPLIES", "VERIFIED",
            new BigDecimal("150000"), new BigDecimal("140000"), new BigDecimal("10000"), new BigDecimal("93"),
            LocalDate.of(2026, 10, 1), DAY.plusDays(daysLeft), daysLeft,
            new BigDecimal("1500"), null, "₹1,500 voucher", false, false, null, null, false, BigDecimal.ZERO, false,
            null, List.of(), List.of(), null, null);
    }
}
