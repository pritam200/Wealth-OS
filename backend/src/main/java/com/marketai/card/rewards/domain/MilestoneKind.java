package com.marketai.card.rewards.domain;

public enum MilestoneKind {
    /** Spend a threshold, receive a voucher or bonus points. */
    SPEND_REWARD,
    /** Spend a threshold, the next renewal fee is waived. */
    FEE_WAIVER,
    /** A spend condition that must be met soon after the card is issued. */
    WELCOME,
    /** Spend in one period to unlock a privilege (lounge, golf, movie offer) in the next. */
    ACCESS_GATE
}
