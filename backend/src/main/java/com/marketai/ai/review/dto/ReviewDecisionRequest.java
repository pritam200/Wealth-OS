package com.marketai.ai.review.dto;

import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * A human's decision on a queued email. For ACCEPT the corrected* fields are ignored; for
 * EDIT they replace what the model proposed before the record is booked.
 */
@Data
public class ReviewDecisionRequest {
    /** ACCEPT | EDIT | REJECT */
    private String decision;

    private String correctedType;      // an EmailIntelType name
    private BigDecimal correctedAmount;
    private LocalDate correctedDate;
    private String correctedCounterparty;
    private String correctedCategory;
    private String note;
    /** ACCEPT and REJECT are remembered for items of the same kind unless this is false. */
    private Boolean rememberForSimilar;
    /**
     * An EDIT is generalised to the same kind of email (merchant, sub-type, amount slot, date) unless this is false.
     * Merchant and sub-type apply after one edit; amounts and dates after two, or one with {@link #alwaysDoThis}.
     */
    private Boolean rememberCorrection;
    /** Treat this answer as a standing rule at once, even for amounts and dates. */
    private Boolean alwaysDoThis;
    /** On REJECT: this kind of email is never a transaction, so skip it from now on. */
    private Boolean notATransaction;
}
