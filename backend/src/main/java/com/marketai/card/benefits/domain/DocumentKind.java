package com.marketai.card.benefits.domain;

/**
 * What a source is. {@link #authority()} orders them when they disagree: the Most Important Terms
 * and Conditions and the bank's "important updates" notice outrank terms PDFs, which outrank the
 * marketing product page.
 */
public enum DocumentKind {
    IMPORTANT_UPDATES(1), MITC(1), TERMS(2), PRODUCT_PAGE(3), OTHER(3);

    private final int authority;

    DocumentKind(int authority) { this.authority = authority; }

    /** Lower is more authoritative. */
    public int authority() { return authority; }
}
