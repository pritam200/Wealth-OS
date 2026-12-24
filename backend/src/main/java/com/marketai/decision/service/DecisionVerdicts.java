package com.marketai.decision.service;

import com.marketai.verdict.StockVerdicts;
import com.marketai.decision.model.InvestmentDecision;
import com.marketai.decision.model.Recommendation;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.Optional;

@Slf4j
@Service
@RequiredArgsConstructor
public class DecisionVerdicts implements StockVerdicts {

    private final StockDecisionService decisions;

    @Override
    public Optional<Verdict> forSymbol(String symbol) {
        InvestmentDecision d;
        try {
            d = decisions.decide(null, symbol, null);
        } catch (RuntimeException e) {
            log.warn("Decision for {} unavailable: {}", symbol, e.getMessage());
            return Optional.empty();
        }
        return d == null || d.getRecommendation() == null ? Optional.empty() : Optional.of(of(d));
    }

    static Verdict of(InvestmentDecision d) {
        Recommendation r = d.getRecommendation();
        return new Verdict(r.name(), r.label(), d.getConfidence() == null ? null : d.getConfidence().name(),
                d.getSummary(), r.isBuy(), r.isSell());
    }
}
