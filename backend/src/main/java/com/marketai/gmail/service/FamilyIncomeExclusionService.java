package com.marketai.gmail.service;

import com.marketai.gmail.holder.HolderRole;
import com.marketai.gmail.holder.LockedStatementHolderService;
import com.marketai.gmail.holder.StatementHolderDetector;
import com.marketai.gmail.ledger.EmailFinancialEvent;
import com.marketai.gmail.ledger.EmailFinancialEventRepository;
import com.marketai.gmail.ledger.EventState;
import com.marketai.income.repository.IncomeRepository;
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
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Takes credits to a family member's account out of the user's income, idempotently, at startup.
 *
 * <p>Mail read before the user excluded its sender (a parent's bank alerts) was imported as the user's
 * income, and excluding the sender later only stops new mail. An income row is a family member's when
 * the email it came from was sent from an excluded address, is on an account those exclusions name, or
 * is addressed by name to someone other than the user. The row is removed and the ledger event that
 * booked it carries the reason, so it is neither counted nor re-imported. Rows with no such evidence —
 * a statement line whose payer is unknown, for instance — are left alone.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class FamilyIncomeExclusionService {

    static final String REASON_PREFIX = "Excluded from income: ";

    public record Excluded(long incomeId, LocalDate date, BigDecimal amount, String sourceEmailId, String why) {}

    private final NamedParameterJdbcTemplate jdbc;
    private final EmailFinancialEventRepository events;
    private final ExcludedAccounts excludedAccounts;
    private final IncomeRepository incomes;

    @Autowired(required = false)
    private LockedStatementHolderService holders;

    @Value("${app.income.family-exclusion.auto-apply:true}")
    private boolean autoApply = true;

    /** The income rows that are a family member's credits, with why; writes nothing. */
    @Transactional(readOnly = true)
    public List<Excluded> plan(Long userId) {
        if (userId == null) return List.of();
        ExcludedAccounts.Scope scope = excludedAccounts.scope(userId);
        StatementHolderDetector.Profile profile = holders != null ? holders.profile(userId) : null;
        if (!scope.any() && (profile == null || profile.userName() == null)) return List.of();

        List<Map<String, Object>> rows = jdbc.queryForList("""
            SELECT i.id, i.income_date, i.amount, i.source_email_id, pe.sender
            FROM incomes i LEFT JOIN processed_emails pe ON pe.user_id = i.user_id AND pe.gmail_message_id = i.source_email_id
            WHERE i.user_id = :uid AND i.source_email_id IS NOT NULL ORDER BY i.id""",
            new MapSqlParameterSource("uid", userId));

        Map<String, String> verdictByEmail = new LinkedHashMap<>();
        List<Excluded> out = new ArrayList<>();
        for (Map<String, Object> r : rows) {
            String mid = (String) r.get("source_email_id");
            String sender = (String) r.get("sender");
            String why = verdictByEmail.computeIfAbsent(mid, m -> familyEvidence(userId, m, sender, scope, profile));
            if (why.isEmpty()) continue;
            Object d = r.get("income_date");
            LocalDate date = d instanceof java.sql.Date sd ? sd.toLocalDate() : d instanceof LocalDate ld ? ld : null;
            out.add(new Excluded(((Number) r.get("id")).longValue(), date, (BigDecimal) r.get("amount"), mid, why));
        }
        return out;
    }

    /** Removes the planned rows and records why on their ledger events. A second run finds nothing to do. */
    @Transactional
    public List<Excluded> apply(Long userId) {
        if (!autoApply) return List.of();
        List<Excluded> plan = plan(userId);
        if (plan.isEmpty()) return plan;
        for (Excluded x : plan) {
            for (EmailFinancialEvent e : events.findByUserIdAndGmailMessageIdOrderByIdAsc(userId, x.sourceEmailId())) {
                if (e.getEventType() == null || !e.getEventType().toUpperCase().contains("CREDIT")) continue;
                if (e.getReason() != null && e.getReason().startsWith(REASON_PREFIX)) continue;
                e.setState(EventState.RESOLVED);
                e.setReason(REASON_PREFIX + "₹" + x.amount().setScale(2, RoundingMode.HALF_UP).toPlainString()
                    + " on " + x.date() + " is a family member's credit (" + x.why() + "); income #" + x.incomeId()
                    + " removed so it is not counted as yours.");
                e.setLastSeenAt(LocalDateTime.now());
                events.save(e);
            }
        }
        for (Excluded x : plan) {
            incomes.findById(x.incomeId()).filter(i -> userId.equals(i.getUserId())).ifPresent(incomes::delete);
        }
        BigDecimal total = plan.stream().map(Excluded::amount).reduce(BigDecimal.ZERO, BigDecimal::add);
        log.info("Family income exclusion for user {}: removed {} income row(s) totalling ₹{}: {}",
            userId, plan.size(), total.toPlainString(), plan.stream().map(x -> "#" + x.incomeId()).toList());
        return plan;
    }

    /** Why the email is a family member's, or "" when nothing in it says so. */
    private String familyEvidence(Long userId, String gmailMessageId, String sender,
                                  ExcludedAccounts.Scope scope, StatementHolderDetector.Profile profile) {
        if (scope.coversSender(sender)) return "sent from an address you excluded";
        List<EmailFinancialEvent> evs = events.findByUserIdAndGmailMessageIdOrderByIdAsc(userId, gmailMessageId);
        for (EmailFinancialEvent e : evs) {
            if (e.getEventType() == null || !e.getEventType().toUpperCase().contains("CREDIT")) continue;
            String tail = ExcludedAccounts.tailOf(e);
            if (tail != null && scope.accountTails().contains(tail)) return "account ending " + tail + " is a family account";
        }
        if (holders != null && profile != null) {
            String body = holders.storedBody(userId, gmailMessageId).orElse(null);
            if (body != null) {
                StatementHolderDetector.Detection d = StatementHolderDetector.detect(
                    new StatementHolderDetector.Input(sender, null, null, body), profile);
                if (d.role() == HolderRole.FAMILY && d.addressee() != null) {
                    return "addressed to " + d.firstName() + ", not to you";
                }
            }
        }
        return "";
    }
}
