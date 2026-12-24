package com.marketai.decision.scoring;

import com.marketai.decision.model.Dimension;
import com.marketai.decision.model.Evidence;
import com.marketai.decision.model.Signal;

import java.util.ArrayList;
import java.util.List;

/**
 * Collects the component scores of one dimension. Each component is either scored or recorded
 * as missing; the dimension's coverage is the scored share, and its score the mean of what was
 * scored. Findings are ordered by how strongly they moved the score.
 *
 * <p>Every scored component, and every noted one that carries evidence, also becomes a
 * {@link Signal}. {@link #spec} adds the formula, threshold band and interpretation to the
 * component just added, so the Evidence Centre can show how the number was judged.
 */
final class ScoreBuilder {

    private final String name;
    private final List<double[]> scores = new ArrayList<>();
    private final List<String> findings = new ArrayList<>();
    private final List<Evidence> evidence = new ArrayList<>();
    private final List<String> gaps = new ArrayList<>();
    private final List<Signal> signals = new ArrayList<>();
    private int expected;

    ScoreBuilder(String name) {
        this.name = name;
    }

    /** A scored component. {@code weight} lets a noisy input count for less than a robust one. */
    ScoreBuilder add(double score, double weight, String finding, Evidence ev) {
        expected++;
        double s = Math.max(-2, Math.min(2, score));
        scores.add(new double[]{s, weight, findings.size()});
        findings.add(finding);
        if (ev != null) evidence.add(ev);
        signals.add(signal(ev, finding, s, weight));
        return this;
    }

    /** A component that the data does not support — lowers coverage and is shown as a gap. */
    ScoreBuilder missing(String what) {
        expected++;
        gaps.add(what);
        return this;
    }

    /** Context shown with the dimension that is deliberately not scored. */
    ScoreBuilder note(String finding, Evidence ev) {
        findings.add(finding);
        if (ev != null) {
            evidence.add(ev);
            signals.add(signal(ev, finding, null, 0));
        }
        return this;
    }

    /**
     * Describes the signal added last: how it is calculated, the bands it is judged against, what
     * the result means, what it cannot tell you, and the inputs it was computed from.
     */
    ScoreBuilder spec(String formula, String threshold, String interpretation, String limitation, Signal.Input... inputs) {
        if (signals.isEmpty()) return this;
        Signal s = signals.remove(signals.size() - 1);
        signals.add(new Signal(s.id(), s.dimension(), s.name(), s.value(), formula, inputs == null ? List.of() : List.of(inputs),
                threshold, s.score(), s.weight(), interpretation != null ? interpretation : s.interpretation(), s.kind(),
                s.source(), s.sourceUrl(), s.dataAsOf(), s.comparison(), limitation));
        return this;
    }

    /** Peer or historical context for the signal added last. */
    ScoreBuilder comparison(String c) {
        if (c != null && !signals.isEmpty()) {
            signals.set(signals.size() - 1, signals.get(signals.size() - 1).withComparison(c));
        }
        return this;
    }

    private Signal signal(Evidence ev, String finding, Double score, double weight) {
        String label = ev != null ? ev.label() : finding;
        return new Signal(Signal.id(name, label), name, label, ev != null ? ev.value() : null, null, List.of(), null,
                score, weight, finding, ev != null ? ev.kind() : Evidence.Kind.CALCULATION,
                ev != null ? ev.source() : null, null, ev != null ? ev.asOf() : null, null, null);
    }

    static Signal.Input in(String name, String value, String source, String asOf) {
        return new Signal.Input(name, value, source, asOf);
    }

    List<String> gaps() {
        return gaps;
    }

    Dimension build(int minScored) {
        if (scores.size() < Math.max(1, minScored)) {
            List<String> why = new ArrayList<>(findings);
            gaps.forEach(g -> why.add("Not available: " + g));
            if (why.isEmpty()) why.add("No usable inputs.");
            return new Dimension(name, null, 0, Dimension.Status.MISSING, why, evidence, signals);
        }
        double sum = 0, w = 0;
        for (double[] s : scores) {
            sum += s[0] * s[1];
            w += s[1];
        }
        double score = Math.round(sum / w * 100) / 100d;
        double coverage = expected == 0 ? 0 : (double) scores.size() / expected;
        List<double[]> ordered = new ArrayList<>(scores);
        ordered.sort((a, b) -> Double.compare(Math.abs(b[0] * b[1]), Math.abs(a[0] * a[1])));
        List<String> out = new ArrayList<>();
        for (double[] s : ordered) out.add(findings.get((int) s[2]));
        for (int i = 0; i < findings.size(); i++) {
            int idx = i;
            if (scores.stream().noneMatch(s -> (int) s[2] == idx)) out.add(findings.get(i));
        }
        gaps.forEach(g -> out.add("Not available: " + g));
        return new Dimension(name, score, Math.round(coverage * 100) / 100d,
                gaps.isEmpty() ? Dimension.Status.AVAILABLE : Dimension.Status.PARTIAL, out, evidence, signals);
    }

    static String pct(Double f) {
        return f == null ? "—" : String.format(java.util.Locale.ROOT, "%.1f%%", f * 100);
    }

    static String num(Double v) {
        return v == null ? "—" : String.format(java.util.Locale.ROOT, "%.2f", v);
    }
}
