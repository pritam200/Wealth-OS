package com.marketai.reconciliation.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.marketai.portfolio.entity.Holding;
import com.marketai.portfolio.entity.Portfolio;
import com.marketai.portfolio.repository.HoldingRepository;
import com.marketai.reconciliation.entity.BrokerHoldingsSnapshot;
import lombok.Builder;
import lombok.Data;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.*;

/**
 * Compares a portfolio's holdings with a broker holdings statement and says where they differ.
 * It reads only: nothing here changes a holding or a trade.
 *
 * <p>Holdings are compared as they stand now, so a statement dated before later trades will show
 * those trades as differences. The statement date is kept with the snapshot for that reason.
 */
@Service
@RequiredArgsConstructor
public class BrokerStatementDiffService {

    static final BigDecimal QUANTITY_TOLERANCE = new BigDecimal("0.0001");
    private static final TypeReference<List<BrokerHoldingsStatement.Row>> ROWS = new TypeReference<>() {};

    public enum Status { MATCH, MISSING_IN_APP, MISSING_IN_STATEMENT, QTY_MISMATCH }

    @Data @Builder
    public static class Line {
        private String symbol;
        private Status status;
        private BigDecimal appQuantity;
        private BigDecimal appInvested;
        private BigDecimal statementQuantity;
        private BigDecimal statementInvested;
        /** The app's holdings of this share, oldest first. */
        private List<Long> holdingIds;
        /** Further listings of the same share ("RELIANCE.NS" beside "RELIANCE"); empty when there is one. */
        private List<String> duplicateListings;
    }

    private final HoldingRepository holdingRepo;
    private final ObjectMapper objectMapper;

    public List<Line> compare(Portfolio portfolio, List<BrokerHoldingsStatement.Row> rows) {
        Map<String, List<Holding>> groups = new TreeMap<>();
        for (Holding h : holdingRepo.findByPortfolioId(portfolio.getId())) {
            if (h.getSymbol() == null || h.getSymbol().toUpperCase(Locale.ROOT).endsWith(".MF")) continue;
            groups.computeIfAbsent(base(h.getSymbol()), k -> new ArrayList<>()).add(h);
        }
        Map<String, BrokerHoldingsStatement.Row> statement = new HashMap<>();
        for (BrokerHoldingsStatement.Row r : rows) statement.put(base(r.symbol()), r);

        SortedSet<String> symbols = new TreeSet<>(groups.keySet());
        symbols.addAll(statement.keySet());
        List<Line> lines = new ArrayList<>();
        for (String symbol : symbols) {
            List<Holding> held = new ArrayList<>(groups.getOrDefault(symbol, List.of()));
            held.sort(Comparator.comparing(Holding::getId));
            BigDecimal appQty = BigDecimal.ZERO, appInvested = BigDecimal.ZERO;
            List<Long> ids = new ArrayList<>();
            List<String> listings = new ArrayList<>();
            for (Holding h : held) {
                BigDecimal q = h.getQuantity() == null ? BigDecimal.ZERO : h.getQuantity();
                appQty = appQty.add(q);
                if (h.getAverageCost() != null) appInvested = appInvested.add(q.multiply(h.getAverageCost()));
                ids.add(h.getId());
                listings.add(h.getSymbol());
            }
            BrokerHoldingsStatement.Row row = statement.get(symbol);
            BigDecimal stQty = row == null ? BigDecimal.ZERO : row.quantity();
            BigDecimal stInvested = row == null ? BigDecimal.ZERO : row.invested();
            if (appQty.signum() == 0 && stQty.signum() == 0) continue;

            Status status;
            if (appQty.signum() == 0) status = Status.MISSING_IN_APP;
            else if (stQty.signum() == 0) status = Status.MISSING_IN_STATEMENT;
            else if (appQty.subtract(stQty).abs().compareTo(QUANTITY_TOLERANCE) > 0) status = Status.QTY_MISMATCH;
            else status = Status.MATCH;

            lines.add(Line.builder().symbol(symbol).status(status)
                .appQuantity(appQty).appInvested(appInvested.setScale(2, java.math.RoundingMode.HALF_UP))
                .statementQuantity(stQty).statementInvested(stInvested)
                .holdingIds(ids)
                .duplicateListings(listings.size() > 1 ? listings.subList(1, listings.size()) : List.of())
                .build());
        }
        return lines;
    }

    public String writeRows(List<BrokerHoldingsStatement.Row> rows) {
        try {
            return objectMapper.writeValueAsString(rows);
        } catch (Exception e) {
            throw new IllegalStateException("The statement could not be stored", e);
        }
    }

    public List<BrokerHoldingsStatement.Row> readRows(BrokerHoldingsSnapshot snapshot) {
        try {
            return objectMapper.readValue(snapshot.getRowsJson(), ROWS);
        } catch (Exception e) {
            throw new IllegalStateException("Stored statement " + snapshot.getId() + " could not be read", e);
        }
    }

    /** The share without its exchange suffix: "RELIANCE.NS" and "RELIANCE" are one share. */
    static String base(String symbol) {
        return symbol.trim().toUpperCase(Locale.ROOT).replaceAll("\\.(NS|BO)$", "");
    }
}
