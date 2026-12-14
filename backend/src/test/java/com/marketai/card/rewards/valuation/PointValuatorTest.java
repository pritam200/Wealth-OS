package com.marketai.card.rewards.valuation;

import com.marketai.card.rewards.domain.RedemptionType;
import com.marketai.card.rewards.domain.ValuationMode;
import com.marketai.card.rewards.service.SeedViews;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class PointValuatorTest {

    private static PointValuation value(String program, long points, ValuationMode mode, String goal,
                                        Map<String, BigDecimal> overrides, boolean topUp) {
        return PointValuator.value(SeedViews.program(program), SeedViews.partners(), overrides, points, mode, goal, topUp);
    }

    private static RedemptionQuote option(PointValuation v, String key) {
        return v.all().stream().filter(q -> q.optionKey().equals(key)).findFirst().orElseThrow();
    }

    @Test
    @DisplayName("CASH_FLOOR: Legend cash credit pays ₹0.50 a point, split by the 5,000-point monthly cap, one ₹149 + GST fee per request")
    void cashFloorCapAndFees() {
        PointValuation v = value("INDUSIND_LEGEND", 10_000, ValuationMode.CASH_FLOOR, null, null, true);
        RedemptionQuote q = v.chosen();
        assertThat(q.optionKey()).isEqualTo("cash_credit");
        assertThat(q.redemptions()).isEqualTo(2);
        assertThat(q.gross()).isEqualByComparingTo("5000.00");
        assertThat(q.fee()).isEqualByComparingTo("351.64"); // 2 x 149 x 1.18
        assertThat(q.net()).isEqualByComparingTo("4648.36");
    }

    @Test
    @DisplayName("CASH_FLOOR never picks an airline transfer even when it would be worth more")
    void cashFloorIgnoresTransfers() {
        PointValuation v = value("INDUSIND_LEGEND", 10_000, ValuationMode.CASH_FLOOR, null,
            Map.of("KRISFLYER", new BigDecimal("5.00")), true);
        assertThat(v.chosen().type()).isEqualTo(RedemptionType.CASH_CREDIT);
        assertThat(v.best().type()).isEqualTo(RedemptionType.TRANSFER_AIRLINE);
    }

    @Test
    @DisplayName("BEST_AVAILABLE: at the default ₹1 a mile, cash beats a 4:1 KrisFlyer transfer")
    void bestAvailableCashBeatsPoorTransfer() {
        PointValuation v = value("INDUSIND_LEGEND", 10_000, ValuationMode.BEST_AVAILABLE, null, null, true);
        assertThat(v.chosen().optionKey()).isEqualTo("cash_credit");
        RedemptionQuote kf = option(v, "transfer_krisflyer");
        assertThat(kf.partnerUnits()).isEqualTo(2500);
        assertThat(kf.gross()).isEqualByComparingTo("2500.00");
        assertThat(kf.net()).isEqualByComparingTo("2382.00"); // 100 + 18% GST fee
        assertThat(kf.usesEstimate()).isTrue();
    }

    @Test
    @DisplayName("BEST_AVAILABLE flips to the transfer once the user sets a higher ₹ per mile, and marks it as the user's estimate")
    void partnerOverrideChangesBest() {
        PointValuation v = value("INDUSIND_LEGEND", 10_000, ValuationMode.BEST_AVAILABLE, null,
            Map.of("KRISFLYER", new BigDecimal("3.00")), true);
        assertThat(v.chosen().optionKey()).isEqualTo("transfer_krisflyer");
        assertThat(v.chosen().net()).isEqualByComparingTo("7382.00");
        assertThat(v.caveats()).anyMatch(c -> c.contains("estimate"));
    }

    @Test
    @DisplayName("USER_GOAL PARTNER:KRISFLYER values that route even where cash is better, and keeps the cash floor alongside")
    void userGoalPartner() {
        PointValuation v = value("INDUSIND_LEGEND", 10_000, ValuationMode.USER_GOAL, "PARTNER:KRISFLYER", null, true);
        assertThat(v.chosen().optionKey()).isEqualTo("transfer_krisflyer");
        assertThat(v.cashFloor().optionKey()).isEqualTo("cash_credit");
        assertThat(v.cashFloor().net()).isGreaterThan(v.chosen().net());
    }

    @Test
    @DisplayName("USER_GOAL with no matching route falls back to the cash floor and says so")
    void userGoalFallback() {
        PointValuation v = value("HDFC_REGALIA_GOLD", 10_000, ValuationMode.USER_GOAL, "HOTEL", null, true);
        assertThat(v.chosen()).isSameAs(v.cashFloor());
        assertThat(v.caveats()).anyMatch(c -> c.contains("No route for the goal"));
    }

    @Test
    @DisplayName("USER_GOAL AIRLINE picks the best airline route, TRAVEL the best portal or transfer")
    void userGoalAirlineAndTravel() {
        PointValuation air = value("HDFC_REGALIA_GOLD", 10_000, ValuationMode.USER_GOAL, "AIRLINE", null, true);
        assertThat(air.chosen().type()).isEqualTo(RedemptionType.TRANSFER_AIRLINE);
        PointValuation travel = value("HDFC_REGALIA_GOLD", 10_000, ValuationMode.USER_GOAL, "TRAVEL", null, true);
        assertThat(travel.chosen().optionKey()).isEqualTo("smartbuy_travel");
        assertThat(travel.chosen().netPerPoint()).isEqualByComparingTo("0.5");
    }

    @Test
    @DisplayName("Transfer ratio: 2:1 with a 50,000-point monthly cap splits 120,000 points into three requests and floors the miles")
    void transferRatioAndCap() {
        PointValuation v = value("HDFC_REGALIA_GOLD", 120_000, ValuationMode.BEST_AVAILABLE, null, null, false);
        RedemptionQuote q = option(v, "transfer_krisflyer");
        assertThat(q.redemptions()).isEqualTo(3);
        assertThat(q.partnerUnits()).isEqualTo(60_000);
        assertThat(q.gross()).isEqualByComparingTo("60000.00");
    }

    @Test
    @DisplayName("A fixed fee swallows a small balance entirely: 300 Regalia points through statement credit net to nothing")
    void feesDominateSmallBalance() {
        PointValuation v = value("HDFC_REGALIA_GOLD", 300, ValuationMode.CASH_FLOOR, null, null, false);
        assertThat(v.chosen().gross()).isEqualByComparingTo("45.00");
        assertThat(v.chosen().fee()).isEqualByComparingTo("59.00");
        assertThat(v.chosen().net()).isEqualByComparingTo("0.00");
    }

    @Test
    @DisplayName("A real balance below the minimum is flagged not redeemable; a reference batch is topped up to it")
    void minimumPoints() {
        PointValuation real = value("INDUSIND_LEGEND", 400, ValuationMode.CASH_FLOOR, null, null, false);
        assertThat(real.chosen().redeemableNow()).isFalse();
        PointValuation reference = value("INDUSIND_LEGEND", 400, ValuationMode.CASH_FLOOR, null, null, true);
        assertThat(reference.chosen().redeemableNow()).isTrue();
        assertThat(reference.chosen().redeemedPoints()).isGreaterThanOrEqualTo(500);
    }

    @Test
    @DisplayName("A route whose value the issuer does not state is left out, with a caveat, rather than guessed")
    void unknownValueNotInvented() {
        PointValuation v = value("INDUSIND_LEGEND", 10_000, ValuationMode.BEST_AVAILABLE, null, null, true);
        assertThat(v.all()).noneMatch(q -> q.optionKey().equals("vouchers"));
        assertThat(v.caveats()).anyMatch(c -> c.contains("do not state a rupee value"));
    }

    @Test
    @DisplayName("When a programme has no cash route, the floor falls back to the nearest flexible one with a warning")
    void floorFallsBackToFlexible() {
        PointValuation v = value("FEDERAL_SIGNET", 10_000, ValuationMode.CASH_FLOOR, null, null, true);
        assertThat(v.chosen()).isNotNull();
        PointValuation icici = value("ICICI_AMAZON_PAY", 10_000, ValuationMode.CASH_FLOOR, null, null, true);
        assertThat(icici.chosen().liquidity()).isEqualTo(RedemptionType.Liquidity.FLEXIBLE);
        assertThat(icici.caveats()).anyMatch(c -> c.contains("no route that pays against your bill"));
    }

    @Test
    @DisplayName("Best available is never below the cash floor, in any stored programme")
    void bestAtLeastFloor() {
        SeedViews.programs().keySet().forEach(p -> {
            PointValuation v = value(p, 10_000, ValuationMode.BEST_AVAILABLE, null, null, true);
            if (v.best() != null && v.cashFloor() != null) {
                assertThat(v.best().netPerPoint()).as(p).isGreaterThanOrEqualTo(v.cashFloor().netPerPoint());
            }
        });
    }

    @Test
    @DisplayName("The Maharaja placeholder has no value, so its route is left out of BEST_AVAILABLE with a caveat that says why")
    void placeholderPartnerExcluded() {
        PointValuation v = value("INDUSIND_PINNACLE", 20_000, ValuationMode.BEST_AVAILABLE, null, null, true);
        assertThat(v.all()).noneMatch(q -> q.optionKey().equals("transfer_maharaja"));
        assertThat(v.caveats()).anyMatch(c -> c.contains("Maharaja") && c.contains("no value is set"));
    }

    @Test
    @DisplayName("A placeholder can never win BEST_AVAILABLE, even when every other route is worth almost nothing")
    void placeholderNeverBest() {
        for (String program : new String[] {"HDFC_REGALIA_GOLD", "INDUSIND_LEGEND", "INDUSIND_TIGER", "INDUSIND_PINNACLE"}) {
            PointValuation v = value(program, 50_000, ValuationMode.BEST_AVAILABLE, null, null, true);
            if (v.best() != null) assertThat(v.best().optionKey()).as(program).isNotEqualTo("transfer_maharaja");
        }
    }

    @Test
    @DisplayName("Once the user sets a Maharaja value the route is valued, and flagged as the user's estimate")
    void placeholderUsedOnlyWithUserValue() {
        PointValuation v = value("INDUSIND_LEGEND", 20_000, ValuationMode.BEST_AVAILABLE, null,
            Map.of("AIR_INDIA_MAHARAJA", new BigDecimal("3.00")), true);
        RedemptionQuote q = option(v, "transfer_maharaja");
        assertThat(q.usesEstimate()).isTrue();
        assertThat(q.gross()).isPositive();
    }
}
