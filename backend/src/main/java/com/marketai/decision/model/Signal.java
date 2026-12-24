package com.marketai.decision.model;

import java.util.List;
import java.util.Locale;

/**
 * One measured signal behind a dimension score — the unit of the Evidence Centre. It carries
 * everything needed to check it: what was measured, how, from which inputs, against which
 * threshold, what it contributed to the score, and where the data came from.
 *
 * @param id             stable identifier, {@code <dimension>.<signal>}, the same across runs
 * @param score          component score −2…+2; null for context that is shown but not scored
 * @param weight         weight inside its dimension (0 when not scored)
 * @param kind           FACT when the value is reported, CALCULATION when computed here
 * @param comparison     historical or peer context, when there is one
 * @param limitation     what this signal cannot tell you
 */
public record Signal(String id, String dimension, String name, String value, String formula, List<Input> inputs,
                     String threshold, Double score, double weight, String interpretation, Evidence.Kind kind,
                     String source, String sourceUrl, String dataAsOf, String comparison, String limitation) {

    /** One input to a calculation, with its own provenance. */
    public record Input(String name, String value, String source, String asOf) {}

    public static String id(String dimension, String name) {
        return slug(dimension) + "." + slug(name);
    }

    private static String slug(String s) {
        if (s == null) return "unknown";
        String out = s.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "-").replaceAll("(^-|-$)", "");
        return out.isEmpty() ? "unknown" : out;
    }

    public Signal withSourceUrl(String url) {
        return new Signal(id, dimension, name, value, formula, inputs, threshold, score, weight, interpretation, kind,
                source, url, dataAsOf, comparison, limitation);
    }

    /** Fills source, link and data date where the scorer left them blank. */
    public Signal withProvenance(String src, String url, String asOf) {
        return new Signal(id, dimension, name, value, formula, inputs, threshold, score, weight, interpretation, kind,
                source == null || "Computed".equals(source) ? src : source, sourceUrl == null ? url : sourceUrl,
                dataAsOf == null ? asOf : dataAsOf, comparison, limitation);
    }

    public Signal withComparison(String c) {
        return new Signal(id, dimension, name, value, formula, inputs, threshold, score, weight, interpretation, kind,
                source, sourceUrl, dataAsOf, c, limitation);
    }
}
