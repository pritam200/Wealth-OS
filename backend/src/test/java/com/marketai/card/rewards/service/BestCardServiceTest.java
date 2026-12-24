package com.marketai.card.rewards.service;

import com.marketai.card.counter.MarginalValueEngine;
import com.marketai.card.entity.CreditCard;
import com.marketai.card.repository.CreditCardRepository;
import com.marketai.card.rewards.api.RewardDtos.*;
import com.marketai.card.rewards.repo.ActionPerkRepository;
import com.marketai.card.rewards.repo.FrictionChargeRepository;
import com.marketai.card.rewards.spi.CapUsageProvider;
import com.marketai.card.rewards.spi.CardProductHintProvider;
import com.marketai.card.rewards.milestone.*;
import com.marketai.card.rewards.spi.MilestoneProgressProvider;
import com.marketai.card.service.RewardLedgerService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.*;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class BestCardServiceTest {

    private static final LocalDate TUESDAY = LocalDate.of(2026, 12, 8);

    private final CreditCardRepository repo = mock(CreditCardRepository.class);
    private final RewardLedgerService ledger = mock(RewardLedgerService.class);
    private final RewardCatalogService catalog = new RewardCatalogService(List.of(SeedViews.provider()));

    private final CreditCard regalia = card(1L, "HDFC Regalia Gold", "HDFC", "Visa");
    private final CreditCard moneyBack = card(2L, "HDFC MoneyBack+", "HDFC", "Mastercard");
    private final CreditCard indusInd = card(3L, "IndusInd", "IndusInd", "Visa");
    private final CreditCard idfc = card(4L, "IDFC FIRST Millennia", "IDFC FIRST", "Visa");
    private final CreditCard federal = card(5L, "Federal Bank Signet", "Federal Bank", "Visa");
    private final CreditCard icici = card(6L, "ICICI Rubyx", "ICICI", "Visa");

    @BeforeEach
    void stubLedger() {
        when(ledger.getBalance(any(), any())).thenReturn(0);
        when(ledger.earnedValueInMonth(any(), any())).thenReturn(BigDecimal.ZERO);
    }

    private static CreditCard card(long id, String name, String issuer, String network) {
        return CreditCard.builder().id(id).userId(1L).name(name).issuer(issuer).network(network)
            .pointValue(new BigDecimal("0.25")).pointsBalance(0).rewardRates(new HashMap<>()).build();
    }

    private BestCardService service(List<MilestoneProgressProvider> milestones, List<CapUsageProvider> caps,
                                    List<CardProductHintProvider> hints) {
        return new BestCardService(repo, ledger, catalog, new RewardProgramResolver(hints),
            new MilestoneAssembler(milestones), caps, new MarginalValueEngine(), seededTerms());
    }

    static CardTermsService seededTerms() {
        ActionPerkRepository perks = mock(ActionPerkRepository.class);
        FrictionChargeRepository charges = mock(FrictionChargeRepository.class);
        when(perks.findByProgramKeyAndActiveTrue(any())).thenAnswer(inv -> CardTermsSeedData.perks().stream()
            .filter(p -> p.getProgramKey().equals(inv.getArgument(0))).toList());
        when(charges.findByProgramKeyAndActiveTrue(any())).thenAnswer(inv -> CardTermsSeedData.charges().stream()
            .filter(c -> c.getProgramKey().equals(inv.getArgument(0))).toList());
        return new CardTermsService(perks, charges);
    }

    private BestCardService service() { return service(List.of(), List.of(), List.of()); }

    private static BestCardRequest request(String amount, String category, String merchant, String mode) {
        BestCardRequest r = new BestCardRequest();
        r.setAmount(new BigDecimal(amount));
        r.setCategory(category);
        r.setMerchant(merchant);
        r.setMode(mode);
        r.setDate(TUESDAY);
        return r;
    }

    private static CardRanking byCard(BestCardResponse resp, Long id) {
        return resp.rankings().stream().filter(r -> r.cardId().equals(id)).findFirst().orElseThrow();
    }

    @Test
    @DisplayName("Myntra ₹10,000: Regalia Gold's 5X merchant bonus makes it the best card, with its points and route shown")
    void merchantBonusWins() {
        BestCardResponse resp = service().rank(1L, List.of(regalia, moneyBack, indusInd, idfc, federal, icici),
            request("10000", "Shopping", "Myntra", "BEST_AVAILABLE"));
        CardRanking top = resp.rankings().get(0);
        assertThat(top.cardId()).isEqualTo(1L);
        assertThat(top.best()).isTrue();
        assertThat(top.pointsEarned()).isEqualTo(1250);
        assertThat(top.route()).isNotNull();
        assertThat(top.cashFloorValue()).isLessThan(top.rewardValue());
        assertThat(top.effectivePct()).isGreaterThan(byCard(resp, 2L).effectivePct());
        assertThat(resp.rankings()).extracting(CardRanking::rank).containsExactly(1, 2, 3, 4, 5, 6);
    }

    @Test
    @DisplayName("Amazon ₹10,000: MoneyBack+ 10X outranks Regalia Gold in both CASH_FLOOR and BEST_AVAILABLE")
    void moneyBackAtAmazon() {
        for (String mode : List.of("CASH_FLOOR", "BEST_AVAILABLE")) {
            BestCardResponse resp = service().rank(1L, List.of(regalia, moneyBack),
                request("10000", "Shopping", "Amazon", mode));
            assertThat(resp.rankings().get(0).cardId()).as(mode).isEqualTo(2L);
            assertThat(byCard(resp, 2L).pointsEarned()).isEqualTo(1000);
        }
    }

    @Test
    @DisplayName("CASH_FLOOR ranks on the guaranteed figure, so net value equals the cash-floor value")
    void cashFloorMode() {
        BestCardResponse resp = service().rank(1L, List.of(regalia, indusInd),
            request("20000", "Other", null, "CASH_FLOOR"));
        resp.rankings().forEach(r -> assertThat(r.netValue()).isEqualByComparingTo(r.cashFloorValue()));
    }

    @Test
    @DisplayName("Effective return under BEST_AVAILABLE is never lower than under CASH_FLOOR for any card")
    void bestAtLeastFloor() {
        BestCardResponse resp = service().rank(1L, List.of(regalia, moneyBack, indusInd, idfc, federal, icici),
            request("15000", "Dining", "Zomato", "BEST_AVAILABLE"));
        resp.rankings().forEach(r -> assertThat(r.effectivePct()).as(r.cardName())
            .isGreaterThanOrEqualTo(r.cashFloorPct()));
    }

    @Test
    @DisplayName("Fuel earns no points on Regalia Gold, and the card says why")
    void fuelExclusion() {
        CardRanking r = byCard(service().rank(1L, List.of(regalia), request("5000", "Fuel", "HPCL", null)), 1L);
        assertThat(r.pointsEarned()).isZero();
        assertThat(r.netValue()).isEqualByComparingTo("0.00");
        assertThat(r.caveats()).anyMatch(c -> c.contains("Earns no points"));
    }

    @Test
    @DisplayName("Rent's fee comes from the earn rule and is not charged a second time as a friction cost")
    void rentFeeNotDoubleCounted() {
        CardRanking r = byCard(service().rank(1L, List.of(regalia), request("50000", "Rent", null, null)), 1L);
        assertThat(r.friction()).isZero();
        assertThat(r.frictionNotes()).isEmpty();
    }

    @Test
    @DisplayName("A ₹10,000 dollar purchase: Regalia Gold's 2% + GST forex markup is deducted; MoneyBack+ says its markup is unknown")
    void foreignCurrencySpend() {
        BestCardRequest req = request("10000", "Shopping", null, "CASH_FLOOR");
        req.setForeignSpend("FOREIGN_CURRENCY");
        BestCardResponse resp = service().rank(1L, List.of(regalia, moneyBack), req);
        CardRanking rg = byCard(resp, 1L);
        assertThat(rg.friction()).isEqualByComparingTo("236.00");
        assertThat(rg.netValue()).isEqualByComparingTo(rg.rewardValue().add(rg.milestoneValue()).subtract(rg.surcharge()).subtract(rg.friction()));
        CardRanking mb = byCard(resp, 2L);
        assertThat(mb.friction()).isZero();
        assertThat(mb.frictionNotes()).anyMatch(n -> n.contains("not stored"));
        assertThat(resp.assumptions()).anyMatch(a -> a.contains("forex markup"));
    }

    @Test
    @DisplayName("The top card carries one line on why it beat the runner-up; the others carry none")
    void whyItWon() {
        BestCardResponse resp = service().rank(1L, List.of(regalia, moneyBack),
            request("10000", "Shopping", "Myntra", "BEST_AVAILABLE"));
        assertThat(resp.rankings().get(0).why()).startsWith("Beats HDFC MoneyBack+ by ₹").contains("more in rewards");
        assertThat(resp.rankings().get(1).why()).isNull();
        assertThat(service().rank(1L, List.of(regalia), request("1000", "Dining", null, null)).rankings().get(0).why())
            .isEqualTo("Your only card.");
    }

    @Test
    @DisplayName("A travel purchase on Regalia Gold carries the Boarding Edge reminder")
    void travelReminder() {
        CardRanking r = byCard(service().rank(1L, List.of(regalia), request("20000", "Travel", null, null)), 1L);
        assertThat(r.reminders()).anyMatch(s -> s.startsWith("Boarding Edge"));
    }

    @Test
    @DisplayName("Rent carries a fee: the card's net value goes negative and the caveat names the amount")
    void rentFee() {
        CardRanking r = byCard(service().rank(1L, List.of(regalia), request("50000", "Rent", null, null)), 1L);
        assertThat(r.surcharge()).isEqualByComparingTo("590.00");
        assertThat(r.netValue()).isEqualByComparingTo("-590.00");
        assertThat(r.caveats()).anyMatch(c -> c.contains("₹590"));
    }

    @Test
    @DisplayName("An IndusInd card saved without a variant is valued as the least valuable variant and flagged")
    void unknownVariantAssumed() {
        CardRanking r = byCard(service().rank(1L, List.of(indusInd), request("10000", "Other", null, "CASH_FLOOR")), 3L);
        assertThat(r.variantAssumed()).isTrue();
        assertThat(r.programKey()).isEqualTo("INDUSIND_TIGER");
        assertThat(r.alternativeVariants()).hasSize(2);
        assertThat(r.caveats()).anyMatch(c -> c.contains("variant not confirmed"));
    }

    @Test
    @DisplayName("A confirmed variant (named on the card, or from a hint provider) removes the assumption")
    void confirmedVariant() {
        CreditCard legend = card(7L, "IndusInd Legend", "IndusInd", "Visa");
        assertThat(byCard(service().rank(1L, List.of(legend), request("10000", "Other", null, null)), 7L).variantAssumed()).isFalse();

        CardProductHintProvider hint = (user, cardId) -> cardId == 3L ? Optional.of("INDUSIND_PINNACLE") : Optional.empty();
        CardRanking viaHint = byCard(service(List.of(), List.of(), List.of(hint))
            .rank(1L, List.of(indusInd), request("10000", "Other", null, null)), 3L);
        assertThat(viaHint.variantAssumed()).isFalse();
        assertThat(viaHint.programKey()).isEqualTo("INDUSIND_PINNACLE");
    }

    @Test
    @DisplayName("Pinnacle has no stored earn table: points are estimated from the catalog rate and the card says so")
    void programWithoutEarnRules() {
        CreditCard pinnacle = card(8L, "IndusInd Pinnacle", "IndusInd", "Visa");
        pinnacle.getRewardRates().put("Other", new BigDecimal("1.5"));
        CardRanking r = byCard(service().rank(1L, List.of(pinnacle), request("10000", "Other", null, "CASH_FLOOR")), 8L);
        assertThat(r.pointsEstimated()).isTrue();
        assertThat(r.caveats()).anyMatch(c -> c.contains("estimated"));
        assertThat(r.cashFloorValue()).isPositive();
    }

    @Test
    @DisplayName("A card from outside the stored programmes keeps its saved reward rate and is marked CATALOG_RATE")
    void catalogFallback() {
        CreditCard other = card(9L, "SBI Cashback", "SBI", "Visa");
        other.getRewardRates().put("Shopping", new BigDecimal("5"));
        CardRanking r = byCard(service().rank(1L, List.of(other), request("1000", "Shopping", null, null)), 9L);
        assertThat(r.valuationBasis()).isEqualTo("CATALOG_RATE");
        assertThat(r.netValue()).isEqualByComparingTo("50.00");
        assertThat(r.effectivePct()).isEqualByComparingTo("5.00");
    }

    @Test
    @DisplayName("A cap provider's usage is honoured: with the 5X pool spent, a Myntra purchase earns base points only")
    void capUsageHonoured() {
        CapUsageProvider spent = (user, cardId, program, on) -> Map.of("HDFC_RG_5X", 5000L);
        CardRanking r = byCard(service(List.of(), List.of(spent), List.of())
            .rank(1L, List.of(regalia), request("10000", "Shopping", "Myntra", null)), 1L);
        assertThat(r.pointsEarned()).isEqualTo(250);
        assertThat(r.caveats()).anyMatch(c -> c.contains("Capped"));
    }

    @Test
    @DisplayName("Without a cap provider, the capped rule's headroom is assumed full and the ranking says so")
    void capAssumptionDisclosed() {
        CardRanking r = byCard(service().rank(1L, List.of(regalia), request("10000", "Shopping", "Myntra", null)), 1L);
        assertThat(r.caveats()).anyMatch(c -> c.contains("assumed untouched"));
    }

    /** The real window and exclusion maths over a fixed ledger, standing in for the database-backed tracker. */
    private static MilestoneProgressProvider tracker(CreditCard card, List<CardTxn> ledger, boolean hasData, LocalDate issued) {
        return (user, cardId, program, on, assumed) -> SeedViews.program(program).milestones().stream()
            .map(m -> MilestoneCalculator.compute(m, ledger, on,
                new MilestoneWindows.Inputs(m.windowDays(), m.windowAnchorDay(), 5, issued),
                MilestoneTracker.applicability(m, card.getName(), assumed), hasData))
            .collect(Collectors.toList());
    }

    private static CardTxn q4(String amount) {
        return new CardTxn(LocalDate.of(2026, 11, 10), new BigDecimal(amount), TxnKind.SPEND, "Other", "Store", "Store", null, false);
    }

    private BestCardResponse rankWith(MilestoneProgressProvider tracker, CreditCard card, String amount, String category,
                                      String merchant, String mode) {
        return service(List.of(tracker), List.of(), List.of()).rank(1L, List.of(card), request(amount, category, merchant, mode));
    }

    @Test
    @DisplayName("Milestone value is added only when this purchase alone completes it: ₹5,000 closes MoneyBack+'s last ₹5,000, ₹4,000 does not")
    void milestoneCountedOnlyWhenUnlocked() {
        MilestoneProgressProvider t = tracker(moneyBack, List.of(q4("45000")), true, null);
        CardRanking unlocks = byCard(rankWith(t, moneyBack, "5000", "Other", null, "BEST_AVAILABLE"), 2L);
        assertThat(unlocks.milestoneValue()).isEqualByComparingTo("500.00");
        assertThat(unlocks.caveats()).anyMatch(c -> c.startsWith("Conditional:") && c.contains("Quarterly spends voucher"));
        assertThat(unlocks.milestones()).anySatisfy(m -> {
            assertThat(m.key()).isEqualTo("quarterly_voucher");
            assertThat(m.counted()).isTrue();
            assertThat(m.wouldUnlock()).isTrue();
            assertThat(m.spendRemaining()).isEqualByComparingTo("5000");
        });
        BestCardResponse noMilestones = service().rank(1L, List.of(moneyBack), request("5000", "Other", null, "BEST_AVAILABLE"));
        assertThat(unlocks.netValue()).isEqualByComparingTo(byCard(noMilestones, 2L).netValue().add(new BigDecimal("500.00")));

        CardRanking short4k = byCard(rankWith(t, moneyBack, "4000", "Other", null, "BEST_AVAILABLE"), 2L);
        assertThat(short4k.milestoneValue()).isEqualByComparingTo("0.00");
        assertThat(short4k.milestones()).anySatisfy(m -> {
            assertThat(m.key()).isEqualTo("quarterly_voucher");
            assertThat(m.counted()).isFalse();
            assertThat(m.progressPct()).isEqualByComparingTo("90.0");
        });
    }

    @Test
    @DisplayName("Cash-floor mode counts only money: a gift voucher is shown but its ₹500 is left out, with the reason")
    void voucherNotCountedInCashFloor() {
        MilestoneProgressProvider t = tracker(moneyBack, List.of(q4("45000")), true, null);
        CardRanking r = byCard(rankWith(t, moneyBack, "6000", "Other", null, "CASH_FLOOR"), 2L);
        assertThat(r.milestoneValue()).isEqualByComparingTo("0.00");
        assertThat(r.caveats()).anyMatch(c -> c.contains("not counted") && c.contains("voucher is not cash"));
    }

    @Test
    @DisplayName("A fee waiver is cash: counted even in cash-floor mode once the card-year spend would be reached")
    void feeWaiverCountedInCashFloor() {
        MilestoneProgressProvider t = tracker(moneyBack, List.of(
            new CardTxn(LocalDate.of(2026, 9, 10), new BigDecimal("45000"), TxnKind.SPEND, "Other", "Store", "Store", null, false)),
            true, LocalDate.of(2025, 6, 1));
        CardRanking r = byCard(rankWith(t, moneyBack, "5000", "Other", null, "CASH_FLOOR"), 2L);
        assertThat(r.milestoneValue()).isEqualByComparingTo("590.00");
        assertThat(r.milestones()).anySatisfy(m -> assertThat(m.key()).isEqualTo("renewal_fee_waiver"));
    }

    @Test
    @DisplayName("A purchase the milestone excludes does not count: UPI spend does not finish IDFC's welcome threshold")
    void excludedPurchaseDoesNotUnlock() {
        CreditCard idfcWealth = card(4L, "IDFC FIRST Wealth", "IDFC FIRST", "Visa");
        MilestoneProgressProvider t = tracker(idfcWealth, List.of(
            new CardTxn(LocalDate.of(2026, 12, 2), new BigDecimal("100"), TxnKind.SPEND, "Other", "Store", "Store", null, false)),
            true, LocalDate.of(2026, 12, 1));
        assertThat(byCard(rankWith(t, idfcWealth, "5000", "Other", "UPI transfer", "BEST_AVAILABLE"), 4L).milestoneValue())
            .isEqualByComparingTo("0.00");
        assertThat(byCard(rankWith(t, idfcWealth, "5000", "Other", "Cafe", "BEST_AVAILABLE"), 4L).milestoneValue())
            .isEqualByComparingTo("500.00");
    }

    @Test
    @DisplayName("An unverified threshold is shown with progress but never counted (IndusInd Legend's ₹5L bonus is PARTIAL)")
    void unverifiedNotCounted() {
        CreditCard legend = card(7L, "IndusInd Legend", "IndusInd", "Visa");
        MilestoneProgressProvider t = tracker(legend, List.of(q4("495000")), true, LocalDate.of(2026, 3, 1));
        CardRanking r = byCard(rankWith(t, legend, "10000", "Other", null, "BEST_AVAILABLE"), 7L);
        assertThat(r.milestoneValue()).isEqualByComparingTo("0.00");
        assertThat(r.milestones()).anySatisfy(m -> {
            assertThat(m.key()).isEqualTo("first_year_bonus");
            assertThat(m.verification()).isEqualTo("PARTIAL");
            assertThat(m.counted()).isFalse();
            assertThat(m.wouldUnlock()).isTrue();
            assertThat(m.conditionNote()).contains("Unverified");
        });
        assertThat(r.caveats()).anyMatch(c -> c.contains("not counted") && c.contains("partial"));
    }

    @Test
    @DisplayName("Access gates are surfaced but carry no rupee value: reaching IDFC's ₹20,000 gate adds nothing to the net value")
    void gatesNotValued() {
        CreditCard wealth = card(4L, "IDFC FIRST Wealth", "IDFC FIRST", "Visa");
        MilestoneProgressProvider t = tracker(wealth, List.of(
            new CardTxn(LocalDate.of(2026, 12, 2), new BigDecimal("100"), TxnKind.SPEND, "Other", "Store", "Store", null, false)),
            true, null);
        CardRanking r = byCard(rankWith(t, wealth, "25000", "Other", null, "BEST_AVAILABLE"), 4L);
        assertThat(r.milestoneValue()).isEqualByComparingTo("0.00");
        assertThat(r.caveats()).anyMatch(c -> c.contains("would meet the ₹20,000 gate") && c.contains("no rupee value"));
    }

    @Test
    @DisplayName("No transactions on record: no milestone value, no invented progress, and the ranking says why")
    void noDataFallback() {
        MilestoneProgressProvider t = tracker(moneyBack, List.of(), false, null);
        CardRanking r = byCard(rankWith(t, moneyBack, "50000", "Other", null, "BEST_AVAILABLE"), 2L);
        assertThat(r.milestoneValue()).isEqualByComparingTo("0.00");
        assertThat(r.milestones()).allSatisfy(m -> assertThat(m.progressPct()).isNull());
        assertThat(r.caveats()).anyMatch(c -> c.contains("not tracked for this card"));
    }

    private static List<CardTxn> myntraPurchases(int n) {
        List<CardTxn> l = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            l.add(new CardTxn(LocalDate.of(2026, 12, 2), new BigDecimal("10000"), TxnKind.SPEND, "Online Shopping", "Myntra", "Myntra", null, false));
        }
        return l;
    }

    private CapUsageProvider monthToDate(List<CardTxn> ledger) {
        CreditCardRepository cardRepo = mock(CreditCardRepository.class);
        when(cardRepo.findByIdAndUserId(any(), any())).thenReturn(Optional.of(regalia));
        CardTransactionService tx = mock(CardTransactionService.class);
        when(tx.ledger(any(), any(), any(), any())).thenReturn(ledger);
        return new TransactionCapUsageProvider(catalog, cardRepo, tx);
    }

    @Test
    @DisplayName("Caps reflect month-to-date earnings: after five ₹10,000 Myntra purchases the 5X pool is spent and the sixth earns base points")
    void capsFromTransactions() {
        CardRanking fresh = byCard(service().rank(1L, List.of(regalia), request("10000", "Shopping", "Myntra", null)), 1L);
        CardRanking used = byCard(service(List.of(), List.of(monthToDate(myntraPurchases(5))), List.of())
            .rank(1L, List.of(regalia), request("10000", "Shopping", "Myntra", null)), 1L);
        assertThat(fresh.pointsEarned()).isEqualTo(1250);
        assertThat(used.pointsEarned()).isEqualTo(250);
        assertThat(used.caveats()).anyMatch(c -> c.contains("Capped"));
        assertThat(used.caveats()).noneMatch(c -> c.contains("assumed untouched"));
    }

    @Test
    @DisplayName("Partial headroom: after two purchases only 3,000 bonus points are left, so the next ₹10,000 still earns in full")
    void partialHeadroom() {
        CardRanking r = byCard(service(List.of(), List.of(monthToDate(myntraPurchases(2))), List.of())
            .rank(1L, List.of(regalia), request("10000", "Shopping", "Myntra", null)), 1L);
        assertThat(r.pointsEarned()).isEqualTo(1250);
        assertThat(r.caveats()).noneMatch(c -> c.contains("Capped"));
    }

    @Test
    @DisplayName("A card with no recorded transactions keeps the assumed-full-headroom caveat even with a provider present")
    void untrackedKeepsCaveat() {
        CardRanking r = byCard(service(List.of(), List.of(monthToDate(List.of())), List.of())
            .rank(1L, List.of(regalia), request("10000", "Shopping", "Myntra", null)), 1L);
        assertThat(r.pointsEarned()).isEqualTo(1250);
        assertThat(r.caveats()).anyMatch(c -> c.contains("assumed untouched"));
    }

    @Test
    @DisplayName("An ineligible card (Amex at a quick-commerce app) is listed last and never marked best")
    void ineligibleLast() {
        CreditCard amex = card(10L, "Amex Gold", "Amex", "Amex");
        amex.getRewardRates().put("Other", new BigDecimal("50"));
        BestCardResponse resp = service().rank(1L, List.of(amex, moneyBack), request("1000", "Groceries", "Blinkit", null));
        assertThat(resp.rankings().get(0).cardId()).isEqualTo(2L);
        CardRanking last = resp.rankings().get(1);
        assertThat(last.eligible()).isFalse();
        assertThat(last.best()).isFalse();
    }

    @Test
    @DisplayName("Weekend dates change IndusInd Legend's earn; the date in the request is what is used")
    void dateDrivesEarn() {
        CreditCard legend = card(7L, "IndusInd Legend", "IndusInd", "Visa");
        BestCardRequest weekday = request("10000", "Other", null, "CASH_FLOOR");
        BestCardRequest weekend = request("10000", "Other", null, "CASH_FLOOR");
        weekend.setDate(LocalDate.of(2026, 12, 12));
        assertThat(byCard(service().rank(1L, List.of(legend), weekday), 7L).pointsEarned()).isEqualTo(100);
        assertThat(byCard(service().rank(1L, List.of(legend), weekend), 7L).pointsEarned()).isEqualTo(200);
    }

    @Test
    @DisplayName("The response carries the partner assumptions so the UI can show them as editable estimates")
    void partnerAssumptionsExposed() {
        BestCardResponse resp = service().rank(1L, List.of(regalia), request("1000", "Other", null, null));
        assertThat(resp.partnerAssumptions()).containsKeys("KRISFLYER", "FLYING_BLUE", "AIR_INDIA_MAHARAJA");
        assertThat(resp.assumptions()).anyMatch(a -> a.contains("estimates"));
    }

    private static BestCardRequest upi(String amount, String mcc, String txnType) {
        BestCardRequest r = request(amount, "UPI", null, "CASH_FLOOR");
        r.setMcc(mcc);
        r.setTxnType(txnType);
        return r;
    }

    private final CreditCard rupay = card(8L, "Local RuPay Select", "Local Bank", "RuPay");

    @Test
    @DisplayName("UPI merchant payment: only the RuPay card is eligible; the Visa card is listed last with the network reason")
    void upiNeedsRuPay() {
        BestCardResponse resp = service().rank(1L, List.of(regalia, rupay), upi("2000", null, null));
        assertThat(resp.rankings().get(0).cardId()).isEqualTo(8L);
        assertThat(resp.rankings().get(0).best()).isTrue();
        CardRanking visa = byCard(resp, 1L);
        assertThat(visa.eligible()).isFalse();
        assertThat(visa.ineligibilityNote()).contains("only RuPay");
    }

    @Test
    @DisplayName("UPI rules beyond the network: an IPO payment or a securities MCC makes even a RuPay card ineligible")
    void upiTxnTypeAndMccBlocks() {
        CardRanking ipo = byCard(service().rank(1L, List.of(rupay), upi("2000", null, "IPO")), 8L);
        assertThat(ipo.eligible()).isFalse();
        assertThat(ipo.best()).isFalse();
        assertThat(ipo.ineligibilityNote()).contains("IPO");

        CardRanking broker = byCard(service().rank(1L, List.of(rupay), upi("2000", "6211", null)), 8L);
        assertThat(broker.eligible()).isFalse();
        assertThat(broker.ineligibilityNote()).contains("6211");
    }

    @Test
    @DisplayName("A card with no saved point value is still ranked from its saved rate, with no invented point value")
    void missingPointValueIsNotGuessed() {
        CreditCard unknown = CreditCard.builder().id(9L).userId(1L).name("Unlisted Card").issuer("Unlisted")
            .network("Visa").pointsBalance(0).rewardRates(new HashMap<>(Map.of("Other", new BigDecimal("1.5")))).build();
        CardRanking r = byCard(service().rank(1L, List.of(unknown), request("10000", "Other", null, null)), 9L);
        assertThat(r.valuationBasis()).isEqualTo("CATALOG_RATE");
        assertThat(r.netValue()).isEqualByComparingTo("150.00");
    }
}
