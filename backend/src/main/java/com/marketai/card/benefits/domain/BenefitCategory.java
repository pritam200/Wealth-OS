package com.marketai.card.benefits.domain;

/** What kind of benefit a card carries. The extractor must choose one of these. */
public enum BenefitCategory {
    WELCOME, MILESTONE, REWARDS, LOUNGE, AIRPORT_PRIVILEGE, TRAVEL, INSURANCE, LIFESTYLE,
    DINING, FUEL, GOLF, PARTNER_OFFER, FEE_AND_RENEWAL, CHARGES;

    public static BenefitCategory parse(String s) {
        if (s == null) return null;
        String n = s.trim().toUpperCase(java.util.Locale.ROOT).replace(' ', '_').replace('-', '_').replace('&', '_');
        for (BenefitCategory c : values()) if (c.name().equals(n)) return c;
        return null;
    }

    /** Categories where a change to the wording alone can cost the user money. */
    public boolean sensitive() {
        return this == FEE_AND_RENEWAL || this == LOUNGE || this == MILESTONE || this == CHARGES || this == WELCOME;
    }
}
