package com.marketai.card.rewards.milestone;

import com.marketai.card.entity.CreditCard;
import com.marketai.card.repository.CreditCardRepository;
import com.marketai.card.rewards.domain.CardMilestoneAnchor;
import com.marketai.card.rewards.repo.CardMilestoneAnchorRepository;
import com.marketai.card.rewards.service.RewardCatalogService;
import com.marketai.card.rewards.service.SeedViews;
import com.marketai.card.rewards.spi.Applicability;
import com.marketai.card.rewards.spi.MilestoneProgressProvider.MilestoneProgress;
import com.marketai.card.rewards.spi.MilestoneStatus;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class MilestoneTrackerTest {

    private static final LocalDate ON = LocalDate.of(2026, 12, 8);

    private final CreditCardRepository cards = mock(CreditCardRepository.class);
    private final CardMilestoneAnchorRepository anchors = mock(CardMilestoneAnchorRepository.class);
    private final CardTransactionService tx = mock(CardTransactionService.class);
    private final MilestoneTracker tracker = new MilestoneTracker(new RewardCatalogService(List.of(SeedViews.provider())), cards, anchors, tx);

    private void card(String name, Integer billingDay) {
        when(cards.findByIdAndUserId(1L, 1L)).thenReturn(Optional.of(CreditCard.builder().id(1L).userId(1L).name(name)
            .issuer("HDFC").billingDay(billingDay).rewardRates(new HashMap<>()).build()));
    }

    private static CardTxn txn(LocalDate d, String amount) {
        return new CardTxn(d, new BigDecimal(amount), TxnKind.SPEND, "Other", "Store", "Store", null, false);
    }

    private static MilestoneProgress find(List<MilestoneProgress> all, String key) {
        return all.stream().filter(p -> p.milestoneKey().equals(key)).findFirst().orElseThrow();
    }

    @Test
    @DisplayName("Real transactions in, progress out: the quarterly voucher and the issue-date-dependent fee waiver")
    void endToEnd() {
        card("HDFC MoneyBack+", null);
        when(tx.ledger(eq(1L), any(), any(), any())).thenReturn(List.of(txn(LocalDate.of(2026, 11, 3), "36000"), txn(LocalDate.of(2026, 12, 1), "4000")));
        List<MilestoneProgress> out = tracker.progressFor(1L, 1L, "HDFC_MONEYBACK_PLUS", ON, false);
        MilestoneProgress voucher = find(out, "quarterly_voucher");
        assertThat(voucher.status()).isEqualTo(MilestoneStatus.IN_PROGRESS);
        assertThat(voucher.spendRemaining()).isEqualByComparingTo("10000");
        assertThat(voucher.applicability()).isEqualTo(Applicability.CONFIRMED);
        assertThat(find(out, "renewal_fee_waiver").status()).isEqualTo(MilestoneStatus.NEEDS_ISSUE_DATE);
    }

    @Test
    @DisplayName("Once the issue date is saved the card-year window is placed and measured")
    void issueDateUnlocksCardYear() {
        card("HDFC MoneyBack+", null);
        when(anchors.findByUserIdAndCardId(1L, 1L)).thenReturn(Optional.of(CardMilestoneAnchor.builder().userId(1L).cardId(1L)
            .issueDate(LocalDate.of(2025, 2, 1)).build()));
        when(tx.ledger(eq(1L), any(), any(), any())).thenReturn(List.of(txn(LocalDate.of(2026, 5, 3), "30000"), txn(LocalDate.of(2026, 11, 3), "1000")));
        MilestoneProgress waiver = find(tracker.progressFor(1L, 1L, "HDFC_MONEYBACK_PLUS", ON, false), "renewal_fee_waiver");
        assertThat(waiver.windowStart()).isEqualTo(LocalDate.of(2026, 2, 1));
        assertThat(waiver.eligibleSpend()).isEqualByComparingTo("31000");
    }

    @Test
    @DisplayName("A card whose only transactions are old is NO_DATA, not 0% progress")
    void staleLedgerIsNoData() {
        card("HDFC MoneyBack+", null);
        when(tx.ledger(eq(1L), any(), any(), any())).thenReturn(List.of(txn(LocalDate.of(2026, 3, 3), "30000")));
        assertThat(find(tracker.progressFor(1L, 1L, "HDFC_MONEYBACK_PLUS", ON, false), "quarterly_voucher").status())
            .isEqualTo(MilestoneStatus.NO_DATA);
    }

    @Test
    @DisplayName("An unknown card or programme yields nothing rather than failing")
    void unknownCardOrProgramme() {
        when(cards.findByIdAndUserId(any(), any())).thenReturn(Optional.empty());
        assertThat(tracker.progressFor(1L, 9L, "HDFC_MONEYBACK_PLUS", ON, false)).isEmpty();
        card("HDFC MoneyBack+", null);
        assertThat(tracker.progressFor(1L, 1L, "NO_SUCH_PROGRAM", ON, false)).isEmpty();
    }

    @Test
    @DisplayName("Applicability: '*' covers the programme; an unconfirmed variant never confirms a variant-specific milestone")
    void applicability() {
        var iciciGate = MilestoneCalculatorTest.milestone("ICICI_REWARDS", "lounge_domestic_gate");
        var idfcWelcome = MilestoneCalculatorTest.milestone("IDFC_FIRST_REWARDS", "welcome_voucher");
        var legend = MilestoneCalculatorTest.milestone("INDUSIND_LEGEND", "first_year_bonus");
        assertThat(MilestoneTracker.applicability(iciciGate, "ICICI Rubyx", false)).isEqualTo(Applicability.CONFIRMED);
        assertThat(MilestoneTracker.applicability(iciciGate, "ICICI Amazon Pay", false)).isEqualTo(Applicability.DEPENDS_ON_VARIANT);
        assertThat(MilestoneTracker.applicability(iciciGate, "ICICI Rubyx", true)).isEqualTo(Applicability.DEPENDS_ON_VARIANT);
        assertThat(MilestoneTracker.applicability(idfcWelcome, "IDFC FIRST Bank credit card", true)).isEqualTo(Applicability.CONFIRMED);
        assertThat(MilestoneTracker.applicability(legend, "IndusInd Legend", false)).isEqualTo(Applicability.CONFIRMED);
        assertThat(MilestoneTracker.applicability(legend, "IndusInd", true)).isEqualTo(Applicability.DEPENDS_ON_VARIANT);
    }
}
