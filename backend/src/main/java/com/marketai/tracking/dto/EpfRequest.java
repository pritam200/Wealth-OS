package com.marketai.tracking.dto;

import jakarta.validation.constraints.PositiveOrZero;
import lombok.Data;
import java.math.BigDecimal;
import java.time.LocalDate;

@Data
public class EpfRequest {
    private String employer;
    @PositiveOrZero
    private BigDecimal currentBalance;
    @PositiveOrZero
    private BigDecimal monthlyContribution;
    @PositiveOrZero
    private BigDecimal rate;
    private LocalDate asOfDate;
}
