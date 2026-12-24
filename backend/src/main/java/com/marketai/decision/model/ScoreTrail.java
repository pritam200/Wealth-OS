package com.marketai.decision.model;

import java.util.List;

/**
 * The audit trail from dimension scores to the final label: each dimension's score and weight,
 * the weighted composite, the base rule that mapped it to a label, and every policy rule that
 * then changed the label.
 *
 * @param snapshotId stable fingerprint of the inputs that produced this decision, so the same
 *                   evidence can be found again in the recommendation history
 */
public record ScoreTrail(List<Step> steps, Double composite, double coverage, String baseRule,
                         List<String> adjustments, String finalLabel, String snapshotId) {

    /** One dimension's share of the composite; {@code contribution} is null when it was not usable. */
    public record Step(String dimension, Double score, double weight, Double contribution, double coverage,
                       String status, int signalCount) {}

    public static final String BASE_RULE = "Composite ≥ 1.0 with no dimension ≤ −1 → STRONG BUY · ≥ 0.5 → BUY · "
            + "> −0.5 → HOLD · otherwise PARTIAL SELL (held, > −1) / SELL (held) / AVOID (not held). "
            + "Composite = Σ(weight × score) ÷ Σ(weight) over usable dimensions.";
}
