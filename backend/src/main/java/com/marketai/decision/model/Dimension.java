package com.marketai.decision.model;

import java.util.List;
import java.util.function.UnaryOperator;

/**
 * One scored area of the analysis (fundamentals, valuation, risk…).
 *
 * @param score    -2 (strongly negative) … +2 (strongly positive); null when {@code status} is MISSING
 * @param coverage share of the dimension's inputs that were actually available, 0–1
 * @param findings plain-language reasons behind the score, strongest first
 * @param signals  each measured input with its formula, threshold and source (the Evidence Centre)
 */
public record Dimension(String name, Double score, double coverage, Status status,
                        List<String> findings, List<Evidence> evidence, List<Signal> signals) {

    public enum Status { AVAILABLE, PARTIAL, MISSING }

    public Dimension(String name, Double score, double coverage, Status status, List<String> findings, List<Evidence> evidence) {
        this(name, score, coverage, status, findings, evidence, List.of());
    }

    public static Dimension missing(String name, String why) {
        return new Dimension(name, null, 0, Status.MISSING, List.of(why), List.of(), List.of());
    }

    public boolean usable() {
        return status != Status.MISSING && score != null;
    }

    public Dimension mapSignals(UnaryOperator<Signal> f) {
        return new Dimension(name, score, coverage, status, findings, evidence,
                signals == null ? List.of() : signals.stream().map(f).toList());
    }
}
