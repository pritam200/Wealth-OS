package com.marketai.scheduled.dto;

import lombok.Builder;
import lombok.Data;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

@Data @Builder
public class RecurringInvestmentResponse {
    private Long id;
    private String type;
    private String frequency;
    private String label;
    private String linkedSymbol;
    private Long sourceAccountId;
    private String mandateRef;
    private BigDecimal amount;
    private LocalDate startDate;
    private LocalDate nextInstallmentDate;
    private Integer tenureMonths;
    private String status;
    private List<InstallmentStatus> installments; // recent history + near-future, upcoming/completed/missed
    private int completedCount;
    private int missedCount;
    private int partialCount;
    private int failedCount;
    private int pausedCount;
    private List<AmountChange> amountHistory; // amount/status changes over time, oldest first
}
