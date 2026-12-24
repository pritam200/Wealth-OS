package com.marketai.verdict;

import java.util.Optional;

/**
 * The one stock verdict the app shows, as analysis and research need it. Implemented by the
 * decision engine; declared in this dependency-free package so those packages can read it
 * without depending on the engine, which itself reads holdings context that depends on analysis.
 */
public interface StockVerdicts {

    /** Empty when no decision can be produced right now. No user: nothing is recorded, no position assumed. */
    Optional<Verdict> forSymbol(String symbol);

    /**
     * @param recommendation the engine's label key (STRONG_BUY … AVOID, HOLD, INSUFFICIENT_DATA)
     * @param label          its display form ("STRONG BUY")
     * @param confidence     HIGH | MEDIUM | LOW, or null
     */
    record Verdict(String recommendation, String label, String confidence, String summary, boolean buy, boolean sell) {
        public boolean avoid() { return "AVOID".equals(recommendation); }
    }
}
