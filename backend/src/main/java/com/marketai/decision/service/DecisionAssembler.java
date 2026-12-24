package com.marketai.decision.service;

import com.marketai.decision.model.Dimension;
import com.marketai.decision.model.Evidence;
import com.marketai.decision.model.Horizon;
import com.marketai.decision.model.InvestmentDecision;
import com.marketai.decision.model.PositionContext;
import com.marketai.decision.model.QualityCheck;
import com.marketai.decision.model.Recommendation;
import com.marketai.decision.model.ScoreTrail;
import com.marketai.decision.policy.DecisionPolicy;
import com.marketai.tax.lot.CapitalGainsRates;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Shared assembly of the report format, so stocks and funds read the same way. */
final class DecisionAssembler {

    static final double RISK_FREE_PCT = 6.5;

    static final String DISCLAIMER = "Rules-based analysis of public market data. It is not personalised advice from a "
            + "SEBI-registered investment adviser; check the sources and your own circumstances before acting.";

    private DecisionAssembler() {}

    static InvestmentDecision.InvestmentDecisionBuilder base(DecisionPolicy.Outcome o, List<Dimension> dims,
                                                             List<QualityCheck> checks, Horizon h, boolean horizonAssumed,
                                                             com.marketai.decision.model.DataGrade grade) {
        List<String> gaps = new ArrayList<>();
        for (Dimension d : dims) {
            for (String f : d.findings()) if (f.startsWith("Not available: ")) gaps.add(d.name() + " — " + f.substring(15));
            if (d.status() == Dimension.Status.MISSING) gaps.add(d.name() + " — " + String.join(" ", d.findings()));
        }
        for (QualityCheck c : checks) if (!c.passed()) gaps.add(c.name() + " — " + c.detail());
        List<String> risks = new ArrayList<>(o.risks());
        if (o.recommendation() == Recommendation.INSUFFICIENT_DATA) risks.add(0, o.summary());
        return InvestmentDecision.builder()
                .recommendation(o.recommendation())
                .recommendationLabel(o.recommendation().label())
                .confidence(o.confidence())
                .horizon(h)
                .horizonLabel(h.label())
                .horizonAssumed(horizonAssumed)
                .compositeScore(o.composite())
                .summary(o.summary())
                .holdJustification(o.holdJustification())
                .dimensions(dims)
                .keyReasons(o.keyReasons())
                .risks(risks)
                .dataQuality(grade)
                .qualityChecks(checks)
                .dataGaps(gaps.stream().distinct().toList())
                .generatedAt(Instant.now())
                .engineVersion(InvestmentDecision.ENGINE_VERSION)
                .disclaimer(DISCLAIMER);
    }

    /** Dimension scores → weighted composite → base label → named policy overrides. */
    static ScoreTrail trail(DecisionPolicy.Outcome o, List<Dimension> dims, DecisionPolicy.Instrument instrument,
                            Horizon h, String id, String dataAsOf) {
        java.util.Map<String, Double> w = DecisionPolicy.weights(instrument, h);
        double usableWeight = dims.stream().filter(d -> d.usable() && w.containsKey(d.name()))
                .mapToDouble(d -> w.get(d.name())).sum();
        List<ScoreTrail.Step> steps = new ArrayList<>();
        StringBuilder basis = new StringBuilder(InvestmentDecision.ENGINE_VERSION).append('|').append(id).append('|')
                .append(h).append('|').append(dataAsOf);
        for (Dimension d : dims) {
            Double weight = w.get(d.name());
            if (weight == null) continue;
            Double contribution = d.usable() && usableWeight > 0
                    ? Math.round(weight / usableWeight * d.score() * 1000) / 1000d : null;
            steps.add(new ScoreTrail.Step(d.name(), d.score(), weight, contribution, d.coverage(), d.status().name(),
                    d.signals() == null ? 0 : d.signals().size()));
            basis.append('|').append(d.name()).append('=').append(d.score());
        }
        basis.append('|').append(o.recommendation());
        return new ScoreTrail(steps, o.composite(), o.coverage(), ScoreTrail.BASE_RULE, o.adjustments(),
                o.recommendation().label(), fingerprint(basis.toString()));
    }

    static String fingerprint(String s) {
        try {
            byte[] h = java.security.MessageDigest.getInstance("SHA-256").digest(s.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            return java.util.HexFormat.of().formatHex(h, 0, 8);
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    static List<Evidence> commonAssumptions(Horizon h, boolean horizonAssumed) {
        List<Evidence> a = new ArrayList<>();
        a.add(Evidence.assumption("Horizon", h.label(), horizonAssumed ? "Not given — a long-term horizon is assumed." : "As selected."));
        a.add(Evidence.assumption("Risk-free rate", RISK_FREE_PCT + "% a year", "Approximate 91-day T-bill yield; used in Sharpe, Sortino and alpha."));
        a.add(Evidence.assumption("Score bands", "−2…+2 per dimension", "Fixed bands stated in the methodology, not fitted to past data."));
        return a;
    }

    static String taxNote(PositionContext pos, Recommendation rec, boolean equity) {
        if (pos == null || !pos.held() || !rec.isSell()) return null;
        if (!equity) return "Debt-oriented fund gains are taxed at your slab rate regardless of holding period.";
        Double g = pos.unrealisedPct();
        if (g != null && g < 0) return "Selling books a capital loss, which can be set off against capital gains this year (and carried forward 8 years).";
        Long days = pos.holdingDays();
        if (days == null) return "Equity gains: 20% STCG if held under 12 months, 12.5% LTCG above ₹1.25 lakh a year after that (plus cess).";
        if (days < 365) {
            long left = 365 - days;
            return String.format(Locale.ROOT, "Gains would be short-term (20%% + cess). In %d days they become long-term (12.5%%, first ₹1.25 lakh a year exempt)%s",
                    left, left <= 60 && rec == Recommendation.PARTIAL_SELL ? " — if nothing urgent, waiting may cost less than the tax difference." : ".");
        }
        return "Gains are long-term: 12.5% + cess above ₹1.25 lakh of equity LTCG in the year (rate per CapitalGainsRates: "
                + CapitalGainsRates.LTCG_RATE.movePointRight(2).stripTrailingZeros().toPlainString() + "%).";
    }
}
