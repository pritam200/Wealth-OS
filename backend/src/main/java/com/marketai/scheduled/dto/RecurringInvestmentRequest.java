package com.marketai.scheduled.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Positive;
import lombok.Data;
import java.math.BigDecimal;
import java.time.LocalDate;

@Data
public class RecurringInvestmentRequest {
    private String type; // SIP | PPF | NPS | STOCK_SIP | ETF_SIP | BROKER_RECURRING
    private String frequency; // MONTHLY | WEEKLY | QUARTERLY
    @NotBlank
    private String label;
    private String linkedSymbol;
    private Long sourceAccountId;
    private String mandateRef;
    @Positive
    private BigDecimal amount;
    private LocalDate startDate;
    @Positive
    private Integer tenureMonths;
    private String status;
}
