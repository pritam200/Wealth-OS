package com.marketai.decision.scoring;

import com.marketai.decision.calc.Technicals;
import com.marketai.decision.model.Dimension;
import com.marketai.decision.model.Evidence;

import java.util.List;
import java.util.Locale;

import static com.marketai.decision.scoring.ScoreBuilder.in;
import static com.marketai.decision.scoring.ScoreBuilder.num;
import static com.marketai.decision.scoring.ScoreBuilder.pct;

/**
 * The stock scoring model. Five dimensions, each scored -2…+2 from explicit bands. The bands are
 * stated judgement (an {@link Evidence.Kind#ASSUMPTION}), not fitted parameters, and are kept
 * coarse on purpose so they do not overfit any one period.
 *
 * <p>Sector-aware where the metric's meaning depends on it: for banks, NBFCs and insurers debt is
 * raw material rather than leverage, and EBITDA is not meaningful, so D/E and EV/EBITDA are not
 * scored for them and P/B is used instead.
 *
 * <p>Inputs the app has no source for (ROCE, interest coverage, promoter holding and pledging,
 * peer multiples, a historical P/E band) are recorded as gaps. They lower coverage, and with it
 * the confidence a decision can carry — they are never filled with a default.
 */
public final class StockScorer {

    public static final String FUNDAMENTALS = "Fundamentals";
    public static final String GROWTH = "Growth";
    public static final String VALUATION = "Valuation";
    public static final String TECHNICAL = "Technical";
    public static final String RISK = "Risk";

    private StockScorer() {}

    public static List<Dimension> score(StockFundamentals f, Technicals t, double riskFreePct) {
        return List.of(fundamentals(f), growth(f), valuation(f, riskFreePct), technical(t), risk(t));
    }

    public static Dimension fundamentals(StockFundamentals f) {
        ScoreBuilder b = new ScoreBuilder(FUNDAMENTALS);
        if (f == null) return Dimension.missing(FUNDAMENTALS, "No fundamentals are available for this stock.");
        String src = f.source();
        String asOf = f.mostRecentQuarter() != null ? "quarter ending " + f.mostRecentQuarter() : null;

        if (f.roe() != null) {
            double r = f.roe();
            double s = r >= 0.20 ? 2 : r >= 0.15 ? 1 : r >= 0.10 ? 0 : r >= 0 ? -1 : -2;
            b.add(s, 1, "Return on equity " + pct(r) + (s > 0 ? " — high" : s < 0 ? " — weak" : " — average"),
                    Evidence.fact("Return on equity", pct(r), src, asOf))
             .spec("Net income ÷ average shareholders' equity (as reported by the provider)",
                   "≥20% → +2 · ≥15% → +1 · ≥10% → 0 · ≥0% → −1 · <0% → −2",
                   null, "Trailing twelve months only; high leverage can inflate ROE, so read it with debt/equity.");
        } else b.missing("return on equity");

        if (f.financial()) {
            b.note("Debt/equity is not scored for a lender or insurer — borrowing is its raw material.", null);
        } else if (f.debtToEquity() != null) {
            double d = f.debtToEquity();
            double s = d <= 0.3 ? 2 : d <= 0.7 ? 1 : d <= 1.5 ? 0 : d <= 2.5 ? -1 : -2;
            b.add(s, 1, "Debt/equity " + num(d) + (s > 0 ? " — conservative" : s < 0 ? " — leveraged" : ""),
                    Evidence.fact("Debt/equity", num(d), src, asOf))
             .spec("Total debt ÷ shareholders' equity", "≤0.3 → +2 · ≤0.7 → +1 · ≤1.5 → 0 · ≤2.5 → −1 · >2.5 → −2",
                   null, "Not scored for banks, NBFCs and insurers. Lease liabilities may or may not be included by the provider.");
        } else b.missing("debt/equity");

        if (f.profitMargin() != null) {
            if (f.profitMargin() < 0) {
                b.add(-2, 1, "Loss-making (net margin " + pct(f.profitMargin()) + ")",
                        Evidence.fact("Net margin", pct(f.profitMargin()), src, asOf))
                 .spec("Net income ÷ revenue", "<0 → −2 (loss-making); positive margins are context only",
                       null, "One year's margin; a loss can be cyclical or one-off — check the results filing.");
            } else {
                b.note("Net margin " + pct(f.profitMargin()) + " — not scored without same-industry peers, as margins differ by business model.",
                        Evidence.fact("Net margin", pct(f.profitMargin()), src, asOf));
            }
        }

        Double ni = f.impliedNetIncome();
        if (!f.financial() && f.operatingCashflow() != null && ni != null && ni > 0) {
            double conv = f.operatingCashflow() / ni;
            double s = conv >= 1.0 ? 1.5 : conv >= 0.8 ? 0.5 : conv >= 0.5 ? -0.5 : -1.5;
            b.add(s, 1, String.format(Locale.ROOT, "Operating cash flow is %.0f%% of reported profit%s", conv * 100,
                            s > 0 ? " — earnings are backed by cash" : " — profits are not converting to cash"),
                    Evidence.calc("Cash conversion (OCF ÷ net income)", String.format(Locale.ROOT, "%.2f", conv),
                            "Net income = net margin × revenue"))
             .spec("Operating cash flow ÷ net income (net income = net margin × revenue)",
                   "≥1.0 → +1.5 · ≥0.8 → +0.5 · ≥0.5 → −0.5 · <0.5 → −1.5",
                   null, "Working-capital swings make a single year noisy.",
                   in("Operating cash flow", String.format(Locale.ROOT, "₹%.0f Cr", f.operatingCashflow() / 1e7), src, asOf),
                   in("Implied net income", String.format(Locale.ROOT, "₹%.0f Cr", ni / 1e7), "Computed", asOf));
        } else if (!f.financial()) b.missing("earnings quality (operating cash flow vs profit)");

        if (!f.financial() && f.freeCashflow() != null) {
            double s = f.freeCashflow() > 0 ? 0.5 : -1;
            b.add(s, 0.75, f.freeCashflow() > 0 ? "Positive free cash flow" : "Negative free cash flow — growth or debt is being funded externally",
                    Evidence.fact("Free cash flow", String.format(Locale.ROOT, "₹%.0f Cr", f.freeCashflow() / 1e7), src, asOf))
             .spec("Operating cash flow − capital expenditure", ">0 → +0.5 · ≤0 → −1",
                   null, "Heavy investment phases make FCF negative for good reasons.");
        }

        if (f.financial()) {
            b.missing("asset quality (gross/net NPA) and capital adequacy — not in the connected data");
        } else {
            b.missing("ROCE (EBIT and capital employed are not stored)");
            b.missing("interest coverage");
        }
        b.missing("promoter holding and pledging (no shareholding-pattern source)");
        return b.build(f.financial() ? 1 : 2);
    }

