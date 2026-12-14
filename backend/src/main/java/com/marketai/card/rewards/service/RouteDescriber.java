package com.marketai.card.rewards.service;

import com.marketai.card.rewards.api.RewardDtos.Route;
import com.marketai.card.rewards.domain.RedemptionType;
import com.marketai.card.rewards.valuation.RedemptionQuote;

import java.math.BigDecimal;
import java.math.RoundingMode;

/** Turns a quote into the sentence the UI shows ("Transfer to KrisFlyer at 2:1, about ₹0.50 a point"). */
final class RouteDescriber {

    private RouteDescriber() {}

    static Route route(RedemptionQuote q) {
        if (q == null) return null;
        return new Route(q.label(), q.type().name(), q.liquidity().name(), describe(q),
            q.netPerPoint().setScale(4, RoundingMode.HALF_UP), q.usesEstimate(),
            q.status() == null ? null : q.status().name(), q.sourceUrl(), q.note());
    }

    static String describe(RedemptionQuote q) {
        String perPoint = "₹" + q.netPerPoint().setScale(2, RoundingMode.HALF_UP).toPlainString() + " a point";
        StringBuilder sb = new StringBuilder();
        if (q.type().isTransfer()) {
            sb.append("Transfer to ").append(q.partnerName() == null ? q.partnerKey() : q.partnerName())
                .append(" at ").append(ratio(q.ratioPointsIn())).append(':').append(ratio(q.ratioUnitsOut()))
                .append(", about ").append(perPoint);
            if (q.assumedInrPerUnit() != null) {
                sb.append(" (assumes ₹").append(q.assumedInrPerUnit().setScale(2, RoundingMode.HALF_UP).toPlainString())
                    .append(" per ").append(q.unitName()).append(q.usesEstimate() ? ", an estimate)" : ")");
            }
        } else {
            sb.append(q.label()).append(": ").append(perPoint);
            if (q.type() == RedemptionType.TRAVEL_PORTAL) sb.append(" when used on a booking");
        }
        if (q.fee() != null && q.fee().signum() > 0) {
            sb.append(", after ₹").append(q.fee().setScale(0, RoundingMode.HALF_UP).toPlainString()).append(" in fees");
        }
        return sb.toString();
    }

    private static String ratio(BigDecimal v) {
        return v == null ? "?" : v.stripTrailingZeros().toPlainString();
    }
}
