package com.marketai.scheduled.entity;

import jakarta.persistence.*;
import lombok.*;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * Persisted recurring SIP/investment schedule with explicit cadence and {@link #nextInstallmentDate}.
 */
@Entity
@Table(name = "sip_schedules", indexes = {
    @Index(name = "idx_sip_sched_user", columnList = "user_id"),
    @Index(name = "idx_sip_sched_ri", columnList = "recurring_investment_id")
})
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class SipSchedule {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "user_id", nullable = false)
    private Long userId;

    @Column(name = "recurring_investment_id")
    private Long recurringInvestmentId;

    @Column(name = "mandate_id")
    private Long mandateId;

    @Column(length = 50)
    private String symbol;

    @Column(nullable = false, length = 200)
    private String label;

    @Column(length = 60)
    private String folio;

    @Enumerated(EnumType.STRING)
    @Builder.Default
    @Column(nullable = false, length = 16)
    private RecurringInvestment.Frequency frequency = RecurringInvestment.Frequency.MONTHLY;

    @Column(name = "due_day")
    private Integer dueDay;

    @Column(nullable = false, precision = 15, scale = 2)
    private BigDecimal amount;

    @Column(name = "start_date", nullable = false)
    private LocalDate startDate;

    @Column(name = "end_date")
    private LocalDate endDate;

    @Column(name = "next_installment_date")
    private LocalDate nextInstallmentDate;

    @Builder.Default
    @Column(nullable = false, length = 16)
    private String status = "ACTIVE";

    @Builder.Default
    @Column(name = "created_at", nullable = false, updatable = false)
    private LocalDateTime createdAt = LocalDateTime.now();

    @Column(name = "updated_at")
    private LocalDateTime updatedAt;
}
