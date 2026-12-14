package com.marketai.scheduled.entity;

import jakarta.persistence.*;
import lombok.*;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * One scheduled SIP due-date occurrence, tracked independently from the schedule rule so
 * executed, failed, missed, and upcoming instalments can be queried and audited directly.
 */
@Entity
@Table(name = "sip_installments", indexes = {
    @Index(name = "idx_sip_inst_user", columnList = "user_id"),
    @Index(name = "idx_sip_inst_sched", columnList = "schedule_id")
})
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class SipInstallment {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "user_id", nullable = false)
    private Long userId;

    @Column(name = "schedule_id", nullable = false)
    private Long scheduleId;

    @Column(name = "due_date", nullable = false)
    private LocalDate dueDate;

    @Column(name = "expected_amount", nullable = false, precision = 15, scale = 2)
    private BigDecimal expectedAmount;

    @Column(name = "actual_amount", precision = 15, scale = 2)
    private BigDecimal actualAmount;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private Status status;

    @Column(name = "matched_transaction_id")
    private Long matchedTransactionId;

    @Column(name = "executed_date")
    private LocalDate executedDate;

    @Column(length = 250)
    private String note;

    @Builder.Default
    @Column(name = "created_at", nullable = false, updatable = false)
    private LocalDateTime createdAt = LocalDateTime.now();

    @Column(name = "updated_at")
    private LocalDateTime updatedAt;

    public enum Status {
        UPCOMING, EXECUTED, PARTIAL, FAILED, MISSED, PAUSED
    }
}
