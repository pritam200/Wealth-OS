package com.marketai.mf.profile;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;
import java.time.LocalDate;

public record SchemeProfileUpdate(
    @DecimalMin("0") @DecimalMax("5") BigDecimal expenseRatioPercent,
    @Size(max = 200) String expenseRatioSource,
    LocalDate expenseRatioAsOf,
    @Pattern(regexp = "^\\^?[A-Za-z0-9.&-]{1,39}$", message = "benchmark symbol must look like ^NSEI or RELIANCE.NS") String benchmarkSymbol,
    @Size(max = 120) String benchmarkName) {}
