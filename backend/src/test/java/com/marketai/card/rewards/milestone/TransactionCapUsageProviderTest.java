package com.marketai.card.rewards.milestone;

import com.marketai.card.entity.CreditCard;
import com.marketai.card.repository.CreditCardRepository;
import com.marketai.card.rewards.service.RewardCatalogService;
import com.marketai.card.rewards.service.SeedViews;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class TransactionCapUsageProviderTest {

    private static final LocalDate DAY = LocalDate.of(2026, 12, 3);

    private static CardTxn spend(String amount, String category, String merchant, TxnKind kind) {
        return new CardTxn(DAY, new BigDecimal(amount), kind, category, merchant, merchant, null, false);
    }

    @Test
    @DisplayName("Replaying the month's purchases fills the 5X pool with each purchase's bonus points")
    void replayAccumulatesBonus() {
        List<CardTxn> ledger = new ArrayList<>();
        for (int i = 0; i < 3; i++) ledger.add(spend("10000", "Online Shopping", "Myntra", TxnKind.SPEND));
        Map<String, Long> used = TransactionCapUsageProvider.replay(SeedViews.program("HDFC_REGALIA_GOLD").earnRules(), ledger);
        assertThat(used).containsEntry("HDFC_RG_5X", 3000L); // 1,250 earned less 250 base, three times
    }

    @Test
    @DisplayName("Usage stops at the cap: MoneyBack+ 10X pays 900 bonus points per ₹10,000, so the third purchase fills the 2,500 pool")
    void replayStopsAtCap() {
        List<CardTxn> ledger = new ArrayList<>();
        for (int i = 0; i < 4; i++) ledger.add(spend("10000", "Online Shopping", "Amazon", TxnKind.SPEND));
        Map<String, Long> used = TransactionCapUsageProvider.replay(SeedViews.program("HDFC_MONEYBACK_PLUS").earnRules(), ledger);
        assertThat(used).containsEntry("HDFC_MB_10X", 2500L);
    }

    @Test
    @DisplayName("TOTAL-mode caps count every point: groceries on Regalia Gold fill 2,000 points from ₹80,000")
    void replayTotalCap() {
        List<CardTxn> ledger = List.of(spend("30000", "Groceries", "BigBasket", TxnKind.SPEND),
            spend("30000", "Groceries", "DMart", TxnKind.SPEND), spend("30000", "Groceries", "Blinkit", TxnKind.SPEND));
        Map<String, Long> used = TransactionCapUsageProvider.replay(SeedViews.program("HDFC_REGALIA_GOLD").earnRules(), ledger);
        assertThat(used).containsEntry("HDFC_RG_GROCERY", 2000L);
    }

    @Test
    @DisplayName("Fees, ATM cash, EMI, refunds and spend outside any capped rule leave the cap untouched")
    void replayIgnoresNonEarning() {
        List<CardTxn> ledger = List.of(
            spend("10000", "Online Shopping", "Myntra", TxnKind.FEE), spend("10000", "Online Shopping", "Myntra", TxnKind.CASH),
            spend("10000", "Online Shopping", "Myntra", TxnKind.EMI), spend("-10000", "Online Shopping", "Myntra", TxnKind.SPEND),
            spend("10000", "Dining", "Local cafe", TxnKind.SPEND));
        assertThat(TransactionCapUsageProvider.replay(SeedViews.program("HDFC_REGALIA_GOLD").earnRules(), ledger)).isEmpty();
    }

    private TransactionCapUsageProvider provider(List<CardTxn> ledger) {
        CreditCardRepository cards = mock(CreditCardRepository.class);
        when(cards.findByIdAndUserId(eq(1L), eq(1L))).thenReturn(Optional.of(CreditCard.builder().id(1L).userId(1L)
            .name("HDFC Regalia Gold").issuer("HDFC").lastFour("4932").rewardRates(new HashMap<>()).build()));
        CardTransactionService tx = mock(CardTransactionService.class);
        when(tx.ledger(eq(1L), any(), any(), any())).thenReturn(ledger);
        return new TransactionCapUsageProvider(new RewardCatalogService(List.of(SeedViews.provider())), cards, tx);
    }

    @Test
    @DisplayName("The provider reports month-to-date usage per cap group and says the card is tracked when it has transactions")
    void providerReportsUsageAndTracking() {
        TransactionCapUsageProvider p = provider(List.of(spend("10000", "Online Shopping", "Myntra", TxnKind.SPEND)));
        assertThat(p.pointsUsedThisMonth(1L, 1L, "HDFC_REGALIA_GOLD", DAY)).containsEntry("HDFC_RG_5X", 1000L);
        assertThat(p.tracked(1L, 1L, DAY)).isTrue();
    }

    @Test
    @DisplayName("A card with no recorded transactions is not tracked, so ranking keeps its assumed-headroom caveat")
    void untrackedWhenNoTransactions() {
        TransactionCapUsageProvider p = provider(List.of());
        assertThat(p.pointsUsedThisMonth(1L, 1L, "HDFC_REGALIA_GOLD", DAY)).isEmpty();
        assertThat(p.tracked(1L, 1L, DAY)).isFalse();
        assertThat(p.tracked(1L, 99L, DAY)).isFalse();
    }
}
