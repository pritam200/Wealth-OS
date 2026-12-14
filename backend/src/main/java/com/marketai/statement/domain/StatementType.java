package com.marketai.statement.domain;

/** What kind of financial document a statement is. OTHER is the honest answer when it cannot be told. */
public enum StatementType {
    BANK("Bank statement"),
    CREDIT_CARD("Credit-card statement"),
    MF_CAS("Mutual-fund CAS"),
    BROKER("Broker statement"),
    DEMAT("Demat statement"),
    LOAN("Loan statement"),
    FD("FD statement"),
    OTHER("Other");

    private final String label;

    StatementType(String label) { this.label = label; }

    public String label() { return label; }
}
