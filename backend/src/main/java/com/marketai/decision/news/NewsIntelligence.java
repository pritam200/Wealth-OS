package com.marketai.decision.news;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Turns raw headlines and exchange filings into classified, de-duplicated events. Pure and
 * deterministic.
 *
 * <p>Rules that keep news from distorting a decision:
 * <ul>
 *   <li>Official exchange filings are kept apart from media reports and labelled VERIFIED; a
 *       media story is CORROBORATED only when two or more publishers carry it.</li>
 *   <li>Syndicated copies of one story are merged (token overlap ≥ {@value #SAME_STORY}), so a
 *       story printed by ten outlets counts once.</li>
 *   <li>Undated media items are dropped — their recency cannot be judged — and anything older
 *       than {@value #CURRENT_DAYS} days is never shown as current.</li>
 *   <li>News can only make a decision more cautious ({@link #overlay}); it can never create a
 *       buy or a sell on its own.</li>
 * </ul>
 */
public final class NewsIntelligence {

    public static final int CURRENT_DAYS = 30;
    public static final int MAX_AGE_DAYS = 180;
    static final double SAME_STORY = 0.6;

    private NewsIntelligence() {}

    public record RawItem(String title, String publisher, String url, LocalDateTime publishedAt, boolean official, String detail) {}

    /**
     * @param materiality    HIGH (can change the investment case), MEDIUM (worth reading), LOW (routine)
     * @param verification  VERIFIED (exchange filing), CORROBORATED (≥2 publishers), UNVERIFIED (one media report)
     * @param current       published within {@value #CURRENT_DAYS} days
     */
    public record MarketEvent(String id, String headline, String publisher, String url, LocalDateTime publishedAt,
                              Instant retrievedAt, String category, String materiality, String sentiment, String impact,
                              String horizon, boolean official, String verification, long ageDays, boolean current,
                              List<String> alsoReportedBy) {}

    public record Result(List<MarketEvent> events, int droppedUndated, int droppedOld, int droppedUnrelated,
                         int mergedDuplicates, String method) {}

    public record Overlay(boolean capBuy, List<String> blockingEvents, List<String> risks, List<String> positives) {}

    public static final String METHOD = "Exchange filings (NSE) are primary and labelled VERIFIED; media headlines are secondary. "
            + "Each item is categorised by whole-word rules, given a materiality and sentiment, and merged with syndicated copies "
            + "(≥60% shared words). Undated media and items older than 180 days are dropped; only items from the last 30 days are current. "
            + "A HIGH-materiality negative event that is verified or corroborated blocks new buying; news never creates a buy or sell.";

    private record Rule(String category, Pattern match, Pattern unless, String materiality, String sentiment, String impact, String horizon) {}

    private static Pattern w(String alternatives) {
        return Pattern.compile("\\b(" + alternatives + ")\\b", Pattern.CASE_INSENSITIVE);
    }

    /** First match wins, so the most serious categories come first. */
    private static final List<Rule> RULES = List.of(
            new Rule("DEFAULT_OR_INSOLVENCY", w("default|defaults|defaulted|insolvency|nclt|bankruptcy|ibc|cirp"), null, "HIGH", "NEGATIVE",
                    "Threatens solvency or creditors' claims — equity can lose most of its value.", "LONG"),
            new Rule("GOVERNANCE_OR_FRAUD", w("fraud|forensic audit|scam|siphon\\w*|misappropriat\\w*|whistle-?blower|accounting irregularit\\w*"), null, "HIGH", "NEGATIVE",
                    "Questions the reliability of reported numbers — every other signal becomes less trustworthy.", "LONG"),
            new Rule("AUDITOR_RESIGNATION", Pattern.compile("\\bauditors?\\b.*\\b(resign\\w*|quits?)\\b|\\b(resign\\w*|quits?)\\b.*\\bauditors?\\b", Pattern.CASE_INSENSITIVE), null,
                    "HIGH", "NEGATIVE", "An auditor leaving mid-term is a recognised governance red flag — read the stated reasons in the filing.", "LONG"),
            new Rule("CREDIT_RATING", Pattern.compile("\\b(crisil|icra|care ratings|india ratings|brickwork|moody'?s|fitch|s&p|credit rating)\\b.*\\bdowngrad\\w*|\\bdowngrad\\w*\\b.*\\b(crisil|icra|care ratings|india ratings|brickwork|moody'?s|fitch|s&p|credit rating)\\b", Pattern.CASE_INSENSITIVE),
                    w("target price|target|brokerage"), "HIGH", "NEGATIVE",
                    "Raises borrowing cost and signals weaker credit quality.", "MEDIUM"),
            new Rule("CREDIT_RATING", w("credit rating|crisil|icra|care ratings|india ratings"), null, "LOW", null, "Rating action — check whether it is an upgrade, reaffirmation or downgrade.", "MEDIUM"),
            new Rule("REGULATORY_ACTION", w("sebi order|show.cause|penalty|penalised|fined|debarred|banned|raid|raids|search and seizure|ed probe|cbi|probe"), null, "MEDIUM", "NEGATIVE",
                    "Regulatory or enforcement action — usually limited in money terms, serious if it touches management or licences.", "MEDIUM"),
            new Rule("PLEDGE_OR_SHAREHOLDING", w("pledge|pledged|encumbrance|invocation of pledge"), w("release|released|revocation|revoked"), "MEDIUM", "NEGATIVE",
                    "Promoter pledging rises — a forced sale risk if the price falls.", "MEDIUM"),
            new Rule("PLEDGE_OR_SHAREHOLDING", w("pledge|encumbrance"), null, "LOW", "POSITIVE", "Pledge released — lowers forced-sale risk.", "MEDIUM"),
            new Rule("MANAGEMENT_CHANGE", Pattern.compile("\\b(ceo|cfo|md|managing director|chairman|whole.time director|key managerial)\\b.*\\b(resign\\w*|steps down|quits?|exit\\w*)\\b|\\b(resign\\w*|steps down|quits?)\\b.*\\b(ceo|cfo|md|managing director|chairman)\\b", Pattern.CASE_INSENSITIVE), null,
                    "MEDIUM", "NEGATIVE", "Senior management exit — watch for the reason and the successor.", "MEDIUM"),
            new Rule("ROUTINE_FILING", w("trading window|compliance certificate|regulation 74|newspaper publication|analysts?/institutional investor meet|investor meet|loss of share certificates?|duplicate share certificates?|esop|esos|allotment of equity shares under"), null,
                    "LOW", "NEUTRAL", "Routine compliance filing — no bearing on the investment case.", "SHORT"),
            new Rule("RESULTS", w("results|quarterly|q[1-4]|earnings|net profit|profit|revenue|ebitda|financial results"), null, "MEDIUM", null,
                    "New reported numbers — the fundamentals used here update when the data provider refreshes.", "MEDIUM"),
            new Rule("MERGER_OR_ACQUISITION", w("acquisition|acquires|acquire|merger|amalgamation|demerger|scheme of arrangement|stake sale|divest\\w*"), null, "MEDIUM", "NEUTRAL",
                    "Changes the business mix — value depends on price paid and integration.", "LONG"),
            new Rule("FUND_RAISING", w("qip|rights issue|preferential (issue|allotment)|fund raising|fund-raising|ncd|warrants"), null, "MEDIUM", "NEUTRAL",
                    "New capital — equity issues dilute existing holders; debt raises leverage.", "MEDIUM"),
            new Rule("ORDER_OR_CONTRACT", w("order|orders|contract|bags|wins|letter of award|loa"), null, "MEDIUM", "POSITIVE",
                    "New business — material only if large relative to revenue.", "MEDIUM"),
            new Rule("DIVIDEND_OR_CORPORATE_ACTION", w("buyback|buy-back"), null, "MEDIUM", "POSITIVE", "Capital return to shareholders.", "SHORT"),
            new Rule("DIVIDEND_OR_CORPORATE_ACTION", w("dividend|bonus|split|sub-division|record date"), null, "LOW", "POSITIVE",
                    "Corporate action — does not change the value of the business.", "SHORT"),
            new Rule("BOARD_MEETING", w("board meeting|outcome of board meeting|intimation of board"), null, "LOW", "NEUTRAL",
                    "Scheduled meeting — the outcome filing is what matters.", "SHORT"),
            new Rule("ANALYST_VIEW", w("target price|target|brokerage|analysts?|rating of buy|overweight|underweight|buy call|sell call|recommends"), null, "LOW", null,
                    "A third party's opinion, not new information about the company.", "SHORT"),
            new Rule("PRICE_MOVE", w("shares|stock|stocks)\\b.*\\b(jump\\w*|surge\\w*|fall\\w*|slump\\w*|rall\\w*|plunge\\w*|soar\\w*|tank\\w*|gain\\w*|drop\\w*"), null, "LOW", null,
                    "Reports a price move — the move is already in the price data.", "SHORT")
    );

    private static final Pattern POS = w("surge[sd]?|jump[sd]?|rises|rise|beats?|record|upgrade[sd]?|wins?|bags|approval|approves|soars?|growth|grows|higher|strong|expands?|expansion|raises guidance");
    private static final Pattern NEG = w("falls?|fell|drops?|declines?|loss|losses|downgrade[sd]?|probe|penalty|fined|weak|miss(es)?|slumps?|plunges?|lower|cuts? guidance|resigns?|default|lawsuit|raid");

    private static final Set<String> STOP = Set.of("the", "a", "an", "of", "to", "in", "on", "for", "and", "at", "as", "by", "with",
            "is", "its", "it", "from", "ltd", "limited", "share", "shares", "stock", "says", "after", "over", "news");

    public static Result classify(List<RawItem> items, Collection<String> companyTerms, LocalDateTime now, Instant retrievedAt) {
        List<Pattern> names = companyTerms == null ? List.of() : companyTerms.stream().filter(t -> t != null && t.length() >= 3)
                .map(t -> Pattern.compile("\\b" + Pattern.quote(t) + "\\b", Pattern.CASE_INSENSITIVE)).toList();
        int undated = 0, old = 0, unrelated = 0;
        List<RawItem> kept = new ArrayList<>();
        for (RawItem r : items) {
            if (r.title() == null || r.title().isBlank()) continue;
            if (r.publishedAt() == null) {
                if (!r.official()) { undated++; continue; }
            } else if (ChronoUnit.DAYS.between(r.publishedAt(), now) > MAX_AGE_DAYS) { old++; continue; }
            String t = stripPublisher(r.title());
            if (!r.official() && !names.isEmpty() && names.stream().noneMatch(p -> p.matcher(t).find())) { unrelated++; continue; }
            kept.add(new RawItem(t, r.publisher(), r.url(), r.publishedAt(), r.official(), r.detail()));
        }
        // Official first, then earliest: the primary or first report becomes the story's record.
        kept.sort(Comparator.comparing(RawItem::official).reversed()
                .thenComparing(RawItem::publishedAt, Comparator.nullsLast(Comparator.naturalOrder())));

        List<Cluster> clusters = new ArrayList<>();
        int merged = 0;
        for (RawItem r : kept) {
            Set<String> tok = tokens(r.title());
            Cluster match = null;
            for (Cluster c : clusters) {
                if (jaccard(c.tokens, tok) >= SAME_STORY) { match = c; break; }
            }
            if (match == null) clusters.add(new Cluster(r, tok));
            else {
                merged++;
                if (r.publisher() != null && !r.publisher().equalsIgnoreCase(match.lead.publisher())) match.others.add(r.publisher());
            }
        }
        List<MarketEvent> out = new ArrayList<>();
        for (Cluster c : clusters) out.add(event(c, now, retrievedAt));
        out.sort(Comparator.comparing((MarketEvent e) -> rank(e.materiality()))
                .thenComparing(MarketEvent::publishedAt, Comparator.nullsLast(Comparator.reverseOrder())));
        return new Result(out, undated, old, unrelated, merged, METHOD);
    }

    /**
     * What the events mean for a decision. Only a current, HIGH-materiality, negative event that
     * is verified (a filing) or corroborated (≥2 publishers) blocks new buying. Everything
     * current and negative is listed as a risk; positive news is shown but never adds to a score.
     */
    public static Overlay overlay(List<MarketEvent> events) {
        List<String> blocking = new ArrayList<>(), risks = new ArrayList<>(), positives = new ArrayList<>();
        for (MarketEvent e : events) {
            if (!e.current()) continue;
            String line = describe(e);
            if ("NEGATIVE".equals(e.sentiment()) && !"LOW".equals(e.materiality())) {
                risks.add(line);
                if ("HIGH".equals(e.materiality()) && !"UNVERIFIED".equals(e.verification())) blocking.add(line);
            } else if ("POSITIVE".equals(e.sentiment()) && !"LOW".equals(e.materiality())) {
                positives.add(line);
            }
        }
        return new Overlay(!blocking.isEmpty(), blocking, risks, positives);
    }

    static String describe(MarketEvent e) {
        String when = e.publishedAt() == null ? "undated" : e.publishedAt().toLocalDate().toString();
        return e.headline() + " (" + e.publisher() + ", " + when + "; " + e.verification().toLowerCase(Locale.ROOT) + ")";
    }

    private static final class Cluster {
        final RawItem lead;
        final Set<String> tokens;
        final Set<String> others = new LinkedHashSet<>();

        Cluster(RawItem lead, Set<String> tokens) {
            this.lead = lead;
            this.tokens = tokens;
        }
    }

    private static MarketEvent event(Cluster c, LocalDateTime now, Instant retrievedAt) {
        RawItem r = c.lead;
        String text = r.title() + (r.detail() != null ? " " + r.detail() : "");
        Rule rule = RULES.stream().filter(x -> x.match().matcher(text).find() && (x.unless() == null || !x.unless().matcher(text).find()))
                .findFirst().orElse(null);
        String category = rule == null ? "GENERAL" : rule.category();
        String materiality = rule == null ? "LOW" : rule.materiality();
        String sentiment = rule != null && rule.sentiment() != null ? rule.sentiment() : lexicon(r.title());
        String impact = rule == null ? "General coverage — no specific bearing on the investment case identified." : rule.impact();
        String horizon = rule == null ? "SHORT" : rule.horizon();
        String verification = r.official() ? "VERIFIED" : !c.others.isEmpty() ? "CORROBORATED" : "UNVERIFIED";
        long age = r.publishedAt() == null ? 0 : Math.max(0, ChronoUnit.DAYS.between(r.publishedAt(), now));
        boolean current = r.publishedAt() != null && age <= CURRENT_DAYS;
        String id = "news." + Integer.toHexString((normalise(r.title()) + "|" + (r.publishedAt() == null ? "" : r.publishedAt().toLocalDate())).hashCode());
        return new MarketEvent(id, r.title(), r.publisher() == null ? (r.official() ? "NSE" : "Unknown publisher") : r.publisher(),
                r.url(), r.publishedAt(), retrievedAt, category, materiality, sentiment, impact, horizon, r.official(), verification,
                age, current, List.copyOf(c.others));
    }

    private static String lexicon(String title) {
        long p = POS.matcher(title).results().count(), n = NEG.matcher(title).results().count();
        return p > n ? "POSITIVE" : n > p ? "NEGATIVE" : "NEUTRAL";
    }

    private static int rank(String materiality) {
        return switch (materiality) { case "HIGH" -> 0; case "MEDIUM" -> 1; default -> 2; };
    }

    static String stripPublisher(String t) {
        int i = t.lastIndexOf(" - ");
        return i > 20 ? t.substring(0, i).trim() : t.trim();
    }

    static String normalise(String t) {
        return t.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", " ").trim();
    }

    static Set<String> tokens(String t) {
        Set<String> out = new HashSet<>();
        for (String s : normalise(t).split(" ")) if (s.length() > 1 && !STOP.contains(s)) out.add(s);
        return out;
    }

    static double jaccard(Set<String> a, Set<String> b) {
        if (a.isEmpty() || b.isEmpty()) return 0;
        Set<String> inter = new HashSet<>(a);
        inter.retainAll(b);
        Set<String> union = new HashSet<>(a);
        union.addAll(b);
        return (double) inter.size() / union.size();
    }
}
