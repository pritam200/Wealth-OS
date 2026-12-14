package com.marketai.charges.domain;

/**
 * What a bank or institution charge is for. {@code annual} categories recur once a year;
 * {@code oncePerPeriod} categories are charged at most once in a billing period, so two on the
 * same day are a candidate dispute (an ATM or transfer charge, by contrast, can legitimately repeat).
 * {@code avoidableTip} is set only where there is a concrete way to avoid the charge.
 */
public enum ChargeCategory {
    ACCOUNT_MAINTENANCE("Account maintenance", false, true, null),
    MIN_BALANCE_PENALTY("Minimum balance penalty", false, true,
        "Keeping the account's required average balance, or moving to a zero-balance account, avoids this penalty."),
    DEBIT_CARD_ANNUAL_FEE("Debit card annual fee", true, true, null),
    CREDIT_CARD_ANNUAL_FEE("Credit card annual fee", true, true, null),
    CREDIT_CARD_JOINING_FEE("Credit card joining fee", false, true, null),
    INTEREST_CHARGES("Interest charges", false, false,
        "Interest is charged when the full bill is not paid by the due date; paying the total due on time avoids it."),
    LATE_PAYMENT_FEE("Late payment fee", false, true,
        "A late fee is charged when the minimum due is not paid by the due date; paying on time (or setting auto-pay) avoids it."),
    FOREIGN_CURRENCY_MARKUP("Foreign currency markup", false, false,
        "A card with zero or lower forex markup avoids most of this cost on international spends."),
    ATM_WITHDRAWAL_CHARGE("ATM withdrawal charge", false, false,
        "Charged beyond the free ATM transactions; using your own bank's ATMs or UPI within the free limit avoids it."),
    CASH_WITHDRAWAL_FEE("Cash withdrawal fee", false, false,
        "Cash advances and counter withdrawals carry a fee; paying by UPI or card avoids it."),
    FUND_TRANSFER_CHARGE("IMPS / NEFT / RTGS charge", false, false,
        "UPI transfers are free and can replace most IMPS/NEFT transfers."),
    UPI_CHARGE("UPI charge", false, false, null),
    SMS_ALERT_CHARGE("SMS alert charge", false, true,
        "App notifications and email alerts are free; the paid SMS alert can usually be switched off."),
    CHEQUE_RETURN("Cheque return charge", false, false,
        "Charged when a cheque bounces; keeping enough balance before the cheque is presented avoids it."),
    NACH_ECS_RETURN("NACH / ECS return charge", false, false,
        "Charged when an auto-debit fails; keeping enough balance before the debit date avoids it."),
    GST_ON_CHARGES("GST on charges", false, false, null),
    PROCESSING_FEE("Processing fee", false, false, null),
    LOAN_CHARGE("Loan-related charge", false, false, null),
    DEMAT_AMC("Demat AMC", true, true, null),
    BROKERAGE_STATUTORY("Brokerage and statutory charges", false, false, null),
    OTHER_BANK_DEDUCTION("Other bank deduction", false, false, null);

    private final String label;
    private final boolean annual;
    private final boolean oncePerPeriod;
    private final String avoidableTip;

    ChargeCategory(String label, boolean annual, boolean oncePerPeriod, String avoidableTip) {
        this.label = label;
        this.annual = annual;
        this.oncePerPeriod = oncePerPeriod;
        this.avoidableTip = avoidableTip;
    }

    public String label() { return label; }
    public boolean annual() { return annual; }
    public boolean oncePerPeriod() { return oncePerPeriod; }
    public String avoidableTip() { return avoidableTip; }

    /** Amounts that scale with spend, balance or trade size, so a changing amount is not a fee increase. */
    public boolean variable() {
        return this == INTEREST_CHARGES || this == FOREIGN_CURRENCY_MARKUP || this == BROKERAGE_STATUTORY
            || this == LOAN_CHARGE || this == GST_ON_CHARGES || this == OTHER_BANK_DEDUCTION;
    }

    /** Charges the user cannot reasonably avoid and that are part of normal investing. */
    public boolean alwaysExpected() { return this == BROKERAGE_STATUTORY; }
}
