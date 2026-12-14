package com.marketai.reconciliation.check;

import com.marketai.gmail.ledger.EmailFinancialEvent;
import com.marketai.gmail.ledger.EmailFinancialEventRepository;
import com.marketai.gmail.service.MfRedemptionRequests;
import com.marketai.portfolio.entity.Transaction;
import com.marketai.portfolio.repository.TransactionRepository;
import com.marketai.reconciliation.dto.ReconciliationIssue;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Money a fund house paid into the bank that no mutual fund sale accounts for.
 *
 * <p>A redemption is two records: the units leave the portfolio and the proceeds reach the bank. A
 * credit narrated as an AMC, RTA or redemption with no sale of about that amount near its date means
 * the units are still in the portfolio while the cash they became is already spent — the fund is
 * overstated by the whole payout. The same applies to a redemption <em>request</em> that is still
 * waiting for its proceeds long after they should have arrived.
 *
 * <p>Reports only; the repair routine ({@code /api/mf/repair/dry-run}) shows what would be booked.
 */
@Component
@RequiredArgsConstructor
public class UnmatchedAmcCreditCheck implements ReconciliationCheck {

    private static final int WINDOW_DAYS = 365;
    private static final int MATCH_DAYS = 12;
    private static final int STALE_REQUEST_DAYS = 14;
    private static final BigDecimal TOLERANCE = new BigDecimal("0.05");
    private static final BigDecimal MATERIALITY = new BigDecimal("1000");
    static final Pattern AMC_CREDIT = Pattern.compile(
        "(?i)(mutual\\s*fund|\\bamc\\b|\\bcams\\b|\\bkfin(tech)?\\b|\\bmf\\s+redemption|redemption\\s+(new\\s+a/c|proceeds|payout))");
    /** Bank debit / OTM SIP outflow alerts that an older model pass misclassified as MF/REDEMPTION. */
    private static final Pattern BANK_DEBIT_EVIDENCE = Pattern.compile(
        "(?i)\\b(has\\s+been\\s+debited|debited\\s+from|auto[-\\s]?debit|ach\\s+d-|\\botm\\s*/|\\botm\\b[^\\n]{0,40}debited)");

    private final EmailFinancialEventRepository events;
    private final TransactionRepository transactions;
    private final MfRedemptionRequests requests;

    @Override public String id() { return "MF_AMC_CREDIT_WITHOUT_SELL"; }
    @Override public String domain() { return "PORTFOLIO"; }
    @Override public String description() {
        return "A credit from a fund house or its registrar with no matching mutual fund sale, which leaves the redeemed "
             + "units in the portfolio after the money has been paid out";
    }

    @Override
    public List<ReconciliationIssue> run(Long userId) {
        LocalDate today = LocalDate.now();
        LocalDate since = today.minusDays(WINDOW_DAYS);
        List<Transaction> sales = transactions.findRecentSales(userId, since.minusDays(MATCH_DAYS));
        List<ReconciliationIssue> issues = new ArrayList<>();
        for (String type : List.of("MF/REDEMPTION", "BANK/CREDIT")) {
            for (EmailFinancialEvent e : events.findByUserIdAndEventTypeAndEventDateBetweenOrderByEventDateDescIdDesc(userId, type, since, today)) {
                if (e.getAmount() == null || e.getAmount().compareTo(MATERIALITY) < 0) continue;
                String text = (e.getMerchant() == null ? "" : e.getMerchant()) + " " + (e.getInstrument() == null ? "" : e.getInstrument())
                    + " " + (e.getEvidence() == null ? "" : e.getEvidence());
                if (!AMC_CREDIT.matcher(text).find()) continue;
                if (isBankDebitEvidence(e.getEvidence())) continue;
                if (hasSale(sales, e)) continue;
                issues.add(ReconciliationIssue.builder().domain(domain()).type(id()).severity("HIGH").referenceId(e.getId())
                    .description("₹" + plain(e.getAmount()) + " was credited on " + e.getEventDate() + " by a fund house ("
                        + (e.getInstrument() != null ? e.getInstrument() : "mutual fund redemption") + "), but no mutual fund sale of about that "
                        + "amount is recorded near that date. The redeemed units are probably still in your portfolio, overstating it by "
                        + "that amount. The repair dry run (/api/mf/repair/dry-run) lists the sale it would book.")
                    .build());
            }
        }
        for (EmailFinancialEvent r : requests.openRequests(userId)) {
            if (r.getEventDate() == null || r.getEventDate().isAfter(today.minusDays(STALE_REQUEST_DAYS))) continue;
            issues.add(ReconciliationIssue.builder().domain(domain()).type(id()).severity("MEDIUM").referenceId(r.getId())
                .description("A redemption of " + (r.getInstrument() != null ? r.getInstrument() : "a fund") + " requested on " + r.getEventDate()
                    + " has stated neither units nor proceeds, and no bank credit or confirmation has completed it in "
                    + STALE_REQUEST_DAYS + " days. The units are still counted as held.")
                .build());
        }
        return issues;
    }

    private static boolean hasSale(List<Transaction> sales, EmailFinancialEvent e) {
        for (Transaction t : sales) {
            if (t.getTransactionDate() == null || t.getQuantity() == null || t.getPrice() == null) continue;
            long days = Math.abs(java.time.temporal.ChronoUnit.DAYS.between(t.getTransactionDate(), e.getEventDate()));
            if (days > MATCH_DAYS) continue;
            BigDecimal value = t.getQuantity().multiply(t.getPrice());
            if (value.subtract(e.getAmount()).abs().compareTo(e.getAmount().multiply(TOLERANCE)) <= 0) return true;
        }
        return false;
    }

    private static boolean isBankDebitEvidence(String evidence) {
        if (evidence == null || evidence.isBlank()) return false;
        String lower = evidence.toLowerCase(java.util.Locale.ROOT);
        return BANK_DEBIT_EVIDENCE.matcher(evidence).find() && !lower.contains("credited");
    }

    private static String plain(BigDecimal v) { return v.stripTrailingZeros().toPlainString(); }
}
