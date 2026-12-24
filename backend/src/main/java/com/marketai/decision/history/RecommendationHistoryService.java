package com.marketai.decision.history;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.marketai.decision.model.InvestmentDecision;
import com.marketai.decision.model.Recommendation;
import com.marketai.market.quality.DailySeries;
import com.marketai.market.service.MarketDataService;
import com.marketai.mf.repository.MfNavHistoryRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Records each shown recommendation once and measures it afterwards. A decision identical to the
 * last one for the same user, instrument and horizon on the same day is not recorded again, so
 * repeatedly opening a page does not inflate the track record.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class RecommendationHistoryService {

    private final RecommendationRecordRepository repository;
    private final MarketDataService marketDataService;
    private final MfNavHistoryRepository navRepository;
    private final ObjectMapper objectMapper;

    /** Own transaction, so callers inside a read-only transaction (e.g. Today's Actions) still record. */
    @org.springframework.transaction.annotation.Transactional(propagation = org.springframework.transaction.annotation.Propagation.REQUIRES_NEW)
    public void record(Long userId, InvestmentDecision d, String benchmarkSymbol, Double benchmarkLevel) {
        if (d == null || d.getRecommendation() == null) return;
        try {
            String symbol = d.getSchemeCode() != null ? d.getSchemeCode() : d.getSymbol();
            var last = repository.findFirstByUserIdAndSymbolAndHorizonOrderByCreatedAtDesc(userId, symbol, d.getHorizon().name());
            if (last.isPresent() && last.get().getRecommendation().equals(d.getRecommendation().name())
                    && last.get().getCreatedAt().toLocalDate().equals(LocalDate.now())) {
                return;
            }
            Map<String, Object> reasoning = new LinkedHashMap<>();
            reasoning.put("keyReasons", d.getKeyReasons());
            reasoning.put("risks", d.getRisks());
            reasoning.put("holdJustification", d.getHoldJustification());
            reasoning.put("dimensions", d.getDimensions() == null ? List.of() : d.getDimensions().stream()
                    .map(x -> Map.of("name", x.name(), "score", x.score() == null ? "n/a" : x.score(), "coverage", x.coverage())).toList());
            repository.save(RecommendationRecord.builder()
                    .userId(userId)
                    .instrumentType(d.getInstrumentType())
                    .symbol(symbol)
                    .schemeCode(d.getSchemeCode())
                    .name(truncate(d.getName(), 300))
                    .recommendation(d.getRecommendation().name())
                    .confidence(d.getConfidence().name())
                    .horizon(d.getHorizon().name())
                    .compositeScore(d.getCompositeScore() == null ? null : BigDecimal.valueOf(d.getCompositeScore()))
                    .price(d.getPrice() == null ? null : BigDecimal.valueOf(d.getPrice()))
                    .priceDate(d.getPriceDate() == null ? null : LocalDate.parse(d.getPriceDate()))
                    .benchmarkSymbol(benchmarkSymbol)
                    .benchmarkLevel(benchmarkLevel == null ? null : BigDecimal.valueOf(benchmarkLevel))
                    .dataQuality(d.getDataQuality().name())
                    .engineVersion(InvestmentDecision.ENGINE_VERSION)
                    .summary(truncate(d.getSummary(), 1000))
                    .reasoning(objectMapper.writeValueAsString(reasoning))
                    .createdAt(LocalDateTime.now())
                    .build());
        } catch (Exception e) {
            // The decision is still shown; a failed audit write is logged, not surfaced as a wrong answer.
            log.warn("Could not record recommendation for {}: {}", d.getSymbol(), e.getMessage());
        }
    }

    public record Outcome(Long id, String symbol, String name, String instrumentType, String recommendation,
                          String confidence, String horizon, LocalDateTime recordedAt, BigDecimal priceThen,
                          Double priceNow, Double returnPct, Double benchmarkReturnPct, Double excessPct,
                          long daysElapsed, String verdict, String currentRecommendation, Boolean thesisStillValid,
                          String summary) {}

    public List<Outcome> outcomes(Long userId) {
        List<RecommendationRecord> all = repository.findByUserIdOrderByCreatedAtDesc(userId);
        Map<String, String> latest = new LinkedHashMap<>();
        for (RecommendationRecord r : all) latest.putIfAbsent(r.getSymbol() + "|" + r.getHorizon(), r.getRecommendation());
        Map<String, Double> priceCache = new LinkedHashMap<>();
        List<Outcome> out = new ArrayList<>();
        for (RecommendationRecord r : all) {
            Double now = priceCache.computeIfAbsent(r.getSymbol() + "|" + r.getInstrumentType(), k -> currentPrice(r));
            Double benchNow = r.getBenchmarkSymbol() == null ? null
                    : priceCache.computeIfAbsent(r.getBenchmarkSymbol() + "|INDEX", k -> latestClose(r.getBenchmarkSymbol()));
            out.add(evaluate(r, now, benchNow, latest.get(r.getSymbol() + "|" + r.getHorizon()), LocalDate.now()));
        }
        return out;
    }

    /**
     * How a past call has done so far. BUY-side calls are right when the instrument beat the
     * benchmark; SELL/AVOID calls are right when it lagged. Under 30 days is too early to say.
     */
    static Outcome evaluate(RecommendationRecord r, Double priceNow, Double benchNow, String currentRec, LocalDate today) {
        Double ret = null, bret = null, excess = null;
        if (r.getPrice() != null && r.getPrice().signum() > 0 && priceNow != null) {
            ret = round((priceNow / r.getPrice().doubleValue() - 1) * 100);
        }
        if (r.getBenchmarkLevel() != null && r.getBenchmarkLevel().signum() > 0 && benchNow != null) {
            bret = round((benchNow / r.getBenchmarkLevel().doubleValue() - 1) * 100);
        }
        if (ret != null && bret != null) excess = round(ret - bret);
        long days = ChronoUnit.DAYS.between(r.getCreatedAt().toLocalDate(), today);
        Recommendation rec = Recommendation.valueOf(r.getRecommendation());
        String verdict;
        if (rec == Recommendation.INSUFFICIENT_DATA) verdict = "NO_CALL";
        else if (days < 30 || excess == null) verdict = "TOO_EARLY";
        else if (rec.isBuy()) verdict = excess > 0 ? "CORRECT" : "INCORRECT";
        else if (rec.isSell() || rec == Recommendation.AVOID) verdict = excess < 0 ? "CORRECT" : "INCORRECT";
        else verdict = Math.abs(excess) <= 5 ? "CORRECT" : "INCORRECT";
        Boolean stillValid = currentRec == null ? null : direction(currentRec) == direction(r.getRecommendation());
        return new Outcome(r.getId(), r.getSymbol(), r.getName(), r.getInstrumentType(), r.getRecommendation(),
                r.getConfidence(), r.getHorizon(), r.getCreatedAt(), r.getPrice(), priceNow, ret, bret, excess, days,
                verdict, currentRec, stillValid, r.getSummary());
    }

    private static int direction(String rec) {
        Recommendation r = Recommendation.valueOf(rec);
        return r.isBuy() ? 1 : r.isSell() || r == Recommendation.AVOID ? -1 : 0;
    }

    private Double currentPrice(RecommendationRecord r) {
        if ("MUTUAL_FUND".equals(r.getInstrumentType()) && r.getSchemeCode() != null) {
            return navRepository.findTopBySchemeCodeOrderByDateDesc(r.getSchemeCode())
                    .map(n -> n.getNav() == null ? null : n.getNav().doubleValue()).orElse(null);
        }
        return latestClose(r.getSymbol());
    }

    private Double latestClose(String symbol) {
        try {
            DailySeries s = marketDataService.getDailySeries(symbol, 1);
            return s.isEmpty() ? null : s.last().getClose().doubleValue();
        } catch (Exception e) {
            return null;
        }
    }

    private static Double round(double v) {
        return BigDecimal.valueOf(v).setScale(2, RoundingMode.HALF_UP).doubleValue();
    }

    private static String truncate(String s, int n) {
        return s == null ? null : s.length() <= n ? s : s.substring(0, n);
    }
}
