package com.marketai.fundtax;

import java.time.LocalDate;
import java.util.Locale;

/**
 * How a mutual fund redemption is taxed, by the kind of fund and when the units were bought.
 *
 * <ul>
 *   <li><b>Equity-oriented</b> (at least 65% in domestic listed equity): long-term after 12 months,
 *       12.5% above the ₹1.25L yearly exemption; short-term at 20%.</li>
 *   <li><b>Specified mutual fund</b> (s.50AA): units bought on or after 1 April 2023 are always
 *       short-term and taxed at the slab rate, however long they are held. Until FY 2024-25 the test
 *       was "not more than 35% in domestic equity"; from FY 2025-26 it is "more than 65% in debt and
 *       money-market instruments" (or 65%+ in units of such funds). Under the old test gold and
 *       overseas funds were specified; under the new one they are not.</li>
 *   <li><b>Other</b> funds (and specified-fund units bought before April 2023): long-term after
 *       24 months (12 for exchange-listed units such as ETFs), 12.5% without indexation and with no
 *       exemption; short-term at the slab rate.</li>
 * </ul>
 *
 * <p>Only transfers on or after 23 July 2024 are modelled; earlier sales had other rates.
 */
public final class FundTaxRules {

    public enum Treatment { EQUITY_ORIENTED, SPECIFIED, OTHER, UNKNOWN }

    public record Classification(Treatment treatment, String basis) {}

    /**
     * The rate a gain is taxed at. The percentages live in {@code CapitalGainsRates}; this package
     * stays free of dependencies so every feature that prices a redemption can use it.
     */
    public enum Rate {
        /** 20% (s.111A / 196). */
        EQUITY_SHORT_TERM,
        /** 12.5% above the ₹1.25L yearly exemption (s.112A / 198). */
        EQUITY_LONG_TERM,
        /** 12.5% without indexation and with no exemption (s.112 / 197). */
        LONG_TERM_NO_EXEMPTION,
        /** The holder's income-tax slab. */
        SLAB
    }

    public record LotRule(boolean longTerm, Rate rate) {
        public boolean slab() { return rate == Rate.SLAB; }
    }

    static final LocalDate SPECIFIED_FROM = LocalDate.of(2023, 4, 1);
    static final LocalDate NEW_DEFINITION_FROM = LocalDate.of(2025, 4, 1);

    /**
     * @param amfiCategory AMFI's SEBI category, e.g. "Debt Scheme - Liquid Fund"
     * @param declared     a treatment the user entered from the scheme's own documents; wins over the category
     * @param soldOn       the sale date, which picks the definition of a specified fund
     */
    public static Classification classify(String amfiCategory, String declared, LocalDate soldOn) {
        Treatment d = parse(declared);
        if (d != null && d != Treatment.UNKNOWN) {
            return new Classification(d, "Tax type entered for this fund from its scheme documents.");
        }
        if (amfiCategory == null || amfiCategory.isBlank()) {
            return new Classification(Treatment.UNKNOWN, "The fund's AMFI category is not known, so its tax type cannot be told.");
        }
        String c = amfiCategory.toLowerCase(Locale.ROOT);
        boolean newTest = soldOn == null || !soldOn.isBefore(NEW_DEFINITION_FROM);
        String cat = "AMFI category \"" + amfiCategory.trim() + "\"";

        if (c.startsWith("equity scheme") || c.contains("arbitrage") || c.contains("aggressive hybrid")) {
            return new Classification(Treatment.EQUITY_ORIENTED, cat + " invests at least 65% in equity.");
        }
        if (c.startsWith("debt scheme") || c.contains("conservative hybrid")) {
            return new Classification(Treatment.SPECIFIED, cat + " is mainly debt, so it is a specified mutual fund.");
        }
        if (c.contains("gold") || c.contains("fof overseas")) {
            return newTest
                ? new Classification(Treatment.OTHER, cat + ": not equity-oriented, and not mainly debt, so not a specified fund from FY 2025-26.")
                : new Classification(Treatment.SPECIFIED, cat + ": at most 35% in domestic equity, so a specified fund before FY 2025-26.");
        }
        return new Classification(Treatment.UNKNOWN, cat + " can hold equity or debt in varying shares; "
            + "enter the fund's tax type from its scheme documents.");
    }

    /** ETFs are exchange-listed, so their long-term period is 12 months rather than 24. */
    public static boolean listed(String amfiCategory) {
        return amfiCategory != null && amfiCategory.toUpperCase(Locale.ROOT).contains("ETF");
    }

    /** The rule for one lot; null for {@link Treatment#UNKNOWN} or a missing date. */
    public static LotRule lotRule(Treatment t, boolean listed, LocalDate acquiredOn, LocalDate soldOn) {
        if (t == null || t == Treatment.UNKNOWN || acquiredOn == null || soldOn == null) return null;
        switch (t) {
            case EQUITY_ORIENTED -> {
                boolean lt = soldOn.isAfter(acquiredOn.plusMonths(12));
                return new LotRule(lt, lt ? Rate.EQUITY_LONG_TERM : Rate.EQUITY_SHORT_TERM);
            }
            case SPECIFIED -> {
                if (!acquiredOn.isBefore(SPECIFIED_FROM)) return new LotRule(false, Rate.SLAB);
                return other(listed, acquiredOn, soldOn);
            }
            default -> { return other(listed, acquiredOn, soldOn); }
        }
    }

    private static LotRule other(boolean listed, LocalDate acquiredOn, LocalDate soldOn) {
        boolean lt = soldOn.isAfter(acquiredOn.plusMonths(listed ? 12 : 24));
        return lt ? new LotRule(true, Rate.LONG_TERM_NO_EXEMPTION) : new LotRule(false, Rate.SLAB);
    }

    public static Treatment parse(String s) {
        if (s == null || s.isBlank()) return null;
        try { return Treatment.valueOf(s.trim().toUpperCase(Locale.ROOT)); }
        catch (IllegalArgumentException e) { return null; }
    }

    private FundTaxRules() {}
}