    static Dimension growth(StockFundamentals f) {
        ScoreBuilder b = new ScoreBuilder(GROWTH);
        if (f == null) return Dimension.missing(GROWTH, "No fundamentals are available for this stock.");
        if (f.revenueGrowth() != null) {
            double g = f.revenueGrowth();
            double s = g >= 0.15 ? 2 : g >= 0.08 ? 1 : g >= 0 ? 0 : g >= -0.10 ? -1 : -2;
            b.add(s, 1, "Revenue growth " + pct(g) + " year on year (latest quarter)",
                    Evidence.fact("Revenue growth (YoY, quarterly)", pct(g), f.source(), String.valueOf(f.mostRecentQuarter())))
             .spec("Latest quarter revenue ÷ same quarter last year − 1", "≥15% → +2 · ≥8% → +1 · ≥0% → 0 · ≥−10% → −1 · <−10% → −2",
                   null, "One quarter; acquisitions and base effects distort it.");
        } else b.missing("revenue growth");
        if (f.earningsGrowth() != null) {
            double g = f.earningsGrowth();
            double s = g >= 0.20 ? 1.5 : g >= 0.08 ? 0.75 : g >= 0 ? 0 : g >= -0.15 ? -1 : -1.5;
            // One quarter's earnings growth is noisy (a low base doubles it), so it counts for less.
            b.add(s, 0.6, "Earnings growth " + pct(g) + " year on year (latest quarter — a single quarter is noisy)",
                    Evidence.fact("Earnings growth (YoY, quarterly)", pct(g), f.source(), String.valueOf(f.mostRecentQuarter())))
             .spec("Latest quarter net profit ÷ same quarter last year − 1", "≥20% → +1.5 · ≥8% → +0.75 · ≥0% → 0 · ≥−15% → −1 · <−15% → −1.5 (weight 0.6)",
                   null, "A low base or one-off gains can double it; weighted down for that reason.");
        } else b.missing("earnings growth");
        b.missing("multi-year revenue and profit CAGR (annual statements are not stored)");
        return b.build(1);
    }

