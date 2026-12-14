package com.marketai.card.rewards.service;

import com.marketai.card.entity.CreditCard;
import com.marketai.card.repository.CreditCardRepository;
import com.marketai.card.rewards.api.RewardDtos.*;
import com.marketai.card.service.RewardLedgerService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class PointsWalletServiceTest {

    private final RewardLedgerService ledger = mock(RewardLedgerService.class);
    private final PointsWalletService wallet = new PointsWalletService(mock(CreditCardRepository.class), ledger,
        new RewardCatalogService(List.of(SeedViews.provider())), new RewardProgramResolver(List.of()),
        new MilestoneAssembler(List.of()));

    private static CreditCard card(long id, String name, String issuer) {
        return CreditCard.builder().id(id).userId(1L).name(name).issuer(issuer).network("Visa")
            .pointValue(new BigDecimal("0.25")).pointsBalance(0).rewardRates(new HashMap<>()).build();
    }

    @Test
    @DisplayName("Wallet values the real balance: 20,000 Legend points = four capped cash redemptions, each with its fee")
    void balanceValuedAsHeld() {
        CreditCard legend = card(1L, "IndusInd Legend", "IndusInd");
        when(ledger.getBalance(eq(1L), org.mockito.ArgumentMatchers.any())).thenReturn(20_000);
        WalletResponse w = wallet.wallet(1L, List.of(legend), "BEST_AVAILABLE", null, Map.of());
        WalletCard c = w.cards().get(0);
        assertThat(c.balance()).isEqualTo(20_000);
        assertThat(c.cashFloorValue()).isEqualByComparingTo("9296.72"); // 10,000 - 4 x 175.82
        assertThat(c.bestValue()).isGreaterThanOrEqualTo(c.cashFloorValue());
        assertThat(c.options()).isNotEmpty();
        assertThat(w.totalCashFloorValue()).isEqualByComparingTo("9296.72");
    }

    @Test
    @DisplayName("A balance under the route minimum is shown as not redeemable yet, not quietly topped up")
    void belowMinimum() {
        CreditCard legend = card(1L, "IndusInd Legend", "IndusInd");
        when(ledger.getBalance(eq(1L), org.mockito.ArgumentMatchers.any())).thenReturn(400);
        WalletCard c = wallet.wallet(1L, List.of(legend), null, null, Map.of()).cards().get(0);
        assertThat(c.options()).filteredOn(o -> o.type().equals("CASH_CREDIT")).allMatch(o -> !o.redeemableNow());
    }

    @Test
    @DisplayName("Cards are listed by the value of what they hold, and cards outside the stored programmes are left out")
    void orderingAndSkipping() {
        CreditCard small = card(1L, "IndusInd Legend", "IndusInd");
        CreditCard big = card(2L, "HDFC Regalia Gold", "HDFC");
        CreditCard unknown = card(3L, "SBI Cashback", "SBI");
        when(ledger.getBalance(eq(1L), org.mockito.ArgumentMatchers.any())).thenReturn(1_000);
        when(ledger.getBalance(eq(2L), org.mockito.ArgumentMatchers.any())).thenReturn(50_000);
        when(ledger.getBalance(eq(3L), org.mockito.ArgumentMatchers.any())).thenReturn(10_000);
        WalletResponse w = wallet.wallet(1L, List.of(small, big, unknown), "BEST_AVAILABLE", null, Map.of());
        assertThat(w.cards()).extracting(WalletCard::cardId).containsExactly(2L, 1L);
    }
}
