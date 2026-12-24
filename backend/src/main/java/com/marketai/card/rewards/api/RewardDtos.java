package com.marketai.card.rewards.api;

import com.marketai.card.rewards.spi.TransferPartnerView;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

public final class RewardDtos {

    private RewardDtos() {}

    @Data
    public static class BestCardRequest {
        @NotNull @Positive
        private BigDecimal amount;
        private String category;
        private String merchant;
        private String mcc;
        /** NPCI transaction type for UPI (e.g. P2P, IPO, MUTUAL_FUND); null for an ordinary merchant payment. */
        private String txnType;
        /** Null when unknown. */
        private Boolean online;
        /** Defaults to today. Matters for weekend rates and dated rule changes. */
        private LocalDate date;
        /** CASH_FLOOR, BEST_AVAILABLE (default) or USER_GOAL. */
        private String mode;
        /** For USER_GOAL: CASHBACK, VOUCHERS, TRAVEL, AIRLINE, HOTEL or PARTNER:KEY (e.g. PARTNER:KRISFLYER). */
        private String goal;
        /** The user's own rupee value per mile/point for transfer partners, by partner key. */
        private Map<String, BigDecimal> partnerValues;
        /** NONE (default), FOREIGN_CURRENCY (charged in another currency) or DCC (foreign merchant billing in rupees). */
        private String foreignSpend;
    }

    /** One redemption route as shown to the user. */
    public record Route(String label, String type, String liquidity, String description, BigDecimal valuePerPoint,
                        boolean estimate, String status, String sourceUrl, String note) {}

    /**
     * One milestone's progress for one card.
     *
     * @param status      IN_PROGRESS, ACHIEVED, MISSED, NO_DATA, NEEDS_ISSUE_DATE, NEEDS_BILLING_DAY or NOT_IN_FORCE
     * @param applicability CONFIRMED, or DEPENDS_ON_VARIANT when the card's variant is not confirmed
     * @param verification  how well the issuer's page backs the threshold; anything but VERIFIED is shown, not counted
     * @param rewardValueInr rupee value at stake, null for a privilege with no stated value
     * @param counted      this milestone's value is part of the ranking's milestone value
     * @param wouldUnlock  this purchase alone would reach the threshold
     * @param conditionNote why the value is conditional or not counted, in words
     */
    public record MilestoneDto(String key, String name, String kind, String status, String applicability,
                               String verification, BigDecimal thresholdInr, BigDecimal eligibleSpend,
                               BigDecimal spendRemaining, BigDecimal progressPct, LocalDate windowStart,
                               LocalDate windowEnd, Long daysLeft, BigDecimal rewardValueInr, Long rewardPoints,
                               String rewardLabel, boolean rewardIsCash, boolean unlockedNow,
                               BigDecimal previousSpend, LocalDate dataThrough, boolean counted,
                               BigDecimal countedValue, boolean wouldUnlock, String conditionNote,
                               List<String> exclusions, List<String> notes, String sourceUrl,
                               LocalDate lastVerifiedAt) {}

    public record CardRanking(Integer rank, boolean best, Long cardId, String cardName, String issuer, String network,
                              String lastFour, boolean eligible, String ineligibilityNote,
                              String programKey, String programName, String currencyName,
                              /** PROGRAM when earn rules and redemption routes were used, CATALOG_RATE when only the catalog rate exists. */
                              String valuationBasis,
                              Long pointsEarned, boolean pointsEstimated, String earnRule,
                              BigDecimal rewardValue, BigDecimal cashFloorValue, BigDecimal bestAvailableValue,
                              BigDecimal milestoneValue, BigDecimal surcharge, BigDecimal netValue,
                              BigDecimal effectivePct, BigDecimal cashFloorPct,
                              Route route, Route cashFloorRoute, Route bestRoute,
                              boolean variantAssumed, List<String> alternativeVariants,
                              Integer currentBalance, List<String> caveats,
                              List<MilestoneDto> milestones,
                              /** Forex, DCC and category fees deducted from netValue, GST included; surcharge is the earn rule's own fee. */
                              BigDecimal friction, List<String> frictionNotes,
                              /** Steps that keep the value: perks this purchase can trigger, milestone windows about to close. */
                              List<String> reminders,
                              /** One line on why the top card beat the next one; null on other rows. */
                              String why) {}

    public record BestCardResponse(String mode, String goal, BigDecimal amount, String category, LocalDate date,
                                   List<CardRanking> rankings, List<String> assumptions,
                                   Map<String, TransferPartnerView> partnerAssumptions) {}

    public record WalletOption(String label, String type, String liquidity, BigDecimal netValue, BigDecimal grossValue,
                               BigDecimal fee, BigDecimal valuePerPoint, int redemptions, boolean redeemableNow,
                               boolean estimate, String status, String sourceUrl, String note,
                               Long partnerUnits, String unitName, String description) {}

    public record WalletCard(Long cardId, String cardName, String issuer, String lastFour,
                             String programKey, String programName, String currencyName, long balance,
                             boolean variantAssumed, List<String> alternativeVariants,
                             BigDecimal chosenValue, Route chosenRoute,
                             BigDecimal cashFloorValue, Route cashFloorRoute,
                             BigDecimal bestValue, Route bestRoute,
                             List<WalletOption> options, Integer expiryMonths, List<String> caveats,
                             List<MilestoneDto> milestones) {}

    /** A card the valuation data does not cover, with the balance saved on it and the reason it is not valued. */
    public record UnvaluedCard(Long cardId, String cardName, String issuer, String lastFour, String network,
                               long balance, BigDecimal savedPointValue, BigDecimal savedValue, String reason) {}

    public record WalletResponse(String mode, String goal, List<WalletCard> cards, BigDecimal totalChosenValue,
                                 BigDecimal totalCashFloorValue, BigDecimal totalBestValue, List<String> notes,
                                 Map<String, TransferPartnerView> partnerAssumptions,
                                 List<UnvaluedCard> unvaluedCards) {}

    public record IssueDateRequest(LocalDate issueDate) {}

    /**
     * One stored term of a card. status is VERIFIED, PARTIAL, PENDING_VERIFICATION, NOT_FOUND or DISCONTINUED;
     * only VERIFIED rows feed calculations. origin is TERMS (curated from issuer documents) or PIPELINE
     * (read by the benefits refresh).
     */
    public record CatalogRow(String key, String title, String detail, String status, String cycle,
                             String sourceUrl, LocalDate verifiedOn, LocalDate effectiveFrom, LocalDate effectiveTo,
                             String origin, String notes) {}

    /** bucket is EARN_RULES, MILESTONES_WAIVERS, ACCESS_PERKS, ACTION_TRIGGERED_PERKS, REDEMPTION_ROUTES or FRICTION_COSTS. */
    public record CatalogBucket(String bucket, String label, List<CatalogRow> rows, int verified, int notVerified) {}

    /** kind is ISSUER_CHANGE, SOURCE_CONFLICT or one of the benefits pipeline's ADDED, CHANGED, REMOVED, DISCONTINUED. */
    public record CatalogChange(LocalDate date, String kind, String title, String detail, String status,
                                String sourceUrl, boolean material) {}

    public record CardCatalogResponse(Long cardId, String cardName, String programKey, String programName,
                                      List<String> productKeys, boolean variantAssumed, List<CatalogBucket> buckets,
                                      List<CatalogChange> changelog, List<String> notes) {}

    public record CardMilestonesResponse(Long cardId, String cardName, String programKey, boolean variantAssumed,
                                         LocalDate issueDate, List<MilestoneDto> milestones, List<String> notes) {}
}
