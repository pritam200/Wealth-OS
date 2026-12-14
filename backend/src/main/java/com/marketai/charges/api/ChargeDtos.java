package com.marketai.charges.api;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

public final class ChargeDtos {

    private ChargeDtos() {}

    public record FlagDto(String flag, String reason) {}

    public record ChargeDto(Long id, String institution, String accountMask, String accountLabel, String description,
                            LocalDate date, BigDecimal baseAmount, BigDecimal gstAmount, BigDecimal totalAmount,
                            String category, String categoryLabel, String status, boolean possible, boolean counted,
                            double confidence, String ruleId, String evidence, boolean recurring, boolean expected,
                            List<FlagDto> flags, Long statementId, String sourceType) {}

    public record ChargePage(List<ChargeDto> items, int page, int size, long totalItems, BigDecimal countedTotal,
                             BigDecimal possibleTotal) {}

    public record Bucket(String key, String label, BigDecimal total, BigDecimal base, BigDecimal gst, int count) {}

    public record YearBucket(int year, BigDecimal total, int count) {}

    public record AnnualFee(String institution, String accountLabel, String category, String categoryLabel,
                            LocalDate lastChargeDate, BigDecimal lastAmount, LocalDate nextRenewal, boolean estimated,
                            String renewalNote) {}

    public record Comparison(String category, String categoryLabel, List<Bucket> accounts, String note) {}

    public record Alert(Long chargeId, String flag, String message, String institution, String accountLabel,
                        String category, String categoryLabel, LocalDate date, BigDecimal amount, Long statementId) {}

    public record Summary(int year, LocalDate asOf, Bucket thisMonth, Bucket thisYear, int flaggedCount,
                          BigDecimal flaggedAmount, int avoidableCount, BigDecimal avoidableAmount, int possibleCount,
                          BigDecimal possibleAmount, List<Bucket> byBank, List<Bucket> byCategory, List<Bucket> byAccount,
                          List<Bucket> byMonth, List<YearBucket> yearly, List<AnnualFee> annualFees,
                          List<Comparison> comparison, List<Alert> alerts, List<Integer> availableYears) {}

    public record DecisionRequest(Boolean applyToSimilar) {}

    public record RefreshResult(int charges, int possible, int removed) {}
}
