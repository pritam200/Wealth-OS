package com.marketai.card.rewards.domain;

/** The way a balance of points is turned into value. */
public enum RedemptionType {
    STATEMENT_CREDIT(Liquidity.CASH),
    CASH_CREDIT(Liquidity.CASH),
    PAY_WITH_POINTS(Liquidity.CASH),
    VOUCHER(Liquidity.FLEXIBLE),
    CATALOGUE(Liquidity.FLEXIBLE),
    TRAVEL_PORTAL(Liquidity.TRAVEL),
    TRANSFER_AIRLINE(Liquidity.TRAVEL),
    TRANSFER_HOTEL(Liquidity.TRAVEL);

    /**
     * How freely the value can be used. CASH reduces money you already owe; FLEXIBLE needs you to buy
     * something you would plausibly buy anyway; TRAVEL only pays off if you actually book the trip.
     */
    public enum Liquidity { CASH, FLEXIBLE, TRAVEL }

    private final Liquidity liquidity;

    RedemptionType(Liquidity liquidity) { this.liquidity = liquidity; }

    public Liquidity liquidity() { return liquidity; }

    public boolean isTransfer() { return this == TRANSFER_AIRLINE || this == TRANSFER_HOTEL; }
}
