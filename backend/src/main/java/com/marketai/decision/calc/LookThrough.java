package com.marketai.decision.calc;

import com.marketai.decision.model.Concentration;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Single-stock and sector exposure counting what the user holds through mutual funds, from each
 * fund's disclosed portfolio. A fund whose disclosure is missing or older than
 * {@value #MAX_DISCLOSURE_AGE_DAYS} days is left out (its underlying stocks are not counted) and
 * the result says so; nothing is estimated.
 */
public final class LookThrough {

    public static final int MAX_DISCLOSURE_AGE_DAYS = 45;

    private LookThrough() {}

    /** One holding in a fund's disclosed portfolio. */
    public record Line(String isin, String name, String industry, double pctToNav) {}

    /** A held fund: its current value and its latest disclosure (null date and empty lines when none). */
    public record Fund(String schemeCode, String name, double value, LocalDate asOf, List<Line> lines) {}

    /**
     * AMFI industry names mapped to the sector names the direct-stock book uses. Checked in
     * order; the first keyword found in the industry wins.
     */
    static final List<Map.Entry<String, String>> INDUSTRY_TO_SECTOR = List.of(
            Map.entry("bank", "Financial Services"), Map.entry("insurance", "Financial Services"),
            Map.entry("financ", "Financial Services"), Map.entry("capital market", "Financial Services"),
            Map.entry("software", "Technology"), Map.entry("it -", "Technology"), Map.entry("it services", "Technology"),
            Map.entry("information technology", "Technology"), Map.entry("hardware", "Technology"),
            Map.entry("pharma", "Healthcare"), Map.entry("healthcare", "Healthcare"), Map.entry("hospital", "Healthcare"),
            Map.entry("biotech", "Healthcare"),
            Map.entry("telecom", "Communication Services"), Map.entry("media", "Communication Services"),
            Map.entry("entertainment", "Communication Services"),
            Map.entry("realty", "Real Estate"), Map.entry("real estate", "Real Estate"),
            Map.entry("petroleum", "Energy"), Map.entry("oil", "Energy"), Map.entry("consumable fuel", "Energy"),
            Map.entry("coal", "Energy"),
            Map.entry("gas", "Utilities"), Map.entry("power", "Utilities"), Map.entry("utilit", "Utilities"),
            Map.entry("energy", "Energy"),
            Map.entry("fmcg", "Consumer Defensive"), Map.entry("food", "Consumer Defensive"),
            Map.entry("beverage", "Consumer Defensive"), Map.entry("personal product", "Consumer Defensive"),
            Map.entry("household", "Consumer Defensive"), Map.entry("tobacco", "Consumer Defensive"),
            Map.entry("agricultural food", "Consumer Defensive"),
            Map.entry("commercial & construction vehicle", "Industrials"), Map.entry("construction", "Industrials"),
            Map.entry("capital goods", "Industrials"), Map.entry("electrical equipment", "Industrials"),
            Map.entry("industrial", "Industrials"), Map.entry("aerospace", "Industrials"), Map.entry("defence", "Industrials"),
            Map.entry("transport", "Industrials"), Map.entry("logistic", "Industrials"), Map.entry("engineering", "Industrials"),
            Map.entry("automobile", "Consumer Cyclical"), Map.entry("auto component", "Consumer Cyclical"),
            Map.entry("consumer durable", "Consumer Cyclical"), Map.entry("retail", "Consumer Cyclical"),
            Map.entry("textile", "Consumer Cyclical"), Map.entry("leisure", "Consumer Cyclical"),
            Map.entry("hotel", "Consumer Cyclical"),
            Map.entry("cement", "Basic Materials"), Map.entry("chemical", "Basic Materials"),
            Map.entry("ferrous", "Basic Materials"), Map.entry("metal", "Basic Materials"), Map.entry("steel", "Basic Materials"),
            Map.entry("mining", "Basic Materials"), Map.entry("mineral", "Basic Materials"),
            Map.entry("fertili", "Basic Materials"), Map.entry("paper", "Basic Materials"));

    public static String sectorOf(String industry) {
        if (industry == null) return null;
        String s = industry.toLowerCase(Locale.ROOT);
        for (Map.Entry<String, String> e : INDUSTRY_TO_SECTOR) if (s.contains(e.getKey())) return e.getValue();
        return null;
    }

    /** Indian equity shares: ISIN IN E xxxx 01 xx x. Debt, money-market and fund units are not stocks. */
    static boolean equity(String isin) {
        return isin != null && isin.length() == 12 && isin.startsWith("INE") && isin.startsWith("01", 7);
    }

    /** Lower-case, punctuation and "limited"/"ltd" removed — for an exact name match, not a fuzzy one. */
    static String normName(String n) {
        if (n == null) return null;
        String s = n.toLowerCase(Locale.ROOT).replace("&", " and ").replaceAll("[^a-z0-9 ]", " ")
                .replaceAll("\\b(limited|ltd)\\b", " ").replaceAll("\\s+", " ").trim();
        return s.isEmpty() ? null : s;
    }

    /**
     * @param stockIsin          the stock's ISIN, or null when unknown
     * @param stockName          its company name, used for an exact normalised match only when the ISIN is unknown
     * @param sector             its sector in the direct book's naming, or null
     * @param directValue        value held directly (0 when not held)
     * @param directSectorValues direct stock value by sector, for stocks whose sector is known
     * @param totalAssets        total assets; null or ≤ 0 leaves every percentage null
     */
    public static Concentration compute(String stockIsin, String stockName, String sector, double directValue,
                                        Map<String, Double> directSectorValues, Double totalAssets, List<Fund> funds,
                                        LocalDate today) {
        if (totalAssets == null || totalAssets <= 0) return null;
        double knownDirect = directSectorValues.values().stream().mapToDouble(Double::doubleValue).sum();
        double directSector = sector == null ? 0 : directSectorValues.entrySet().stream()
                .filter(e -> e.getKey().equalsIgnoreCase(sector)).mapToDouble(Map.Entry::getValue).sum();
        Double directPct = directValue / totalAssets * 100;
        Double directSectorPct = sector == null || knownDirect <= 0 ? null : directSector / knownDirect * 100;

        if (funds.isEmpty()) {
            return new Concentration(Concentration.DIRECT_ONLY, round(directPct), round(directPct), null,
                    round(directSectorPct), round(directSectorPct), sector, null, List.of(), List.of());
        }

        List<Concentration.Disclosure> disclosures = new ArrayList<>();
        List<String> warnings = new ArrayList<>();
        List<Fund> used = new ArrayList<>();
        for (Fund f : funds) {
            String label = (f.name() == null ? "A fund" : f.name()) + (f.schemeCode() == null ? "" : " (" + f.schemeCode() + ")");
            Double share = round(f.value() / totalAssets * 100);
            if (f.schemeCode() == null || f.asOf() == null || f.lines().isEmpty()) {
                disclosures.add(new Concentration.Disclosure(f.schemeCode(), f.name(), null, "MISSING", share));
                warnings.add(Concentration.WARNING_CODE + ": " + label + (f.schemeCode() == null ? " could not be matched to an AMFI scheme"
                        : " has no portfolio disclosure imported") + ", so its underlying stocks are not counted (direct-only for this fund).");
                continue;
            }
            long age = ChronoUnit.DAYS.between(f.asOf(), today);
            if (age > MAX_DISCLOSURE_AGE_DAYS) {
                disclosures.add(new Concentration.Disclosure(f.schemeCode(), f.name(), f.asOf().toString(), "STALE", share));
                warnings.add(String.format(Locale.ROOT, "%s: %s's latest disclosure is dated %s, %d days old (limit %d), so its underlying stocks are not counted (direct-only for this fund).",
                        Concentration.WARNING_CODE, label, f.asOf(), age, MAX_DISCLOSURE_AGE_DAYS));
                continue;
            }
            disclosures.add(new Concentration.Disclosure(f.schemeCode(), f.name(), f.asOf().toString(), "USED", share));
            used.add(f);
        }

        String wanted = normName(stockName);
        String matchedBy = stockIsin != null ? "ISIN" : null;
        double via = 0;
        Map<String, Double> lookSector = new LinkedHashMap<>();
        double classified = 0, unclassified = 0;
        for (Fund f : used) {
            for (Line l : f.lines()) {
                double v = f.value() * l.pctToNav() / 100;
                if (stockIsin != null ? stockIsin.equalsIgnoreCase(l.isin())
                        : wanted != null && wanted.equals(normName(l.name()))) {
                    via += v;
                    if (stockIsin == null) matchedBy = "NAME";
                }
                if (!equity(l.isin())) continue;
                String s = sectorOf(l.industry());
                if (s == null) {
                    unclassified += v;
                } else {
                    lookSector.merge(s, v, Double::sum);
                    classified += v;
                }
            }
        }
        boolean stockKnown = matchedBy != null;
        if (!used.isEmpty() && !stockKnown) {
            warnings.add(Concentration.WARNING_CODE + ": this stock's ISIN is not on record and its name matched no disclosed holding exactly, "
                    + "so holdings of it through funds are not counted toward the single-stock cap.");
        }
        if (unclassified > 0 && classified + unclassified > 0) {
            warnings.add(String.format(Locale.ROOT, "%s: %.1f%% of the funds' stock holdings are in industries not mapped to a sector and are left out of the sector cap.",
                    Concentration.WARNING_CODE, unclassified / (classified + unclassified) * 100));
        }

        Double viaPct = used.isEmpty() || !stockKnown ? null : via / totalAssets * 100;
        Double single = viaPct == null ? directPct : directPct + viaPct;
        double denom = knownDirect + classified;
        Double sectorPct = sector == null || denom <= 0 ? null
                : (directSector + lookSector.getOrDefault(sector, 0.0)) / denom * 100;
        if (used.isEmpty()) sectorPct = directSectorPct;

        String basis = used.isEmpty() ? Concentration.DIRECT_ONLY_FALLBACK
                : used.size() == funds.size() && stockKnown && unclassified == 0 ? Concentration.LOOK_THROUGH
                : Concentration.LOOK_THROUGH_PARTIAL;
        return new Concentration(basis, round(single), round(directPct), round(viaPct), round(sectorPct), round(directSectorPct),
                sector, used.isEmpty() ? null : matchedBy, disclosures, warnings);
    }

    private static Double round(Double v) {
        return v == null ? null : Math.round(v * 100) / 100.0;
    }
}
