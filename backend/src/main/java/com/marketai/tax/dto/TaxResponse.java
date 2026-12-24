package com.marketai.tax.dto;

import lombok.*;
import java.math.BigDecimal;
import java.util.List;

@Data @Builder @NoArgsConstructor @AllArgsConstructor
public class TaxResponse {
    private String fyLabel;              // e.g. FY 2026-27
    private BigDecimal capitalGains;     // realised (from recorded sales), after set-off
    private BigDecimal shortTermGains;   // after set-off, all funds and shares of known tax type
    private BigDecimal longTermGains;    // after set-off, before the yearly exemption
    /** Short-term gains of specified and other non-equity funds, taxed at the slab. */
    private BigDecimal slabTaxedGains;
    /** Long-term gains of non-equity funds: 12.5% with no ₹1.25L exemption. */
    private BigDecimal longTermGainsWithoutExemption;
    /** Gains of funds whose tax type is not known; priced both ways, widening the range. */
    private BigDecimal unknownTreatmentGains;
    private BigDecimal dividendIncome;
    private BigDecimal interestIncome;
    private BigDecimal salaryIncome;
    private BigDecimal totalTaxableInvestmentIncome; // dividends + interest + capital gains
    private BigDecimal estimatedTaxLow;
    private BigDecimal estimatedTaxHigh;
    /** TDS recorded on dividends and interest this year; already paid, so it comes off what is still due. */
    private BigDecimal tdsDeducted;
    /** Tax on realised capital gains including surcharge and cess; exact given the lots. */
    private BigDecimal capitalGainsTax;
    private String taxRegime;            // NEW | OLD
    private BigDecimal totalIncomeUsed;  // for the surcharge band
    private String totalIncomeBasis;     // ENTERED | RECORDED (income recorded in the app only)
    /** Slab rate range applied to slab-taxed income: 10%–30%, or 30% when other income alone is in the top slab. */
    private BigDecimal slabRateLow;
    private BigDecimal slabRateHigh;
    private BigDecimal surchargeRate;    // on slab tax
    private BigDecimal specialIncomeSurchargeRate; // on dividends and capital gains, capped at 15%
    private List<String> notes;
}
