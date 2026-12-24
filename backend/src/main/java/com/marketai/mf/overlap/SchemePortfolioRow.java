package com.marketai.mf.overlap;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

/** One security in a scheme's disclosed monthly portfolio. */
@Entity
@Table(name = "mf_scheme_portfolio")
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class SchemePortfolioRow {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "scheme_code", nullable = false, length = 20)
    private String schemeCode;

    @Column(name = "as_of", nullable = false)
    private LocalDate asOf;

    @Column(nullable = false, length = 12)
    private String isin;

    @Column(name = "instrument_name", length = 300)
    private String instrumentName;

    @Column(length = 200)
    private String industry;

    @Column(precision = 24, scale = 4)
    private BigDecimal quantity;

    @Column(name = "pct_to_nav", nullable = false, precision = 9, scale = 4)
    private BigDecimal pctToNav;

    @Column(nullable = false, length = 300)
    private String source;

    @Column(name = "imported_at", nullable = false)
    private LocalDateTime importedAt;

    public SchemeHolding toHolding() {
        return new SchemeHolding(isin, instrumentName, industry, quantity, pctToNav);
    }
}