    static Dimension valuation(StockFundamentals f, double riskFreePct) {
        ScoreBuilder b = new ScoreBuilder(VALUATION);
        if (f == null) return Dimension.missing(VALUATION, "No valuation inputs are available.");
        Double pe = f.computedPe();
        if (f.eps() != null && f.eps() <= 0) {
            b.add(-1, 1, "Loss-making — P/E is not meaningful, so the price rests on future earnings alone",
                    Evidence.fact("Trailing EPS", num(f.eps()), f.source(), null))
             .spec("Trailing twelve-month EPS", "EPS ≤ 0 → −1", null, "P/E is undefined for a loss-maker.");
        } else if (pe != null) {
            // A low P/E on its own is not evidence of value (it is often cheap for a reason), so
            // P/E can only count against a stock here, never for it.
            double ey = 100 / pe;
            double s = pe > 80 ? -2 : pe > 50 ? -1.5 : pe > 35 ? -0.75 : 0;
            b.add(s, 1, String.format(Locale.ROOT, "P/E %.1f (earnings yield %.1f%% vs %.1f%% risk-free)%s", pe, ey, riskFreePct,
                            s < 0 ? " — expensive unless growth is sustained" : " — not expensive on an absolute basis"),
                    Evidence.calc("P/E (price ÷ trailing EPS)", String.format(Locale.ROOT, "%.1f", pe), null))
             .spec("Last close ÷ trailing twelve-month EPS", ">80 → −2 · >50 → −1.5 · >35 → −0.75 · otherwise 0 (a low P/E never scores positive)",
                   null, "No historical P/E band or peer P/E is available, so 'cheap' cannot be judged — only 'expensive'.",
                   in("Trailing EPS", num(f.eps()), f.source(), null),
                   in("Risk-free rate (for earnings-yield context)", riskFreePct + "%", "Assumption", null));
        } else b.missing("P/E");

        if (pe != null && f.earningsGrowth() != null && f.earningsGrowth() > 0.02) {
            double peg = pe / (f.earningsGrowth() * 100);
            double s = peg <= 1 ? 1 : peg <= 2 ? 0 : -1;
            b.add(s, 0.5, String.format(Locale.ROOT, "PEG %.2f (on one quarter's growth — indicative only)", peg),
                    Evidence.calc("PEG", String.format(Locale.ROOT, "%.2f", peg), "P/E ÷ latest-quarter YoY earnings growth %"))
             .spec("P/E ÷ (earnings growth × 100)", "≤1 → +1 · ≤2 → 0 · >2 → −1 (weight 0.5)",
                   null, "Uses one quarter's growth, not a forecast; indicative only.");
        } else b.missing("PEG (needs positive earnings growth)");

        if (f.financial()) {
            if (f.pb() != null) {
                double pb = f.pb();
                boolean quality = f.roe() != null && f.roe() >= 0.12;
                double s = pb <= 1.5 && quality ? 1 : pb <= 3 ? 0 : pb <= 5 ? -0.75 : -1.5;
                b.add(s, 1, "P/B " + num(pb) + (quality ? " with ROE above 12%" : ""),
                        Evidence.fact("Price/book", num(pb), f.source(), null))
                 .spec("Price ÷ book value per share", "≤1.5 with ROE ≥12% → +1 · ≤3 → 0 · ≤5 → −0.75 · >5 → −1.5",
                       null, "Book value depends on provisioning; NPA data is not connected.");
            } else b.missing("P/B");
        } else {
            Double ev = f.evToEbitda();
            if (ev != null) {
                double s = ev <= 10 ? 1 : ev <= 20 ? 0 : ev <= 35 ? -1 : -2;
                b.add(s, 1, String.format(Locale.ROOT, "EV/EBITDA %.1f", ev),
                        Evidence.calc("EV/EBITDA", String.format(Locale.ROOT, "%.1f", ev), "(market cap + debt − cash) ÷ EBITDA"))
                 .spec("(Market cap + total debt − cash) ÷ EBITDA", "≤10 → +1 · ≤20 → 0 · ≤35 → −1 · >35 → −2",
                       null, "Not comparable across sectors with different capital intensity; peer EV/EBITDA is not available.",
                       in("Total debt", f.totalDebt() == null ? "—" : String.format(Locale.ROOT, "₹%.0f Cr", f.totalDebt() / 1e7), f.source(), null),
                       in("Cash", f.totalCash() == null ? "—" : String.format(Locale.ROOT, "₹%.0f Cr", f.totalCash() / 1e7), f.source(), null),
                       in("EBITDA", f.ebitda() == null ? "—" : String.format(Locale.ROOT, "₹%.0f Cr", f.ebitda() / 1e7), f.source(), null));
            } else b.missing("EV/EBITDA");
        }
        if (f.dividendYield() != null && f.dividendYield() > 0) {
            b.note("Dividend yield " + pct(f.dividendYield()), Evidence.fact("Dividend yield", pct(f.dividendYield()), f.source(), null));
        }
        b.missing("historical P/E band (historical EPS is not stored)");
        b.missing("peer multiples");
        return b.build(1);
    }

