package com.marketai.portfolio.dto;

import jakarta.validation.constraints.*;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDate;

@Data
public class AddHoldingRequest {

    @NotBlank
    private String symbol;

    @NotBlank
    private String name;

    @NotNull
    @Positive
    private BigDecimal quantity;

    @NotNull
    @Positive
    private BigDecimal price;

    @NotNull
    private LocalDate transactionDate;

    @PositiveOrZero
    private BigDecimal charges = BigDecimal.ZERO;

    @PositiveOrZero
    private BigDecimal stampDuty;

    private LocalDate settlementDate;

    private String notes;

    private String broker;  // provider/AMC for MF, broker for stocks
    private String folio;   // MF folio number

    private String isin;      // MF scheme or listed equity ISIN
    private String dpId;      // demat Depository Participant id (equity)
    private String clientId;  // broker client id (equity)

    /** Set by the importer only; never read from a request body. */
    @com.fasterxml.jackson.annotation.JsonIgnore
    private com.marketai.common.ledger.Provenance provenance;
}
