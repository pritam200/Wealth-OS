package com.marketai.decision.model;

public enum DataGrade {
    /** Every critical input is present, current and cross-checked against an independent source. */
    VERIFIED,
    /** Inputs are present and current, but at least one could not be cross-checked or is incomplete. */
    PARTIALLY_VERIFIED,
    /** A critical input is missing, stale or failed validation — no decision is given. */
    INSUFFICIENT
}