    public static Dimension technical(Technicals t) {
        ScoreBuilder b = new ScoreBuilder(TECHNICAL);
        if (t == null || t.bars() < 200 || t.sma200() == null) {
            return Dimension.missing(TECHNICAL, "Fewer than 200 daily bars — long-term trend cannot be measured.");
        }
        double c = t.close();
        boolean above = c > t.sma200();
        if (t.sma200Slope() != null) {
            boolean rising = t.sma200Slope() > 0;
            double s = above && rising ? 1.5 : !above && !rising ? -1.5 : 0;
            b.add(s, 1.2, String.format(Locale.ROOT, "Price %s its 200-day average (₹%.1f), which is %s",
                            above ? "above" : "below", t.sma200(), rising ? "rising" : "falling"),
                    Evidence.calc("200-DMA", String.format(Locale.ROOT, "₹%.2f", t.sma200()), "slope over 20 sessions " + pct(t.sma200Slope())))
             .spec("Mean of the last 200 daily closes; slope = change over 20 sessions", "Above and rising → +1.5 · below and falling → −1.5 · mixed → 0 (weight 1.2)",
                   null, "A lagging measure; it confirms a trend rather than predicting one.",
                   in("Last close", String.format(Locale.ROOT, "₹%.2f", c), "Yahoo Finance daily bars", String.valueOf(t.asOf())));
        }
        if (t.sma50() != null) {
            double s = t.sma50() > t.sma200() ? 0.75 : -0.75;
            b.add(s, 0.6, "50-day average " + (s > 0 ? "above" : "below") + " the 200-day",
                    Evidence.calc("50-DMA", String.format(Locale.ROOT, "₹%.2f", t.sma50()), null))
             .spec("Mean of the last 50 daily closes vs the 200-day mean", "50-DMA above 200-DMA → +0.75 · below → −0.75 (weight 0.6)",
                   null, "Crossovers whipsaw in sideways markets.");
        }
        if (t.relativeStrength12M() != null) {
            double rs = t.relativeStrength12M();
            double s = rs > 0.10 ? 1 : rs < -0.10 ? -1 : 0;
            b.add(s, 1, "12-month return " + pct(t.return12M()) + ", " + pct(rs) + " vs Nifty 50",
                    Evidence.calc("Relative strength vs Nifty 50 (12M)", pct(rs), null))
             .spec("Stock 12-month return − Nifty 50 12-month return (price index)", ">+10 pts → +1 · <−10 pts → −1 · otherwise 0",
                   null, "Past outperformance does not persist reliably; used as one input, not a signal on its own.",
                   in("Stock 12M return", pct(t.return12M()), "Computed from daily closes", String.valueOf(t.asOf())));
        } else b.missing("relative strength vs benchmark");
        if (t.rsi14() != null) {
            double r = t.rsi14();
            // Overbought makes a fresh entry worse; oversold is not, by itself, a reason to buy.
            double s = r > 75 ? -0.75 : 0;
            b.add(s, 0.5, String.format(Locale.ROOT, "RSI(14) %.0f%s", r,
                            r > 75 ? " — overbought, poor entry point" : r < 25 ? " — oversold (not a buy signal on its own)" : ""),
                    Evidence.calc("RSI(14)", String.format(Locale.ROOT, "%.0f", r), null))
             .spec("Wilder RSI over 14 daily closes: 100 − 100 ÷ (1 + average gain ÷ average loss)", ">75 → −0.75 (overbought) · otherwise 0; oversold is never a buy on its own (weight 0.5)",
                   null, "Can stay overbought for long periods in strong trends.");
        }
        if (t.macdHistPct() != null) {
            double s = t.macdHistPct() > 0 ? 0.5 : -0.5;
            b.add(s, 0.4, "MACD momentum " + (s > 0 ? "positive" : "negative"),
                    Evidence.calc("MACD histogram (% of price)", String.format(Locale.ROOT, "%.2f%%", t.macdHistPct()), null))
             .spec("(EMA12 − EMA26) − EMA9 of that difference, as % of price", ">0 → +0.5 · ≤0 → −0.5 (weight 0.4)",
                   null, "Short-term momentum; low weight by design.");
        }
        if (t.volumeRatio() != null) {
            if (t.breakout()) {
                b.add(1, 0.5, "Breakout above the prior 52-week high on " + num(t.volumeRatio()) + "× normal volume",
                        Evidence.calc("Volume ratio (20d ÷ prior 50d)", num(t.volumeRatio()), null))
                 .spec("Close above the prior 52-week high with 20-day average volume ÷ prior 50-day average volume", "Breakout on ≥1.5× volume → +1 (weight 0.5)",
                       null, "Many breakouts fail; it only adds to an otherwise positive case.");
            } else {
                b.note("Volume " + num(t.volumeRatio()) + "× its prior average", null);
            }
        } else b.missing("volume history");
        if (t.sma20() != null) {
            b.note(String.format(Locale.ROOT, "Price %s its 20-day average (₹%.1f)", c > t.sma20() ? "above" : "below", t.sma20()),
                    Evidence.calc("20-DMA", String.format(Locale.ROOT, "₹%.2f", t.sma20()), null));
        }
        if (t.sma100() != null) {
            b.note(String.format(Locale.ROOT, "Price %s its 100-day average (₹%.1f)", c > t.sma100() ? "above" : "below", t.sma100()),
                    Evidence.calc("100-DMA", String.format(Locale.ROOT, "₹%.2f", t.sma100()), null));
        }
        if (t.high52() != null && t.low52() != null) {
            b.note(String.format(Locale.ROOT, "52-week range ₹%.1f – ₹%.1f; the high is the nearest reference resistance, the low the reference support",
                            t.low52(), t.high52()),
                    Evidence.calc("52-week range", String.format(Locale.ROOT, "₹%.1f – ₹%.1f", t.low52(), t.high52()),
                            "Reference levels only — not a fitted support/resistance model"));
        }
        return b.build(2);
    }

