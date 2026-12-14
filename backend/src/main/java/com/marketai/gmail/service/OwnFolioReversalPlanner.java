package com.marketai.gmail.service;

import com.marketai.gmail.holder.LockedStatementHolderService;
import com.marketai.gmail.holder.StatementHolderDetector;
import com.marketai.gmail.ledger.EmailFinancialEvent;
import com.marketai.gmail.ledger.EmailFinancialEventRepository;
import com.marketai.gmail.ledger.EventState;
import com.marketai.mf.service.ConfirmedFolios;
import com.marketai.portfolio.service.PortfolioService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Date;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Plans and (when explicitly guarded and authorized) executes reversing a folio suffix removed from
 * {@code app.mf.own-folio-suffixes}: removes the assumed opening positions, sales, lot consumptions,
 * and MF redemption rows booked for that folio, restores any user-owned lots those sales consumed,
 * reverts the MF ledger events, and reclassifies matching family-account bank credits out of income.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class OwnFolioReversalPlanner {

    static final String ASSUMED_OPENING = "Assumed opening position%";
    static final int CREDIT_DAYS = 7;
    static final BigDecimal CREDIT_TOLERANCE = new BigDecimal("0.015");

    private final NamedParameterJdbcTemplate jdbc;
    private final EmailFinancialEventRepository events;
    private final ExcludedAccounts excludedAccounts;
    @Autowired(required = false)
    private LockedStatementHolderService holders;
    @Autowired(required = false)
    private ConfirmedFolios confirmedFolios;
    @Autowired(required = false)
    private PortfolioService portfolioService;
    @jakarta.persistence.PersistenceContext
    private jakarta.persistence.EntityManager entityManager;

    @Value("${app.mf.repair.allow-apply:false}")
    private boolean allowApply;

    @Value("${app.mf.own-folio-reversal.auto-apply:true}")
    private boolean autoApply;

    public record Txn(long id, String type, long holdingId, String symbol, BigDecimal units, BigDecimal price,
                      LocalDate date, String sourceEmailId) {
        public BigDecimal amount() { return units.multiply(price).setScale(2, RoundingMode.HALF_UP); }
    }
    public record LotChange(long lotId, String action, BigDecimal units, String note) {}
    public record Redemption(long id, long saleTransactionId, BigDecimal amount, BigDecimal capitalGain, LocalDate date) {}
    public record Credit(long eventId, LocalDate date, BigDecimal amount, String accountTail, boolean familyAccount,
                         List<Long> incomeIds, BigDecimal incomeAmount, long matchesRedemptionId) {}
    public record Addressee(String sourceEmailId, String role, String firstName) {}
    public record Plan(String suffix, boolean dryRun, List<Txn> assumedOpenings, List<Txn> sales,
                       List<LotChange> lots, List<Long> consumptionsRemoved, List<Redemption> redemptions,
                       List<Long> holdingsLeftEmpty, List<Long> ledgerEvents, List<Credit> credits,
                       List<Addressee> addressees, BigDecimal realizedGainReversed, BigDecimal incomeReclassified,
                       Map<String, BigDecimal> netUnitsBySymbol) {}

    @Transactional(readOnly = true)
    public Plan dryRun(Long userId, String suffix) {
        String s = suffix == null ? "" : suffix.replaceAll("\\D", "");
        if (s.length() < 3) throw new IllegalArgumentException("suffix needs at least 3 digits");
        var p = new MapSqlParameterSource("uid", userId).addValue("like", "%folio ending " + s + "%")
            .addValue("opening", ASSUMED_OPENING);

        List<Txn> openings = jdbc.query("""
            SELECT t.id, t.type, t.holding_id, h.symbol, t.quantity, t.price, t.transaction_date, t.source_email_id
            FROM transactions t JOIN holdings h ON h.id = t.holding_id JOIN portfolios po ON po.id = h.portfolio_id
            WHERE po.user_id = :uid AND t.type = 'BUY' AND t.notes LIKE :opening AND t.notes LIKE :like
            ORDER BY t.id""", p, (rs, i) -> txn(rs));
        if (openings.isEmpty()) return empty(s);

        Set<String> emails = new LinkedHashSet<>();
        Set<Long> openingHoldings = new LinkedHashSet<>();
        openings.forEach(t -> { if (t.sourceEmailId() != null) emails.add(t.sourceEmailId()); openingHoldings.add(t.holdingId()); });
        p.addValue("emails", emails.isEmpty() ? List.of("-") : emails).addValue("holdings", openingHoldings);

        List<Txn> sales = jdbc.query("""
            SELECT t.id, t.type, t.holding_id, h.symbol, t.quantity, t.price, t.transaction_date, t.source_email_id
            FROM transactions t JOIN holdings h ON h.id = t.holding_id
            WHERE t.type = 'SELL' AND t.source_email_id IN (:emails) AND t.holding_id IN (:holdings)
            ORDER BY t.id""", p, (rs, i) -> txn(rs));

        List<Long> openingIds = openings.stream().map(Txn::id).toList();
        List<Long> saleIds = sales.isEmpty() ? List.of(-1L) : sales.stream().map(Txn::id).toList();
        p.addValue("openingIds", openingIds).addValue("saleIds", saleIds);

        List<LotChange> lots = new ArrayList<>();
        Set<Long> removedLots = new LinkedHashSet<>();
        jdbc.query("SELECT id, original_units, remaining_units FROM investment_lots WHERE source_transaction_id IN (:openingIds) ORDER BY id",
            p, rs -> {
                removedLots.add(rs.getLong(1));
                lots.add(new LotChange(rs.getLong(1), "REMOVE", rs.getBigDecimal(2),
                    rs.getBigDecimal(3).signum() > 0 ? "assumed lot never sold from (" + rs.getBigDecimal(3).stripTrailingZeros().toPlainString() + " units left)" : "assumed lot"));
            });
        List<Long> consumptions = new ArrayList<>();
        BigDecimal[] gain = {BigDecimal.ZERO};
        jdbc.query("SELECT id, investment_lot_id, units_consumed, gain FROM lot_consumptions WHERE sale_transaction_id IN (:saleIds) ORDER BY id",
            p, rs -> {
                consumptions.add(rs.getLong(1));
                long lot = rs.getLong(2);
                if (!removedLots.contains(lot)) {
                    lots.add(new LotChange(lot, "RESTORE", rs.getBigDecimal(3), "the user's own lot the sale consumed"));
                }
            });
        List<Redemption> redemptions = jdbc.query("""
            SELECT id, sale_transaction_id, redeemed_amount, capital_gain, redemption_date FROM mf_redemptions
            WHERE user_id = :uid AND sale_transaction_id IN (:saleIds) ORDER BY id""", p,
            (rs, i) -> new Redemption(rs.getLong(1), rs.getLong(2), rs.getBigDecimal(3),
                rs.getBigDecimal(4) == null ? BigDecimal.ZERO : rs.getBigDecimal(4), rs.getDate(5).toLocalDate()));
        redemptions.forEach(r -> gain[0] = gain[0].add(r.capitalGain()));

        Set<Long> removedTxns = new LinkedHashSet<>(openingIds);
        sales.forEach(t -> removedTxns.add(t.id()));
        List<Long> emptyHoldings = new ArrayList<>();
        for (Long h : openingHoldings) {
            Long others = jdbc.queryForObject("SELECT count(*) FROM transactions WHERE holding_id = :h AND id NOT IN (:removed)",
                new MapSqlParameterSource("h", h).addValue("removed", removedTxns), Long.class);
            if (others != null && others == 0) emptyHoldings.add(h);
        }
        List<Long> ledgerEvents = jdbc.queryForList("""
            SELECT id FROM email_financial_events WHERE user_id = :uid AND gmail_message_id IN (:emails)
            AND event_type LIKE 'MF/%' ORDER BY id""", p, Long.class);

        Set<String> familyTails = new LinkedHashSet<>(excludedAccounts.scope(userId).accountTails());
        if (holders != null) familyTails.addAll(holders.profile(userId).familyTails());
        List<Credit> credits = new ArrayList<>();
        BigDecimal income = BigDecimal.ZERO;
        Set<Long> seenCredits = new LinkedHashSet<>();
        for (Redemption r : redemptions) {
            BigDecimal tol = r.amount().multiply(CREDIT_TOLERANCE);
            var cp = new MapSqlParameterSource("uid", userId).addValue("from", Date.valueOf(r.date()))
                .addValue("to", Date.valueOf(r.date().plusDays(CREDIT_DAYS)))
                .addValue("lo", r.amount().subtract(tol)).addValue("hi", r.amount().add(tol));
            for (Long eventId : jdbc.queryForList("""
                    SELECT id FROM email_financial_events WHERE user_id = :uid AND event_type = 'BANK/CREDIT'
                    AND event_date BETWEEN :from AND :to AND amount BETWEEN :lo AND :hi ORDER BY id""", cp, Long.class)) {
                if (!seenCredits.add(eventId)) continue;
                EmailFinancialEvent e = events.findById(eventId).orElse(null);
                if (e == null) continue;
                String tail = ExcludedAccounts.tailOf(e);
                List<Map<String, Object>> inc = jdbc.queryForList(
                    "SELECT id, amount FROM incomes WHERE user_id = :uid AND source_email_id = :mid ORDER BY id",
                    new MapSqlParameterSource("uid", userId).addValue("mid", e.getGmailMessageId()));
                if (inc.isEmpty() && e.getEventDate() != null && e.getAmount() != null) {
                    inc = jdbc.queryForList(
                        "SELECT id, amount FROM incomes WHERE user_id = :uid AND income_date = :d AND amount = :amt AND source = 'OTHER' ORDER BY id",
                        new MapSqlParameterSource("uid", userId).addValue("d", Date.valueOf(e.getEventDate()))
                            .addValue("amt", e.getAmount()));
                }
                List<Long> incomeIds = inc.stream().map(m -> ((Number) m.get("id")).longValue()).toList();
                BigDecimal incAmt = inc.stream().map(m -> (BigDecimal) m.get("amount")).reduce(BigDecimal.ZERO, BigDecimal::add);
                income = income.add(incAmt);
                credits.add(new Credit(eventId, e.getEventDate(), e.getAmount(), tail,
                    tail != null && familyTails.contains(tail), incomeIds, incAmt, r.id()));
            }
        }

        List<Addressee> addressees = new ArrayList<>();
        if (holders != null) {
            StatementHolderDetector.Profile profile = holders.profile(userId);
            for (String mid : emails) {
                String body = holders.storedBody(userId, mid).orElse(null);
                if (body == null) { addressees.add(new Addressee(mid, "UNKNOWN", null)); continue; }
                var d = StatementHolderDetector.detect(new StatementHolderDetector.Input(null, null, null, body), profile);
                addressees.add(new Addressee(mid, d.role().name(), d.firstName()));
            }
        }

        Map<String, BigDecimal> net = new LinkedHashMap<>();
        openings.forEach(t -> net.merge(t.symbol(), t.units().negate(), BigDecimal::add));
        sales.forEach(t -> net.merge(t.symbol(), t.units(), BigDecimal::add));
        net.replaceAll((k, v) -> v.stripTrailingZeros());

        return new Plan(s, true, openings, sales, lots, consumptions, redemptions, emptyHoldings, ledgerEvents, credits,
            addressees, gain[0].negate(), income.negate(), net);
    }

    /**
     * Executes the reversal planned by {@link #dryRun(Long, String)}, idempotently.
     *
     * <p>Refuses unless both guards pass:
     * <ol>
     *   <li>{@code app.mf.repair.allow-apply=true}</li>
     *   <li>{@code suffix} is no longer listed in {@code app.mf.own-folio-suffixes}</li>
     * </ol>
     */
    @Transactional
    public Plan apply(Long userId, String suffix) {
        if (!allowApply) {
            throw new IllegalStateException("Own-folio reversal writes only when app.mf.repair.allow-apply=true. "
                + "Run the dry run, review it, then switch the guard on deliberately.");
        }
        String s = normalizeSuffix(suffix);
        if (confirmedFolios != null && confirmedFolios.matches(s)) {
            throw new IllegalStateException("Folio suffix '" + s + "' is still configured in app.mf.own-folio-suffixes. "
                + "Remove it from app.mf.own-folio-suffixes before applying the reversal.");
        }
        return executeReversal(userId, s);
    }

    /**
     * One-time, idempotent startup reversal scoped exclusively to folios the user has explicitly
     * disowned via {@code app.mf.family-folio-suffixes} (e.g. {@code 4720}). Gated on
     * {@code app.mf.own-folio-reversal.auto-apply} (default {@code true}) instead of the general
     * {@code app.mf.repair.allow-apply} flag, and runs only when the suffix is absent from
     * {@code app.mf.own-folio-suffixes} and assumed opening rows still exist to reverse.
     */
    @Transactional
    public Plan applyDisowned(Long userId, String suffix) {
        String s = normalizeSuffix(suffix);
        if (!autoApply) {
            return appliedEmpty(s);
        }
        if (confirmedFolios != null && confirmedFolios.matches(s)) {
            return appliedEmpty(s);
        }
        if (excludedAccounts == null || !excludedAccounts.familyFolioSuffixes().contains(s)) {
            return appliedEmpty(s);
        }
        return executeReversal(userId, s);
    }

    private Plan executeReversal(Long userId, String s) {
        Plan plan = dryRun(userId, s);
        if (plan.assumedOpenings().isEmpty()) {
            return appliedEmpty(plan.suffix());
        }

        // Flush any pending JPA state before issuing native JDBC deletes so Hibernate does not
        // try to update rows after JDBC removes them.
        if (entityManager != null) {
            entityManager.flush();
        }

        // 1. Delete reinvestment links, reinvestments, and MF redemption rows for reversed sales.
        List<Long> redemptionIds = plan.redemptions().stream().map(Redemption::id).toList();
        if (!redemptionIds.isEmpty()) {
            var rp = new MapSqlParameterSource("rids", redemptionIds);
            jdbc.update("DELETE FROM reinvestment_funding_links WHERE redemption_id IN (:rids)", rp);
            jdbc.update("DELETE FROM reinvestments WHERE redemption_id IN (:rids)", rp);
            jdbc.update("DELETE FROM mf_redemptions WHERE id IN (:rids)", rp);
        }

        // 2. Delete lot consumptions and restore units to user-owned lots that were consumed.
        if (!plan.consumptionsRemoved().isEmpty()) {
            jdbc.update("DELETE FROM lot_consumptions WHERE id IN (:cids)",
                new MapSqlParameterSource("cids", plan.consumptionsRemoved()));
        }
        List<Long> removeLotIds = new ArrayList<>();
        for (LotChange lc : plan.lots()) {
            if ("RESTORE".equals(lc.action())) {
                jdbc.update("UPDATE investment_lots SET remaining_units = remaining_units + :units, updated_at = CURRENT_TIMESTAMP WHERE id = :id",
                    new MapSqlParameterSource("units", lc.units()).addValue("id", lc.lotId()));
            } else if ("REMOVE".equals(lc.action())) {
                removeLotIds.add(lc.lotId());
            }
        }
        if (!removeLotIds.isEmpty()) {
            jdbc.update("DELETE FROM investment_lots WHERE id IN (:lids)",
                new MapSqlParameterSource("lids", removeLotIds));
        }

        // 3. Delete reversed sale and assumed-opening transactions.
        List<Long> txnIds = new ArrayList<>();
        plan.sales().forEach(t -> txnIds.add(t.id()));
        plan.assumedOpenings().forEach(t -> txnIds.add(t.id()));
        if (!txnIds.isEmpty()) {
            jdbc.update("DELETE FROM transactions WHERE id IN (:tids)",
                new MapSqlParameterSource("tids", txnIds));
        }

        // 4. Recompute every affected holding's quantity, average cost, and FIFO lots from the cleaned ledger.
        if (entityManager != null) {
            entityManager.clear();
        }
        Set<Long> affectedHoldings = new LinkedHashSet<>();
        plan.assumedOpenings().forEach(t -> affectedHoldings.add(t.holdingId()));
        plan.sales().forEach(t -> affectedHoldings.add(t.holdingId()));
        for (Long holdingId : affectedHoldings) {
            if (portfolioService != null) {
                portfolioService.recomputeHoldingLedger(holdingId);
            }
        }

        // 5. Mark reversed MF ledger events as non-user folio reversals.
        for (Long eventId : plan.ledgerEvents()) {
            events.findById(eventId).ifPresent(e -> {
                e.setState(EventState.RESOLVED);
                e.setReason("Reversed: folio ending " + s + " removed from app.mf.own-folio-suffixes (non-user folio).");
                e.setLastSeenAt(LocalDateTime.now());
                events.save(e);
            });
        }

        // 6. Reclassify family-account / non-user payout credits out of the user's income.
        Set<Long> incomeIdsToRemove = new LinkedHashSet<>();
        for (Credit c : plan.credits()) {
            incomeIdsToRemove.addAll(c.incomeIds());
            events.findById(c.eventId()).ifPresent(e -> {
                e.setState(EventState.RESOLVED);
                e.setReason("Reclassified out of income: ₹" + c.amount().setScale(2, RoundingMode.HALF_UP).toPlainString()
                    + " credit for non-user folio ending " + s
                    + (c.accountTail() != null ? " (account ending " + c.accountTail() + ")" : "") + ".");
                e.setLastSeenAt(LocalDateTime.now());
                events.save(e);
            });
        }
        if (!incomeIdsToRemove.isEmpty()) {
            jdbc.update("DELETE FROM incomes WHERE user_id = :uid AND id IN (:iids)",
                new MapSqlParameterSource("uid", userId).addValue("iids", incomeIdsToRemove));
        }

        log.info("Applied own-folio reversal for user {} suffix {}: removed {} openings, {} sales, {} redemptions, reclassified {} income rows",
            userId, s, plan.assumedOpenings().size(), plan.sales().size(), plan.redemptions().size(), incomeIdsToRemove.size());

        return new Plan(plan.suffix(), false, plan.assumedOpenings(), plan.sales(), plan.lots(),
            plan.consumptionsRemoved(), plan.redemptions(), plan.holdingsLeftEmpty(), plan.ledgerEvents(),
            plan.credits(), plan.addressees(), plan.realizedGainReversed(), plan.incomeReclassified(),
            plan.netUnitsBySymbol());
    }

    private static String normalizeSuffix(String suffix) {
        String s = suffix == null ? "" : suffix.replaceAll("\\D", "");
        if (s.length() < 3) throw new IllegalArgumentException("suffix needs at least 3 digits");
        return s;
    }

    private static Plan appliedEmpty(String s) {
        return new Plan(s, false, List.of(), List.of(), List.of(), List.of(), List.of(), List.of(),
            List.of(), List.of(), List.of(), BigDecimal.ZERO, BigDecimal.ZERO, Map.of());
    }

    private static Txn txn(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new Txn(rs.getLong(1), rs.getString(2), rs.getLong(3), rs.getString(4), rs.getBigDecimal(5),
            rs.getBigDecimal(6), rs.getDate(7).toLocalDate(), rs.getString(8));
    }

    private static Plan empty(String s) {
        return new Plan(s, true, List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of(),
            List.of(), BigDecimal.ZERO, BigDecimal.ZERO, Map.of());
    }
}
