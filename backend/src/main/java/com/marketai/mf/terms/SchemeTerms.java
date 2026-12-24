package com.marketai.mf.terms;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * A scheme's exit load and tax type as the user read them from its SID/KIM. A null exit load
 * means not entered; {@code exitLoadDays == 0} means the scheme has none.
 */
@Entity
@Table(name = "mf_scheme_terms",
    uniqueConstraints = @UniqueConstraint(name = "uq_mf_scheme_terms_user_scheme", columnNames = {"user_id", "scheme_code"}))
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class SchemeTerms {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "user_id", nullable = false)
    private Long userId;

    @Column(name = "scheme_code", nullable = false, length = 20)
    private String schemeCode;

    @Column(name = "exit_load_days")
    private Integer exitLoadDays;

    /** As a fraction: 0.01 is 1%. */
    @Column(name = "exit_load_rate", precision = 7, scale = 5)
    private BigDecimal exitLoadRate;

    /** EQUITY_ORIENTED | SPECIFIED | OTHER; null when not entered. */
    @Column(name = "tax_treatment", length = 20)
    private String taxTreatment;

    @Column(nullable = false, length = 300)
    private String source;

    @Column(name = "updated_at", nullable = false)
    private LocalDateTime updatedAt;
}
