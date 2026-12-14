package com.marketai.gmail.service;

import com.marketai.gmail.ledger.EmailFinancialEvent;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class MfRedemptionAllUnitsWordingTest {

    @Test
    @DisplayName("'All Free Units' and its variants are read as a request for every unit; a stated quantity or silence is not")
    void readsAllUnits() {
        assertThat(MfRedemptionRequests.statesAllUnits("Redemption of All Free Units - Direct Growth")).isTrue();
        assertThat(MfRedemptionRequests.statesAllUnits("Units: ALL FREE UNITS")).isTrue();
        assertThat(MfRedemptionRequests.statesAllUnits("redeem all units")).isTrue();
        assertThat(MfRedemptionRequests.statesAllUnits("Redeemed 133.081 units")).isFalse();
        assertThat(MfRedemptionRequests.statesAllUnits("Transaction Initiated Date 06-Nov-2026")).isFalse();
        assertThat(MfRedemptionRequests.statesAllUnits(null)).isFalse();
    }

    @Test
    @DisplayName("the pending reason carries the all-units mark, which survives on the request event for the later credit")
    void markTravelsWithTheRequest() {
        String reason = MfRedemptionRequests.pendingReason("a request that states neither units nor an amount.", "Redeem All Free Units");
        EmailFinancialEvent e = EmailFinancialEvent.builder().reason(reason).build();
        assertThat(MfRedemptionRequests.isPending(e)).isTrue();
        assertThat(MfRedemptionRequests.impliesAllUnits(e)).isTrue();
        assertThat(MfRedemptionRequests.impliesAllUnits(EmailFinancialEvent.builder()
            .reason(MfRedemptionRequests.pendingReason("a request.", "Redeem 100 units")).build())).isFalse();
    }
}
