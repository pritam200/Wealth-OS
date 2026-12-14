package com.marketai.mf.profile;

import jakarta.persistence.*;
import lombok.*;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * Facts about a scheme that NAV history cannot give: its total expense ratio and the index it is
 * judged against. Set by an administrator from the fund's factsheet, with the source and date
 * written down, so a figure is never shown without saying where it came from.
 */
@Entity
@Table(name = "mf_scheme_profiles")
@Data @Builder @NoArgsConstructor @AllArgsConstructor
public class MfSchemeProfile {

    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "scheme_code", nullable = false, unique = true, length = 20)
    private String schemeCode;

    /** Total expense ratio in percent a year, e.g. 0.62. Null until a factsheet figure is recorded. */
    @Column(name = "expense_ratio_percent", precision = 6, scale = 3)
    private BigDecimal expenseRatioPercent;

    @Column(name = "expense_ratio_source", length = 200)
    private String expenseRatioSource;

    @Column(name = "expense_ratio_as_of")
    private LocalDate expenseRatioAsOf;

    /** Symbol of the benchmark's daily price history, e.g. ^NSEI. Null means the default. */
    @Column(name = "benchmark_symbol", length = 40)
    private String benchmarkSymbol;

    @Column(name = "benchmark_name", length = 120)
    private String benchmarkName;

    @Column(name = "updated_at", nullable = false)
    @Builder.Default
    private LocalDateTime updatedAt = LocalDateTime.now();
}
