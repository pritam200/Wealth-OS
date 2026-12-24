package com.marketai.decision.model;

/** A pre-display check. A failed critical check blocks the recommendation. */
public record QualityCheck(String name, boolean passed, boolean critical, String detail) {

    public static QualityCheck pass(String name, boolean critical, String detail) {
        return new QualityCheck(name, true, critical, detail);
    }

    public static QualityCheck fail(String name, boolean critical, String detail) {
        return new QualityCheck(name, false, critical, detail);
    }

    public boolean blocking() {
        return critical && !passed;
    }
}
