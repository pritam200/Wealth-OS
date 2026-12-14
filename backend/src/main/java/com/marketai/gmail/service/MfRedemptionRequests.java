package com.marketai.gmail.service;

import com.marketai.gmail.ledger.EmailFinancialEvent;
import com.marketai.gmail.ledger.EmailFinancialEventRepository;
import com.marketai.gmail.ledger.EventState;
import com.marketai.mf.service.HeldFundResolver;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

/**
 * Mutual fund redemption requests that state neither units nor an amount ("Transaction Initiated
 * 06-Nov-2026", "your redemption is being processed"). Nothing can be booked from one, but it must
 * not vanish either: the fund's units are gone from the day it is processed, and the proceeds reach
 * the bank days later. The request is kept as a ledger event (fund, folio, date) that is completed
 * by whichever arrives first — a confirmation with units or an amount, or the bank's credit
 * narrated as a redemption.
 *
 * <p>No table of its own: the {@link EmailFinancialEvent} written for the request <em>is</em> the
 * pending record, recognised by {@link #PENDING_PREFIX}. Completing it rewrites its reason, so a
 * request that was settled is never offered again and the audit trail says how it was settled.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class MfRedemptionRequests {

    public static final String PENDING_PREFIX = "Redemption request recorded, awaiting its proceeds";
    /** The wording this replaced; requests read before the change are still recognised. */
    private static final String LEGACY_MARKER = "states neither units nor an amount";
    static final String COMPLETED_PREFIX = "Redemption completed";
    /** A request is matched to proceeds credited up to this many days after it. */
    static final int MAX_DAYS_TO_PROCEEDS = 14;

    private final EmailFinancialEventRepository events;
    private final HeldFundResolver heldFunds;

    /** Written into a request's reason when the notice asked to redeem every unit ("All Free Units"). */
    public static final String ALL_UNITS_MARK = "[all units]";
    private static final java.util.regex.Pattern ALL_UNITS =
        java.util.regex.Pattern.compile("(?i)\\ball\\s+(?:free\\s+|available\\s+)?units\\b|\\bredeem(?:ed|ing)?\\s+all\\b");

    public static String pendingReason(String detail) {
        return PENDING_PREFIX + " — " + detail;
    }

    public static String pendingReason(String detail, String sourceText) {
        return pendingReason(detail) + (statesAllUnits(sourceText) ? " " + ALL_UNITS_MARK : "");
    }

    public static boolean statesAllUnits(String text) {
        return text != null && ALL_UNITS.matcher(text).find();
    }

    /** Whether the request asked for every unit of the scheme in its folio. */
    public static boolean impliesAllUnits(EmailFinancialEvent e) {
        return e != null && ((e.getReason() != null && e.getReason().contains(ALL_UNITS_MARK)) || statesAllUnits(e.getEvidence()));
    }

    public static boolean isPending(EmailFinancialEvent e) {
        if (e == null || e.getAmount() != null || e.getReason() == null) return false;
        return e.getReason().startsWith(PENDING_PREFIX) || e.getReason().contains(LEGACY_MARKER);
    }

    /** The open request for the holding made up to {@link #MAX_DAYS_TO_PROCEEDS} days before {@code creditDate}. */
    public Optional<EmailFinancialEvent> findOpenRequest(Long userId, Long holdingId, LocalDate creditDate) {
        if (userId == null || holdingId == null || creditDate == null) return Optional.empty();
        List<EmailFinancialEvent> candidates = events.findByUserIdAndEventTypeAndEventDateBetweenOrderByEventDateDescIdDesc(
            userId, "MF/REDEMPTION", creditDate.minusDays(MAX_DAYS_TO_PROCEEDS), creditDate);
        for (EmailFinancialEvent e : candidates) {
            if (!isPending(e) || e.getInstrument() == null) continue;
            Optional<HeldFundResolver.Held> held = heldFunds.find(userId, e.getInstrument(), e.getAccount(), null);
            if (held.isPresent() && held.get().holding().getId().equals(holdingId)) return Optional.of(e);
        }
        return Optional.empty();
    }

    /** Every request still waiting, oldest first — for the reconciliation report. */
    public List<EmailFinancialEvent> openRequests(Long userId) {
        return events.findByUserIdAndEventTypeOrderByEventDateDescIdDesc(userId, "MF/REDEMPTION").stream()
            .filter(MfRedemptionRequests::isPending)
            .sorted(java.util.Comparator.comparing(EmailFinancialEvent::getEventDate,
                java.util.Comparator.nullsLast(java.util.Comparator.naturalOrder())))
            .toList();
    }

    /** Marks every open request for the holding up to {@code date} as settled by a booked redemption. */
    public int completeFor(Long userId, Long holdingId, LocalDate date, BigDecimal units, BigDecimal amount, String how) {
        if (userId == null || holdingId == null || date == null) return 0;
        int closed = 0;
        for (EmailFinancialEvent e : events.findByUserIdAndEventTypeAndEventDateBetweenOrderByEventDateDescIdDesc(
                userId, "MF/REDEMPTION", date.minusDays(MAX_DAYS_TO_PROCEEDS), date.plusDays(1))) {
            if (!isPending(e) || e.getInstrument() == null) continue;
            Optional<HeldFundResolver.Held> held = heldFunds.find(userId, e.getInstrument(), e.getAccount(), null);
            if (held.isEmpty() || !held.get().holding().getId().equals(holdingId)) continue;
            e.setReason(COMPLETED_PREFIX + ": " + how + " — " + (units != null ? units.stripTrailingZeros().toPlainString() + " units" : "units")
                + (amount != null ? ", ₹" + amount.stripTrailingZeros().toPlainString() : "") + " booked on " + date + ".");
            e.setState(EventState.RESOLVED);
            e.setLastSeenAt(LocalDateTime.now());
            events.save(e);
            closed++;
        }
        return closed;
    }
}
