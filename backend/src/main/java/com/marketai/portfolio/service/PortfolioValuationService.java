package com.marketai.portfolio.service;

import com.marketai.market.entity.PriceHistory;
import com.marketai.market.repository.PriceHistoryRepository;
import com.marketai.mf.service.MfNavHistoryService;
import com.marketai.portfolio.entity.Holding;
import com.marketai.portfolio.entity.Portfolio;
import com.marketai.portfolio.entity.Transaction;
import com.marketai.portfolio.repository.HoldingRepository;
import com.marketai.portfolio.repository.PortfolioRepository;
import com.marketai.portfolio.repository.TransactionRepository;
import com.marketai.portfolio.util.PositionValuation;
import com.marketai.ports.HoldingValuation;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Collectors;

/**
 * Loads a user's positions (open and closed) with their ledger and stored prices or NAVs, for
 * valuation on past dates: the time-weighted return and the market-movement part of net-worth
 * attribution.
 */
@Service
@RequiredArgsConstructor
public class PortfolioValuationService implements HoldingValuation {

    private final PortfolioRepository portfolios;
    private final HoldingRepository holdings;
    private final TransactionRepository transactions;
    private final PriceHistoryRepository prices;
    private final MfNavHistoryService navs;

    @Override
    @Transactional(readOnly = true)
    public Movement marketMovement(Long userId, LocalDate from, LocalDate to) {
        PositionValuation.PeriodResult r = PositionValuation.period(positions(userId, from, to), from, to);
        return new Movement(r.marketMovement(), r.valued(), r.excluded());
    }

    @Transactional(readOnly = true)
    public PositionValuation.TimeWeighted timeWeighted(Long userId, LocalDate from, LocalDate to) {
        return PositionValuation.timeWeighted(positions(userId, from, to), from, to);
    }

    List<PositionValuation.Position> positions(Long userId, LocalDate from, LocalDate to) {
        List<Holding> all = new ArrayList<>();
        for (Portfolio p : portfolios.findByUserId(userId)) all.addAll(holdings.findByPortfolioId(p.getId()));
        if (all.isEmpty()) return List.of();
        Map<Long, List<Transaction>> txns = transactions
                .findByHoldingIdInOrderByTransactionDateAscIdAsc(all.stream().map(Holding::getId).toList())
                .stream().collect(Collectors.groupingBy(t -> t.getHolding().getId()));
        LocalDate priceFrom = from.minusDays(PositionValuation.MAX_PRICE_AGE_DAYS + 5);
        List<PositionValuation.Position> out = new ArrayList<>();
        for (Holding h : all) {
            List<PositionValuation.Move> moves = new ArrayList<>();
            List<LocalDate> actions = new ArrayList<>();
            for (Transaction t : txns.getOrDefault(h.getId(), List.of())) {
                if (t.getType() == null) continue;
                switch (t.getType()) {
                    case SPLIT, BONUS, DEMERGER -> actions.add(t.getTransactionDate());
                    case BUY, TRANSFER_IN -> moves.add(move(t, 1));
                    case SELL, TRANSFER_OUT -> moves.add(move(t, -1));
                }
            }
            out.add(new PositionValuation.Position(label(h), h.getQuantity(), moves, actions, priceSeries(h, priceFrom, to)));
        }
        return out;
    }

    private static PositionValuation.Move move(Transaction t, int sign) {
        BigDecimal units = t.getQuantity() == null ? null : t.getQuantity().multiply(BigDecimal.valueOf(sign));
        BigDecimal cash = null;
        if (t.getPrice() != null && t.getQuantity() != null && t.getPrice().signum() > 0) {
            cash = t.getTotalAmount().multiply(BigDecimal.valueOf(sign));
        }
        return new PositionValuation.Move(t.getTransactionDate(), units, cash, t.isAcquisitionDateUnknown());
    }

    private TreeMap<LocalDate, BigDecimal> priceSeries(Holding h, LocalDate from, LocalDate to) {
        TreeMap<LocalDate, BigDecimal> series = new TreeMap<>();
        if (h.getAmfiSchemeCode() != null) {
            for (var n : navs.storedSeries(h.getAmfiSchemeCode(), from, to)) {
                if (n.getNav() != null && n.getNav().signum() > 0) series.put(n.getDate(), n.getNav());
            }
        } else if (h.getSymbol() != null) {
            for (String sym : symbolVariants(h.getSymbol())) {
                for (PriceHistory p : prices.findDailyBySymbolAndDateBetween(sym, from, to)) {
                    BigDecimal px = p.getAdjClose() != null && p.getAdjClose().signum() > 0 ? p.getAdjClose() : p.getClose();
                    if (p.getDate() != null && px != null && px.signum() > 0) series.put(p.getDate(), px);
                }
                if (!series.isEmpty()) break;
            }
        }
        if (h.getCurrentPrice() != null && h.getCurrentPrice().signum() > 0 && h.getPriceAsOf() != null
                && !h.getPriceAsOf().isBefore(from) && !h.getPriceAsOf().isAfter(to)) {
            series.putIfAbsent(h.getPriceAsOf(), h.getCurrentPrice());
        }
        return series;
    }

    private static List<String> symbolVariants(String symbol) {
        String u = symbol.toUpperCase(Locale.ROOT);
        String bare = u.replace(".NS", "").replace(".BO", "");
        return u.equals(bare) ? List.of(u, bare + ".NS") : List.of(u, bare);
    }

    private static String label(Holding h) {
        return h.getName() != null && !h.getName().isBlank() ? h.getName() : String.valueOf(h.getSymbol());
    }
}
