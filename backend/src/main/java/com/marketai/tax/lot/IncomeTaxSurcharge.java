package com.marketai.tax.lot;

import java.math.BigDecimal;

/**
 * Surcharge on income tax for a resident individual, FY 2025-26 onwards.
 *
 * <p>Bands on total income: above ₹50 lakh 10%, above ₹1 crore 15%, above ₹2 crore 25%, above
 * ₹5 crore 37% in the old regime (the new regime stops at 25%). The 25% and 37% bands are judged on
 * income <b>excluding</b> dividends and capital gains taxed under 111A/112/112A (196/197/198 in the
 * Income-tax Act 2025), and the surcharge on the tax on those incomes is capped at 15%.
 *
 * <p>Marginal relief (surcharge limited to the income above a band's threshold) is not computed,
 * so just above a threshold the figure here can overstate the surcharge.
 */
public final class IncomeTaxSurcharge {

    public enum Regime { NEW, OLD }

    /**
     * @param general       rate on tax at slab rates (salary, interest)
     * @param specialIncome rate on tax on dividends and listed-equity capital gains (never above 15%)
     */
    public record Rates(BigDecimal general, BigDecimal specialIncome) {
        public static final Rates NONE = new Rates(BigDecimal.ZERO, BigDecimal.ZERO);
    }

    static final BigDecimal FIFTY_LAKH = new BigDecimal("5000000");
    static final BigDecimal ONE_CRORE = new BigDecimal("10000000");
    static final BigDecimal TWO_CRORE = new BigDecimal("20000000");
    static final BigDecimal FIVE_CRORE = new BigDecimal("50000000");

    private static final BigDecimal TEN = new BigDecimal("0.10");
    private static final BigDecimal FIFTEEN = new BigDecimal("0.15");
    private static final BigDecimal TWENTY_FIVE = new BigDecimal("0.25");
    private static final BigDecimal THIRTY_SEVEN = new BigDecimal("0.37");

    /**
     * @param totalIncome          total income including dividends and capital gains
     * @param incomeExclSpecial    total income less dividends and 111A/112/112A gains
     */
    public static Rates rates(BigDecimal totalIncome, BigDecimal incomeExclSpecial, Regime regime) {
        if (totalIncome == null || totalIncome.compareTo(FIFTY_LAKH) <= 0) return Rates.NONE;
        if (totalIncome.compareTo(ONE_CRORE) <= 0) return new Rates(TEN, TEN);
        if (totalIncome.compareTo(TWO_CRORE) <= 0) return new Rates(FIFTEEN, FIFTEEN);
        BigDecimal excl = incomeExclSpecial == null ? totalIncome : incomeExclSpecial;
        BigDecimal general;
        if (excl.compareTo(FIVE_CRORE) > 0) general = regime == Regime.OLD ? THIRTY_SEVEN : TWENTY_FIVE;
        else if (excl.compareTo(TWO_CRORE) > 0) general = TWENTY_FIVE;
        else general = FIFTEEN;
        return new Rates(general, FIFTEEN);
    }

    /** Income above which every further rupee is taxed at 30% under that regime. */
    public static BigDecimal topSlabThreshold(Regime regime, int fyStartYear) {
        if (regime == Regime.OLD) return new BigDecimal("1000000");
        return fyStartYear >= 2025 ? new BigDecimal("2400000") : new BigDecimal("1500000");
    }

    private IncomeTaxSurcharge() {}
}
