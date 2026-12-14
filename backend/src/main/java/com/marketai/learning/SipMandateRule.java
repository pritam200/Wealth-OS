package com.marketai.learning;

import jakarta.persistence.*;
import lombok.*;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * Which scheme a standing bank mandate feeds, learned from the fund house's own SIP debit alerts: the same amount,
 * on the day of the bank debit or up to three days after, naming one scheme and plan. Keyed on the bank account's last
 * four digits, the masked mandate references the bank prints (OTM and UMRN tails) and the payee, never on a merchant
 * string, because a truncated narration ("HDFC Flexi Cap F") names no plan and says nothing about whose account paid.
 */
@Entity
@Table(name = "sip_mandate_rules",
       uniqueConstraints = @UniqueConstraint(name = "uk_sip_mandate_rule",
           columnNames = {"user_id", "bank_last4", "mandate_key", "payee_key", "amount"}),
       indexes = @Index(name = "idx_sip_mandate_rule_user", columnList = "user_id, status"))
@Getter @Setter @Builder @NoArgsConstructor @AllArgsConstructor
public class SipMandateRule {

    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "user_id", nullable = false)
    private Long userId;

    @Column(name = "bank_last4", nullable = false, length = 8)
    private String bankLast4;

    /** The masked mandate references the bank printed, as {@code otm|umrn}. */
    @Column(name = "mandate_key", nullable = false, length = 60)
    private String mandateKey;

    @Column(name = "payee_key", nullable = false, length = 60)
    private String payeeKey;

    @Column(nullable = false, precision = 18, scale = 2)
    private BigDecimal amount;

    @Column(name = "folio_tail", length = 20)
    private String folioTail;

    @Column(name = "scheme_code", length = 20)
    private String schemeCode;

    @Column(length = 20)
    private String isin;

    @Column(name = "scheme_name", nullable = false, length = 300)
    private String schemeName;

    /** Alert and debit pairs that agreed, one to one. */
    @Column(name = "evidence_count", nullable = false)
    private int evidenceCount;

    /** Which alerts (message ids and dates) matched which debits; the audit trail of why this rule exists. */
    @Column(name = "evidence_note", length = 1000)
    private String evidenceNote;

    @Column(name = "first_alert_date")
    private LocalDate firstAlertDate;

    @Column(name = "last_alert_date")
    private LocalDate lastAlertDate;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 10)
    private LearningStatus status;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;

    @Column(name = "updated_at", nullable = false)
    private LocalDateTime updatedAt;

    @Column(name = "revoked_at")
    private LocalDateTime revokedAt;

    public boolean applies() { return status == LearningStatus.ACTIVE; }
}
