package com.marketai.analystreport;

import com.marketai.analystreport.AnalystReport.EngineAudit;
import com.marketai.analystreport.AnalystReport.NewsItem;
import com.marketai.analystreport.AnalystReport.PillarRow;
import com.marketai.analystreport.AnalystReport.Row;
import com.marketai.decision.forecast.ScenarioForecast;
import com.marketai.decision.forecast.ScenarioForecaster;
import com.marketai.decision.model.Concentration;
import com.marketai.decision.model.Dimension;
import com.marketai.decision.model.Evidence;
import com.marketai.decision.model.InvestmentDecision;
import com.marketai.decision.model.QualityCheck;
import com.marketai.decision.model.ScoreTrail;
import com.marketai.decision.news.NewsIntelligence;
import com.marketai.decision.scoring.StockFundamentals;
import com.marketai.research.model.Fact;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Everything the report states, built by code from one decision: the engine audit, the input
 * sheet with every missing field marked, dated news up to the rating date, the pillars as scored,
 * and the ledger of what was not scored. Also renders the same sheet, with ids, as the only
 * context the model sees.
 */
public record ReportInputs(String assetType, String ratingDate, EngineAudit audit, List<Row> snapshot, List<Row> trend,
                           List<NewsItem> news, List<PillarRow> pillars, List<Row> pillarEvidence, List<Row> scenarios,
                           List<String> missingLedger) {

    static final String NO_SHAREHOLDING = "No shareholding-pattern source is connected";
    static final String NO_ANNUALS = "Annual statements are not stored";
    static final String NOT_APPLICABLE_FUND = "Not applicable — mutual fund";

    public static ReportInputs build(InvestmentDecision d, StockFundamentals f, PriceStats ps) {
        boolean fund = "MUTUAL_FUND".equals(d.getInstrumentType());
        String ratingDate = d.getPriceDate() != null ? d.getPriceDate()
                : d.getGeneratedAt() == null ? null : d.getGeneratedAt().toString().substring(0, 10);
        EngineAudit audit = audit(d, fund);
        List<Row> snapshot = fund ? List.of(new Row("S1", "Company financials", null, null, null, NOT_APPLICABLE_FUND))
                : snapshot(f, ps);
        List<Row> trend = fund ? List.of(new Row("T1", "5-year company trend", null, null, null,
                NOT_APPLICABLE_FUND + " — the fund's multi-year record is in the Performance and Consistency pillars"))
                : trend(f, ps);
        List<NewsItem> news = news(d, ratingDate);
        List<PillarRow> pillars = pillars(d);
        List<Row> evidence = pillarEvidence(d);
        List<Row> scenarios = scenarios(d.getForecast());
        return new ReportInputs(fund ? "MUTUAL_FUND" : "STOCK", ratingDate, audit, snapshot, trend, news, pillars, evidence,
                scenarios, ledger(snapshot, trend, d, fund));
    }

    /* ───────────── engine audit ───────────── */

    static EngineAudit audit(InvestmentDecision d, boolean fund) {
        ScoreTrail t = d.getScoreTrail();
        List<String> adj = t == null || t.adjustments() == null ? List.of() : t.adjustments();
        List<QualityCheck> checks = d.getQualityChecks() == null ? List.of() : d.getQualityChecks();
        List<String> failed = checks.stream().filter(c -> !c.passed())
                .map(c -> c.name() + (c.critical() ? " (critical)" : "") + (c.detail() == null ? "" : ": " + c.detail())).toList();
        String rating = d.getRecommendation() == null ? "INSUFFICIENT_DATA" : d.getRecommendation().name();
        String label = d.getRecommendation() == null ? "INSUFFICIENT DATA" : d.getRecommendation().label();
        boolean lowConf = adj.stream().anyMatch(a -> a.toLowerCase(Locale.ROOT).contains("confidence"));
        String single = fund ? "Not applicable" : cap(adj, "of total assets");
        String thematic = fund ? cap(adj, "of total assets") : "Not applicable";
        String sector = fund ? "Not applicable" : cap(adj, "of your stocks");
        Concentration c = d.getConcentration();
        List<String> disclosures = c == null ? List.of() : c.disclosures().stream().map(ReportInputs::disclosure).toList();
        return new EngineAudit(rating, label, d.getConfidence() == null ? null : d.getConfidence().name(),
                d.getHorizon() == null ? null : d.getHorizon().name(), d.getHorizonLabel(), d.isHorizonAssumed(),
                d.getCompositeScore(), t == null ? null : t.baseRule(), adj,
                (int) checks.stream().filter(QualityCheck::passed).count(), checks.size(), failed, lowConf,
                single, sector, thematic, capsBasis(c, fund), capsScope(c, fund), disclosures,
                c == null ? List.of() : c.warnings(), d.getSummary(), d.getHoldJustification());
    }

    static String capsBasis(Concentration c, boolean fund) {
        if (fund) return "Direct (the fund is the holding)";
        return c == null ? "Not evaluated" : c.label();
    }

    static String capsScope(Concentration c, boolean fund) {
        if (fund) return "The thematic-fund cap compares this fund's value with total assets.";
        if (c == null) return "Your portfolio was not available, so the single-stock and sector caps were not evaluated.";
        String pcts = String.format(Locale.ROOT, " Single stock: %s of total assets (direct %s, through funds %s). Sector: %s of stocks (direct only %s).",
                pctOrDash(c.singleStockPctOfAssets()), pctOrDash(c.directPctOfAssets()), pctOrDash(c.viaFundsPctOfAssets()),
                pctOrDash(c.sectorPctOfEquity()), pctOrDash(c.directSectorPctOfEquity()));
        return switch (c.basis()) {
            case Concentration.LOOK_THROUGH -> "Direct holdings plus every held fund's disclosed portfolio (matched by "
                    + c.matchedBy() + ")." + pcts;
            case Concentration.LOOK_THROUGH_PARTIAL -> "Direct holdings plus the funds whose disclosures could be used; the rest "
                    + "count as direct-only — see the warnings." + pcts;
            case Concentration.DIRECT_ONLY_FALLBACK -> "Direct holdings only: no held fund had a usable disclosure, so exposure "
                    + "through funds is not counted." + pcts;
            default -> "Direct holdings only: no mutual funds are held, so there is nothing to look through." + pcts;
        };
    }

    private static String disclosure(Concentration.Disclosure x) {
        String who = (x.fundName() == null ? "Fund" : x.fundName()) + (x.schemeCode() == null ? "" : " (" + x.schemeCode() + ")");
        return switch (x.status()) {
            case "USED" -> who + ": disclosure of " + x.asOf() + " used";
            case "STALE" -> who + ": disclosure of " + x.asOf() + " is too old — not used";
            default -> who + ": no disclosure — not used";
        };
    }

    private static String pctOrDash(Double v) {
        return v == null ? "—" : String.format(Locale.ROOT, "%.1f%%", v);
    }

    private static String cap(List<String> adjustments, String marker) {
        return adjustments.stream().filter(a -> a.contains(marker)).findFirst()
                .map(a -> "Triggered — " + a).orElse("Not triggered");
    }

    /* ───────────── current financials ───────────── */

    static List<Row> snapshot(StockFundamentals f, PriceStats ps) {
        List<Row> r = new ArrayList<>();
        String src = f == null ? null : f.source();
        String q = f == null || f.mostRecentQuarter() == null ? null : "quarter ending " + f.mostRecentQuarter();
        String noQuote = "No fundamentals were returned for this stock";
        Double rev = f == null ? null : f.totalRevenue();
        Double opMargin = f == null ? null : f.operatingMargin();
        Double op = rev != null && opMargin != null ? rev * opMargin : null;
        Double pat = f == null ? null : f.impliedNetIncome();
        r.add(row(r, "S", "Revenue (trailing twelve months)", cr(rev), q, src, f == null ? noQuote : null));
        r.add(row(r, "S", "Revenue growth, year on year (latest quarter)", pct(f == null ? null : f.revenueGrowth()), q, src, null));
        r.add(row(r, "S", "Operating profit (operating margin × revenue; used in place of EBIT)", cr(op), q, "Computed",
                op == null ? "Operating margin or revenue not available" : "Excludes other income, so it is not reported EBIT"));
        r.add(row(r, "S", "Operating margin", pct(opMargin), q, src, null));
        r.add(row(r, "S", "Net profit (net margin × revenue)", cr(pat), q, "Computed", null));
        r.add(row(r, "S", "Net margin (shown, not scored — no same-industry peers)", pct(f == null ? null : f.profitMargin()), q, src, null));
        r.add(row(r, "S", "Total debt", cr(f == null ? null : f.totalDebt()), q, src, null));
        r.add(row(r, "S", "Cash", cr(f == null ? null : f.totalCash()), q, src, null));
        Double netDebt = f == null || f.totalDebt() == null || f.totalCash() == null ? null : f.totalDebt() - f.totalCash();
        r.add(row(r, "S", "Net debt (debt − cash)", cr(netDebt), q, "Computed", null));
        if (f != null && f.financial()) {
            r.add(row(r, "S", "Debt-to-equity", "Exempt — lender or insurer", q, src, "Borrowing is a lender's raw material, so it is not scored"));
        } else {
            r.add(row(r, "S", "Debt-to-equity", num(f == null ? null : f.debtToEquity()), q, src, null));
        }
        r.add(row(r, "S", "Interest coverage (EBIT ÷ interest)", null, null, null, "Interest expense is not in the connected data"));
        r.add(row(r, "S", "Operating cash flow", cr(f == null ? null : f.operatingCashflow()), q, src, null));
        r.add(row(r, "S", "Free cash flow", cr(f == null ? null : f.freeCashflow()), q, src, null));
        Double ocfPat = f == null || f.operatingCashflow() == null || pat == null || pat <= 0 ? null : f.operatingCashflow() / pat;
        r.add(row(r, "S", "Operating cash flow ÷ net profit", num(ocfPat), q, "Computed",
                pat != null && pat <= 0 ? "Not meaningful for a loss-maker" : null));
        r.add(row(r, "S", "Return on equity", pct(f == null ? null : f.roe()), q, src, null));
        r.add(row(r, "S", "Promoter holding and quarter-on-quarter change", null, null, null, NO_SHAREHOLDING));
        r.add(row(r, "S", "Pledged promoter shares", null, null, null, NO_SHAREHOLDING));
        r.add(row(r, "S", "Average daily traded value (20 sessions)", ps.adtvCrore() == null ? null : String.format(Locale.ROOT, "₹%.2f Cr", ps.adtvCrore()),
                date(ps.asOf()), "Computed from daily close × volume", ps.adtvCrore() == null ? "Daily volumes not available" : null));
        return r;
    }

    /* ───────────── multi-year trend and valuation ───────────── */

    static List<Row> trend(StockFundamentals f, PriceStats ps) {
        List<Row> r = new ArrayList<>();
        String at = date(ps.asOf());
        String calc = "Computed from stored daily closes";
        r.add(row(r, "T", "5-year annual table (revenue, EBIT, net profit, debt, ROE/ROCE by year)", null, null, null, NO_ANNUALS));
        r.add(row(r, "T", "Revenue 5-year CAGR", null, null, null, NO_ANNUALS));
        r.add(row(r, "T", "EBIT 5-year CAGR", null, null, null, NO_ANNUALS));
        r.add(row(r, "T", "Net profit 5-year CAGR", null, null, null, NO_ANNUALS));
        r.add(row(r, "T", "Share price 5-year CAGR", pct(ps.price5yCagr()), at, calc, ps.price5yCagr() == null ? "Under 5 years of stored prices" : null));
        r.add(row(r, "T", "Nifty 50 5-year CAGR (benchmark)", pct(ps.benchmark5yCagr()), at, calc, ps.benchmark5yCagr() == null ? "Under 5 years of stored index prices" : null));
        r.add(row(r, "T", "Largest fall, last 5 years", pct(ps.maxDrawdown5y()), at, calc, ps.maxDrawdown5y() == null ? "Under 5 years of stored prices" : null));
        r.add(row(r, "T", "Largest fall, last 3 years", pct(ps.maxDrawdown3y()), at, calc, ps.maxDrawdown3y() == null ? "Under 3 years of stored prices" : null));
        r.add(row(r, "T", "Historical 5-year median P/E", null, null, null, "Historical EPS is not stored"));
        String src = f == null ? null : f.source();
        r.add(row(r, "T", "Current P/E", num(f == null ? null : f.computedPe()), at, "Price ÷ trailing EPS",
                f != null && f.eps() != null && f.eps() <= 0 ? "Undefined for a loss-maker" : null));
        r.add(row(r, "T", "Current price-to-book", num(f == null ? null : f.pb()), null, src, null));
        r.add(row(r, "T", "Current EV/EBITDA", num(f == null ? null : f.evToEbitda()), null, "Computed", null));
        return r;
    }

    /* ───────────── news up to the rating date ───────────── */

    static List<NewsItem> news(InvestmentDecision d, String ratingDate) {
        if (d.getNews() == null || d.getNews().events() == null) return List.of();
        LocalDate cutoff = ratingDate == null ? LocalDate.now() : LocalDate.parse(ratingDate);
        List<NewsItem> out = new ArrayList<>();
        for (NewsIntelligence.MarketEvent e : d.getNews().events()) {
            if (e.publishedAt() == null || e.publishedAt().toLocalDate().isAfter(cutoff)) continue;
            out.add(new NewsItem("N" + (out.size() + 1), e.publishedAt().toLocalDate().toString(), e.headline(), e.publisher(),
                    e.url(), e.materiality(), e.sentiment(), e.impact(), null, null));
        }
        return out;
    }

    /* ───────────── pillars ───────────── */

    static List<PillarRow> pillars(InvestmentDecision d) {
        List<PillarRow> out = new ArrayList<>();
        List<ScoreTrail.Step> steps = d.getScoreTrail() == null ? List.of() : d.getScoreTrail().steps();
        for (Dimension dim : d.getDimensions() == null ? List.<Dimension>of() : d.getDimensions()) {
            ScoreTrail.Step st = steps.stream().filter(s -> s.dimension().equals(dim.name())).findFirst().orElse(null);
            out.add(new PillarRow(dim.name(), dim.score(), st == null ? null : Math.round(st.weight() * 1000) / 10.0,
                    dim.status().name(), dim.coverage(), dim.findings(), null, List.of()));
        }
        return out;
    }

    static List<Row> pillarEvidence(InvestmentDecision d) {
        List<Row> r = new ArrayList<>();
        for (Dimension dim : d.getDimensions() == null ? List.<Dimension>of() : d.getDimensions()) {
            for (Evidence e : dim.evidence()) {
                if (e.value() == null || e.value().isBlank()) continue;
                r.add(row(r, "P", dim.name() + " — " + e.label(), e.value(), e.asOf(), e.source(), e.kind().name()));
            }
        }
        return r;
    }

    /* ───────────── scenarios (background only) ───────────── */

    static List<Row> scenarios(ScenarioForecast f) {
        if (f == null) return List.of();
        List<Row> r = new ArrayList<>();
        if (f.horizons().isEmpty()) {
            r.add(row(r, "C", "Scenario ranges", null, null, null, f.note() != null ? f.note() : "Too little history"));
            return r;
        }
        for (ScenarioForecast.Band b : f.horizons()) {
            if (!"AVAILABLE".equals(b.status())) {
                r.add(row(r, "C", b.horizon() + " range", null, null, null, b.note()));
                continue;
            }
            String v = String.format(Locale.ROOT, "Bear ₹%.2f (%s) · Base ₹%.2f (%s) · Bull ₹%.2f (%s)",
                    b.bearValue(), pct(b.bear()), b.baseValue(), pct(b.base()), b.bullValue(), pct(b.bull()));
            String held = b.calibration() == null || b.calibration().coverage() == null ? "band not yet testable"
                    : String.format(Locale.ROOT, "10–90 band held in %s of %d past tests", pct(b.calibration().coverage()), b.calibration().tests());
            boolean vol = ScenarioForecaster.METHOD_VOLATILITY.equals(b.method());
            r.add(row(r, "C", b.horizon() + (vol ? " range (volatility band, not a target)" : " range (past outcomes, not a target)"), v, f.asOf(),
                    vol ? "σ of the last " + ScenarioForecaster.VOL_WINDOW + " daily returns" : b.independentWindows() + " independent past windows", held));
        }
        return r;
    }

    /* ───────────── missing ledger ───────────── */

    static List<String> ledger(List<Row> snapshot, List<Row> trend, InvestmentDecision d, boolean fund) {
        Set<String> out = new LinkedHashSet<>();
        for (Row r : snapshot) if (r.value() == null && !(fund && NOT_APPLICABLE_FUND.equals(r.note()))) out.add(r.label() + " — " + r.note());
        for (Row r : trend) if (r.value() == null && !fund) out.add(r.label() + " — " + r.note());
        if (d.getDataGaps() != null) out.addAll(d.getDataGaps());
        if (d.getDimensions() != null) {
            for (Dimension dim : d.getDimensions()) {
                if (dim.status() == Dimension.Status.MISSING) {
                    out.add(dim.name() + " pillar — not scored: " + String.join(" ", dim.findings()));
                }
            }
        }
        return List.copyOf(out);
    }

    /* ───────────── the model's view of the same sheet ───────────── */

    /** Every figure the narrative may use, for {@code NumberGuard}. */
    public List<Fact> facts() {
        List<Fact> out = new ArrayList<>();
        for (List<Row> rows : List.of(snapshot, trend, pillarEvidence, scenarios)) {
            for (Row r : rows) if (r.value() != null) out.add(Fact.text("REPORT", "DATA", r.label(), r.value(), r.asOf(), r.source()));
        }
        for (NewsItem n : news) out.add(Fact.text("NEWS", "DATA", n.headline(), n.headline(), n.date(), n.publisher()));
        if (audit.composite() != null) out.add(Fact.of("ENGINE", "CALCULATION", "Composite", audit.composite(), null, ratingDate, "Engine"));
        out.add(Fact.of("ENGINE", "CALCULATION", "Checks passed", (double) audit.checksPassed(), null, ratingDate, "Engine"));
        out.add(Fact.of("ENGINE", "CALCULATION", "Checks total", (double) audit.checksTotal(), null, ratingDate, "Engine"));
        for (String a : audit.adjustments()) out.add(Fact.text("ENGINE", "CALCULATION", "Adjustment", a, ratingDate, "Engine"));
        for (String c : audit.failedChecks()) out.add(Fact.text("ENGINE", "CALCULATION", "Failed check", c, ratingDate, "Engine"));
        out.add(Fact.text("ENGINE", "CALCULATION", "Cap scope", audit.capsScope(), ratingDate, "Engine"));
        for (String x : audit.capsDisclosures()) out.add(Fact.text("ENGINE", "CALCULATION", "Fund disclosure", x, ratingDate, "Engine"));
        for (String x : audit.capsWarnings()) out.add(Fact.text("ENGINE", "CALCULATION", "Warning", x, ratingDate, "Engine"));
        if (audit.summary() != null) out.add(Fact.text("ENGINE", "CALCULATION", "Summary", audit.summary(), ratingDate, "Engine"));
        if (audit.holdJustification() != null) out.add(Fact.text("ENGINE", "CALCULATION", "Hold justification", audit.holdJustification(), ratingDate, "Engine"));
        for (PillarRow p : pillars) {
            if (p.score() != null) out.add(Fact.of("ENGINE", "CALCULATION", p.pillar() + " score", p.score(), null, ratingDate, "Engine"));
            if (p.weightPct() != null) out.add(Fact.of("ENGINE", "CALCULATION", p.pillar() + " weight", p.weightPct(), "%", ratingDate, "Engine"));
            for (String finding : p.findings()) out.add(Fact.text("ENGINE", "CALCULATION", p.pillar() + " finding", finding, ratingDate, "Engine"));
        }
        // the caps and limits the engine applies, named in the prompt
        for (double limit : new double[]{10, 35, 45}) out.add(Fact.of("ENGINE", "ASSUMPTION", "Limit", limit, "%", null, "Policy"));
        return out;
    }

    /** Ids the narrative may cite. */
    public Set<String> ids() {
        Set<String> out = new LinkedHashSet<>();
        for (List<Row> rows : List.of(snapshot, trend, pillarEvidence, scenarios)) for (Row r : rows) out.add(r.id());
        for (NewsItem n : news) out.add(n.id());
        return out;
    }

    public String context(String subject) {
        StringBuilder sb = new StringBuilder();
        sb.append("SUBJECT: ").append(subject).append(" (").append(assetType).append(")\n");
        sb.append("RATING DATE: ").append(ratingDate).append(" — use nothing dated after it.\n\n");
        sb.append("DETERMINISTIC ENGINE OUTPUT (fixed — explain it, never change it)\n");
        sb.append("- Rating: ").append(audit.ratingLabel()).append(" (confidence ").append(audit.confidence() == null ? "n/a" : audit.confidence()).append(")\n");
        sb.append("- Horizon: ").append(audit.horizon()).append(" (").append(audit.horizonLabel()).append(audit.horizonAssumed() ? ", assumed default" : "").append(")\n");
        if (audit.composite() != null) sb.append("- Composite score: ").append(audit.composite()).append(" on a −2…+2 scale\n");
        if (audit.baseRule() != null) sb.append("- Base rule: ").append(audit.baseRule()).append('\n');
        sb.append("- Adjustments after the base rule: ").append(audit.adjustments().isEmpty() ? "none" : String.join(" | ", audit.adjustments())).append('\n');
        sb.append("- Low-confidence fallback applied: ").append(audit.lowConfidenceFallback() ? "yes" : "no").append('\n');
        sb.append("- Data-quality checks: ").append(audit.checksPassed()).append(" of ").append(audit.checksTotal()).append(" passed")
                .append(audit.failedChecks().isEmpty() ? "" : "; failed: " + String.join(" | ", audit.failedChecks())).append('\n');
        sb.append("- Single-holding cap: ").append(audit.singleHoldingCap()).append("; sector cap: ").append(audit.sectorCap())
                .append("; thematic cap: ").append(audit.thematicCap()).append('\n');
        sb.append("- Cap basis: ").append(audit.capsBasis()).append(". ").append(audit.capsScope()).append('\n');
        if (!audit.capsDisclosures().isEmpty()) sb.append("- Fund disclosures: ").append(String.join(" | ", audit.capsDisclosures())).append('\n');
        if (!audit.capsWarnings().isEmpty()) sb.append("- Data-quality warnings: ").append(String.join(" | ", audit.capsWarnings())).append('\n');
        if (audit.summary() != null) sb.append("- Engine summary: ").append(audit.summary()).append('\n');
        if (audit.holdJustification() != null) sb.append("- Why HOLD: ").append(audit.holdJustification()).append('\n');
        sb.append("\nPILLARS (as scored; weight is this horizon's)\n");
        for (PillarRow p : pillars) {
            sb.append("- ").append(p.pillar()).append(": score ").append(p.score() == null ? "not scored" : p.score())
                    .append(p.weightPct() == null ? "" : ", weight " + p.weightPct() + "%").append(", ").append(p.status())
                    .append(". ").append(String.join(" ", p.findings())).append('\n');
        }
        rows(sb, "CURRENT FINANCIALS", snapshot);
        rows(sb, "MULTI-YEAR TREND AND VALUATION", trend);
        rows(sb, "PILLAR INPUTS", pillarEvidence);
        sb.append("\nNEWS AND CORPORATE ACTIONS (dated, on or before the rating date)\n");
        if (news.isEmpty()) sb.append("- none retrieved\n");
        for (NewsItem n : news) {
            sb.append("- [").append(n.id()).append("] ").append(n.date()).append(" · ").append(n.publisher()).append(" · ").append(n.headline())
                    .append(" (materiality ").append(n.materiality()).append(", sentiment ").append(n.sentiment()).append(")\n");
        }
        rows(sb, "PAST SCENARIO RANGES (background only; never a reason for the rating)", scenarios);
        return sb.toString();
    }

    private static void rows(StringBuilder sb, String title, List<Row> rows) {
        if (rows.isEmpty()) return;
        sb.append('\n').append(title).append('\n');
        for (Row r : rows) {
            sb.append("- [").append(r.id()).append("] ").append(r.label()).append(": ")
                    .append(r.value() == null ? AnalystReport.MISSING : r.value());
            if (r.asOf() != null) sb.append(" (as of ").append(r.asOf()).append(')');
            if (r.note() != null) sb.append(" — ").append(r.note());
            sb.append('\n');
        }
    }

    /* ───────────── formatting ───────────── */

    private static Row row(List<Row> existing, String prefix, String label, String value, String asOf, String source, String note) {
        return new Row(prefix + (existing.size() + 1), label, value, asOf, source, note);
    }

    static String cr(Double v) {
        return v == null ? null : String.format(Locale.ROOT, "₹%,.0f Cr", v / 1e7);
    }

    static String pct(Double v) {
        return v == null ? null : String.format(Locale.ROOT, "%.1f%%", v * 100);
    }

    static String num(Double v) {
        return v == null ? null : String.format(Locale.ROOT, "%.2f", v);
    }

    private static String date(LocalDate d) {
        return d == null ? null : d.toString();
    }
}
