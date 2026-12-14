package com.marketai.mf.service;

import com.marketai.portfolio.entity.Holding;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** Names as a bank narration or an AMC email spells them, matched to what the user holds. */
class MfSchemeMatchHeldTest {

    private final MfSchemeLinkService links = new MfSchemeLinkService(null, null);

    private static Holding held(long id, String name) {
        Holding h = new Holding();
        h.setId(id);
        h.setName(name);
        return h;
    }

    private final Holding flexiDirect = held(78, "HDFC Flexi Cap Fund - Direct Plan - Growth Option");
    private final Holding flexiRegular = held(79, "HDFC Flexi Cap Fund - Regular Plan - Growth");
    private final Holding smallCapRegular = held(83, "ICICI Prudential Small Cap Fund - Growth (formerly ICICI Prudential Smallcap Fund)");
    private final Holding smallCapDirect = held(84, "ICICI Prudential Small Cap Fund - Direct Plan - Growth");
    private final Holding sbiFocusedEquity = held(90, "SBI Focused Equity Fund - Direct Plan - Growth");

    @Test
    @DisplayName("'DP' in a bank narration is Direct Plan")
    void dpIsDirectPlan() {
        assertThat(links.matchHeld(List.of(flexiDirect, smallCapRegular), "HDFC Flexi Cap Fund DP Growth")).containsExactly(flexiDirect);
    }

    @Test
    @DisplayName("a Direct narration never lands on the Regular plan of the same fund")
    void directIsNotRegular() {
        assertThat(links.matchHeld(List.of(flexiRegular), "HDFC Flexi Cap Fund DP Growth")).isEmpty();
        assertThat(links.matchHeld(List.of(flexiRegular, flexiDirect), "HDFC Flexi Cap Fund DP Growth")).containsExactly(flexiDirect);
    }

    @Test
    @DisplayName("a name stating no plan prefers the holding that states none")
    void planlessPrefersPlanless() {
        assertThat(links.matchHeld(List.of(smallCapDirect, smallCapRegular), "ICICI Prudential Small Cap Fund - Growth"))
            .startsWith(smallCapRegular);
    }

    @Test
    @DisplayName("the scheme's own words must be the same: Focused Fund is not Focused Equity Fund")
    void coreWordsAreExact() {
        assertThat(links.matchHeld(List.of(sbiFocusedEquity), "SBI Focused Fund - Direct Plan - Growth")).isEmpty();
        assertThat(links.matchHeld(List.of(sbiFocusedEquity), "SBI Focused Equity Fund Direct Growth")).containsExactly(sbiFocusedEquity);
    }

    @Test
    @DisplayName("a truncated trailing letter is ignored, but a name of fewer than two scheme words matches nothing")
    void truncatedAndTooShort() {
        assertThat(links.matchHeld(List.of(flexiDirect), "HDFC Flexi Cap F")).containsExactly(flexiDirect);
        assertThat(links.matchHeld(List.of(flexiDirect), "HDFC Mutual Fund")).isEmpty();
    }

    @Test
    @DisplayName("statesPlan tells a plan-less name from one that states a plan")
    void statesPlan() {
        assertThat(links.statesPlan("HDFC Flexi Cap Fund DP Growth")).isTrue();
        assertThat(links.statesPlan("HDFC Flexi Cap Fund - Regular Plan")).isTrue();
        assertThat(links.statesPlan("ICICI Prudential Small Cap Fund - Growth")).isFalse();
    }

    @Test
    @DisplayName("a trailing registrar code such as (MCOGT) or (BFDGR) is not a scheme word, and never lands on the IDCW sibling")
    void trailingRegistrarCodeIsIgnored() {
        Holding midGrowth = held(73, "HDFC Mid Cap Fund - Direct Plan - Growth Option");
        Holding midIdcw = held(76, "HDFC Mid Cap Fund - Direct Plan - IDCW #");
        Holding bfs = held(70, "HDFC Banking and Financial Services Fund Direct Growth");
        Holding psuDebt = held(75, "HDFC Banking and PSU Debt Fund - Direct Growth Option");
        Holding smallGrowth = held(74, "HDFC Small Cap Fund - Direct Growth Plan");
        Holding smallIdcw = held(79, "HDFC Small Cap Fund - Direct IDCW # Plan");
        List<Holding> all = List.of(midGrowth, midIdcw, bfs, psuDebt, smallGrowth, smallIdcw);

        assertThat(links.matchHeld(all, "HDFC Mid Cap Fund - Direct Plan - Growth Option(MCOGT)")).containsExactly(midGrowth);
        assertThat(links.matchHeld(all, "HDFC Banking & Financial Services Fund Direct Growth(BFDGR)")).containsExactly(bfs);
        assertThat(links.matchHeld(all, "HDFC Small Cap Fund - Direct Plan - Growth(ACG1G)")).containsExactly(smallGrowth);
    }
}