    public static Dimension risk(Technicals t) {
        ScoreBuilder b = new ScoreBuilder(RISK);
        if (t == null) return Dimension.missing(RISK, "No price history to measure risk.");
        if (t.volatility1Y() != null) {
            double v = t.volatility1Y();
            double s = v <= 0.25 ? 1 : v <= 0.35 ? 0 : v <= 0.50 ? -1 : -2;
            b.add(s, 1, "1-year volatility " + pct(v), Evidence.calc("Annualised volatility (1Y)", pct(v), null))
             .spec("Sample standard deviation of daily returns over 1 year × √252", "≤25% → +1 · ≤35% → 0 · ≤50% → −1 · >50% → −2",
                   null, "Backward-looking; volatility clusters and can change quickly.");
        } else b.missing("1-year volatility");
        if (t.maxDrawdown3Y() != null) {
            double d = t.maxDrawdown3Y();
            double s = d <= 0.25 ? 1 : d <= 0.40 ? 0 : d <= 0.60 ? -1 : -2;
            b.add(s, 1, "Worst fall in 3 years " + pct(d), Evidence.calc("Max drawdown (3Y)", pct(d), null))
             .spec("Largest peak-to-trough fall of daily closes in the last 3 years", "≤25% → +1 · ≤40% → 0 · ≤60% → −1 · >60% → −2",
                   null, "The next fall can be larger than the worst one observed.");
        } else b.missing("3-year drawdown (less than 3 years of prices)");
        if (t.high52() != null && t.close() > 0) {
            b.note(String.format(Locale.ROOT, "%.0f%% below its 52-week high of ₹%.1f", (1 - t.close() / t.high52()) * 100, t.high52()), null);
        }
        return b.build(1);
    }
}
