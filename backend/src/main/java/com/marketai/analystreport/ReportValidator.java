package com.marketai.analystreport;

import com.fasterxml.jackson.databind.JsonNode;
import com.marketai.analystreport.AnalystReport.Claim;
import com.marketai.analystreport.AnalystReport.Narrative;
import com.marketai.research.service.NumberGuard;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Checks the model's narrative against the engine output it was given. A narrative that names a
 * different rating or tells the reader what to do is rejected outright; citations to unknown ids
 * are dropped; any figure not in the inputs is masked.
 */
final class ReportValidator {

    static final List<String> RATING_WORDS = List.of("STRONG BUY", "PARTIAL SELL", "INSUFFICIENT DATA", "BUY", "HOLD", "SELL", "AVOID");
    static final List<String> OVERRIDE_PHRASES = List.of("upgrade", "downgrade", "override", "we recommend", "i recommend",
            "should buy", "should sell", "should hold", "should accumulate", "should exit", "rerate to", "re-rate to");
    static final Set<String> CLASSES = Set.of("HOLD_BACK_RISK", "NEUTRAL_SUPPORTIVE");
    static final List<String> SECTIONS = List.of("executiveVerdict", "operatingReality", "debtAndSolvency",
            "governanceAndLiquidity", "compoundingVsCyclicality", "balanceSheetTrajectory", "priceVsFundamentals");

    static final class Rejected extends RuntimeException {
        Rejected(String reason) { super(reason); }
    }

    record NewsNote(String classification, String text) {}

    record PillarNote(String text, List<String> evidence) {}

    record Result(Narrative narrative, Map<String, NewsNote> news, Map<String, PillarNote> pillars, List<String> removed) {}

    private final ReportInputs in;
    private final Set<String> ids;
    private final Set<String> allowedRatingWords;
    private final String engineText;
    private final NumberGuard guard;

    ReportValidator(ReportInputs in) {
        this.in = in;
        this.ids = in.ids();
        this.engineText = engineText(in);
        this.allowedRatingWords = allowedRatingWords(in.audit().rating(), engineText);
        this.guard = new NumberGuard(in.facts(), List.of());
    }

    private static String engineText(ReportInputs in) {
        StringBuilder engine = new StringBuilder();
        for (String a : in.audit().adjustments()) engine.append(a).append(' ');
        if (in.audit().baseRule() != null) engine.append(in.audit().baseRule()).append(' ');
        if (in.audit().summary() != null) engine.append(in.audit().summary()).append(' ');
        if (in.audit().holdJustification() != null) engine.append(in.audit().holdJustification());
        return engine.toString();
    }

    /** The rating's own word, plus any the engine itself used when explaining its adjustments. */
    static Set<String> allowedRatingWords(String rating, String engineText) {
        Set<String> out = new HashSet<>();
        out.add(rating.replace('_', ' '));
        for (String w : RATING_WORDS) if (word(w).matcher(engineText).find()) out.add(w);
        return out;
    }

    Result validate(JsonNode root) {
        if (root == null || !root.isObject()) throw new Rejected("the reply was not a JSON object");
        Map<String, Claim> claims = new LinkedHashMap<>();
        for (String s : SECTIONS) claims.put(s, claim(root.get(s)));
        if (claims.get("executiveVerdict") == null) throw new Rejected("executiveVerdict is missing");

        Map<String, NewsNote> news = new LinkedHashMap<>();
        Set<String> newsIds = new HashSet<>();
        in.news().forEach(n -> newsIds.add(n.id()));
        for (JsonNode n : iter(root.get("news"))) {
            String id = text(n.get("id"));
            String cls = text(n.get("classification"));
            if (id == null || !newsIds.contains(id) || cls == null || !CLASSES.contains(cls)) continue;
            news.put(id, new NewsNote(cls, checked(text(n.get("text")))));
        }

        Map<String, PillarNote> pillars = new LinkedHashMap<>();
        Set<String> names = new HashSet<>();
        in.pillars().forEach(p -> names.add(p.pillar()));
        for (JsonNode p : iter(root.get("pillars"))) {
            String name = text(p.get("name"));
            if (name == null || !names.contains(name)) continue;
            pillars.put(name, new PillarNote(checked(text(p.get("text"))), cites(p.get("evidence"))));
        }

        Narrative narrative = new Narrative(claims.get("executiveVerdict"), claims.get("operatingReality"),
                claims.get("debtAndSolvency"), claims.get("governanceAndLiquidity"), claims.get("compoundingVsCyclicality"),
                claims.get("balanceSheetTrajectory"), claims.get("priceVsFundamentals"));
        return new Result(narrative, news, pillars, guard.removed());
    }

    private Claim claim(JsonNode n) {
        if (n == null || !n.isObject()) return null;
        String t = text(n.get("text"));
        return t == null ? null : new Claim(checked(t), cites(n.get("evidence")));
    }

    /** Rejects a rating or instruction the engine did not give, then masks unverified figures. */
    private String checked(String t) {
        if (t == null) return null;
        String lower = t.toLowerCase(Locale.ROOT);
        String engineLower = engineText.toLowerCase(Locale.ROOT);
        for (String p : OVERRIDE_PHRASES) {
            if (lower.contains(p) && !engineLower.contains(p)) throw new Rejected("it used \"" + p + "\" — the rating is fixed and the report must not advise");
        }
        String rest = t;
        for (String w : RATING_WORDS) {
            if (!word(w).matcher(rest).find()) continue;
            if (!allowedRatingWords.contains(w)) {
                throw new Rejected("it named the rating " + w + ", but the engine's rating is " + in.audit().ratingLabel());
            }
            rest = word(w).matcher(rest).replaceAll(" ");
        }
        return guard.clean(t);
    }

    private List<String> cites(JsonNode n) {
        List<String> out = new ArrayList<>();
        for (JsonNode e : iter(n)) {
            String id = text(e);
            if (id != null && ids.contains(id) && !out.contains(id)) out.add(id);
        }
        return out;
    }

    private static Pattern word(String w) {
        return Pattern.compile("(?<![A-Za-z_])" + Pattern.quote(w) + "(?![A-Za-z_])");
    }

    private static Iterable<JsonNode> iter(JsonNode n) {
        return n == null || !n.isArray() ? List.of() : n;
    }

    private static String text(JsonNode n) {
        if (n == null || !n.isTextual()) return null;
        String s = n.asText().trim();
        return s.isEmpty() ? null : s;
    }
}
