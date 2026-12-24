package com.marketai.decision.service;

import com.marketai.decision.calc.LookThrough;
import com.marketai.decision.model.Concentration;
import com.marketai.market.service.MarketDataService;
import com.marketai.mf.overlap.SchemePortfolioService;
import com.marketai.mf.service.MfSchemeLinkService;
import com.marketai.portfolio.entity.Holding;
import com.marketai.recommendation.dto.PortfolioContext;
import com.marketai.recommendation.service.PortfolioContextService;
import com.marketai.ports.IsinDirectory;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Gathers what {@link LookThrough} needs for one stock and one user: direct holdings, every held
 * fund with its latest imported portfolio disclosure, and the stock's ISIN.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class LookThroughService {

    private final PortfolioContextService portfolioContext;
    private final MfSchemeLinkService schemeLink;
    private final SchemePortfolioService schemePortfolios;
    private final IsinDirectory isins;

    /** Null when the user's total assets are unknown; never throws. */
    public Concentration forStock(Long userId, String symbol, String stockName, String sector,
                                  List<Holding> all, PortfolioContext ctx, LocalDate today) {
        try {
            if (ctx == null || ctx.getTotalAssets() == null) return null;
            String canon = MarketDataService.canonicalSymbol(symbol);
            double direct = 0;
            String isin = null;
            List<LookThrough.Fund> funds = new ArrayList<>();
            for (Holding h : all) {
                if (PortfolioContextService.isMf(h)) {
                    funds.add(fund(h));
                } else if (h.getSymbol() != null && canon.equals(MarketDataService.canonicalSymbol(h.getSymbol()))) {
                    direct += value(h.getCurrentValue());
                    if (isin == null && h.getIsin() != null && !h.getIsin().isBlank()) isin = h.getIsin().trim().toUpperCase();
                }
            }
            if (isin == null) isin = isinOf(canon);
            Map<String, Double> bySector = new LinkedHashMap<>();
            if (ctx.getSectorExposures() != null) {
                for (PortfolioContext.Exposure e : ctx.getSectorExposures()) bySector.put(e.getLabel(), value(e.getValue()));
            }
            return LookThrough.compute(isin, stockName, sector, direct, bySector, ctx.getTotalAssets().doubleValue(), funds, today);
        } catch (Exception e) {
            log.debug("Look-through unavailable for {}: {}", symbol, e.getMessage());
            return null;
        }
    }

    private LookThrough.Fund fund(Holding h) {
        String code = null;
        try {
            code = schemeLink.resolve(h);
        } catch (Exception e) {
            log.debug("Scheme unresolved for holding {}: {}", h.getId(), e.getMessage());
        }
        double v = value(h.getCurrentValue());
        if (code == null) return new LookThrough.Fund(null, h.getName(), v, null, List.of());
        Optional<SchemePortfolioService.Disclosure> d = schemePortfolios.latest(code);
        if (d.isEmpty()) return new LookThrough.Fund(code, h.getName(), v, null, List.of());
        List<LookThrough.Line> lines = d.get().holdings().stream()
                .map(x -> new LookThrough.Line(x.isin(), x.instrumentName(), x.industry(), x.pctToNav().doubleValue()))
                .toList();
        return new LookThrough.Fund(code, h.getName(), v, d.get().asOf(), lines);
    }

    private String isinOf(String canon) {
        try {
            return isins.stockIsin(canon).orElse(null);
        } catch (Exception e) {
            return null;
        }
    }

    private static double value(BigDecimal v) {
        return v == null ? 0 : v.doubleValue();
    }
}
