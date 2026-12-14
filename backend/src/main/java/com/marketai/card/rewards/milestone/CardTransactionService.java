package com.marketai.card.rewards.milestone;

import com.marketai.card.entity.CardStatementLine;
import com.marketai.card.entity.CreditCard;
import com.marketai.card.rewards.repo.RewardStatementLineRepository;
import com.marketai.expense.entity.Expense;
import com.marketai.expense.repository.ExpenseRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.*;
import java.util.regex.Pattern;

/**
 * Builds a card's transaction ledger from what is recorded: expenses paid with the card (by the last
 * four digits in the payment method, or claimed by one of the card's statement lines) and statement
 * lines that never became an expense. A statement line already represented by an expense is counted
 * once. Refunds net against spend; payments, reward credits and fee reversals are not refunds.
 */
@Service
@RequiredArgsConstructor
public class CardTransactionService {

    private final ExpenseRepository expenses;
    private final RewardStatementLineRepository lines;

    /** The ledger of {@code card} between the two dates, both inclusive, oldest first. */
    public List<CardTxn> ledger(Long userId, CreditCard card, LocalDate from, LocalDate to) {
        List<CardStatementLine> cardLines = lines.inRange(userId, card.getId(), from, to);
        Map<Long, Expense> byId = new LinkedHashMap<>();
        Pattern last4 = lastFourPattern(card.getLastFour());
        if (last4 != null) {
            for (Expense e : expenses.findByUserIdAndExpenseDateBetweenOrderByExpenseDateDesc(userId, from, to)) {
                if (e.getPaymentMethod() != null && last4.matcher(e.getPaymentMethod()).find()) byId.put(e.getId(), e);
            }
        }
        Set<Long> claimed = new HashSet<>();
        for (CardStatementLine l : cardLines) if (l.getMatchedExpenseId() != null) claimed.add(l.getMatchedExpenseId());
        claimed.removeAll(byId.keySet());
        if (!claimed.isEmpty()) {
            for (Expense e : expenses.findByIdInAndUserId(claimed, userId)) {
                if (!e.getExpenseDate().isBefore(from) && !e.getExpenseDate().isAfter(to)) byId.put(e.getId(), e);
            }
        }
        return assemble(new ArrayList<>(byId.values()), cardLines);
    }

    /** Merges expenses and statement lines into one deduplicated, classified ledger. Pure, for tests. */
    static List<CardTxn> assemble(List<Expense> expenseRows, List<CardStatementLine> statementLines) {
        List<CardTxn> out = new ArrayList<>();
        Map<String, Integer> booked = new HashMap<>();
        for (Expense e : expenseRows) {
            if (e.getAmount() == null || e.getAmount().signum() == 0) continue;
            if (e.getCategory() != null && !e.getCategory().isSpending()) continue;
            String text = join(e.getMerchant(), e.getDescription());
            out.add(new CardTxn(e.getExpenseDate(), e.getAmount(), TxnClassifier.kind(e.getCategory(), text),
                TxnClassifier.category(e.getCategory(), e.getMerchant(), text), e.getMerchant(), text, null, false));
            booked.merge(key(e.getExpenseDate(), e.getAmount()), 1, Integer::sum);
        }
        for (CardStatementLine l : statementLines) {
            if (l.getTxnDate() == null || l.getAmount() == null || l.getAmount().signum() == 0) continue;
            String text = join(l.getMerchant(), l.getEvidence());
            if (l.isDebit()) {
                if (l.getStatus() != CardStatementLine.Status.MISSING && l.getStatus() != CardStatementLine.Status.IGNORED) continue;
                BigDecimal amount = l.getAmount().abs();
                String k = key(l.getTxnDate(), amount);
                Integer seen = booked.get(k);
                if (seen != null && seen > 0) {
                    booked.put(k, seen - 1);
                    continue;
                }
                out.add(new CardTxn(l.getTxnDate(), amount, TxnClassifier.kind(null, text),
                    TxnClassifier.lineCategory(l.getCategory(), l.getMerchant()), l.getMerchant(), text, null, true));
            } else if (TxnClassifier.isPurchaseRefund(text)) {
                BigDecimal amount = l.getAmount().abs().negate();
                String k = key(l.getTxnDate(), amount);
                Integer seen = booked.get(k);
                if (seen != null && seen > 0) {
                    booked.put(k, seen - 1);
                    continue;
                }
                out.add(new CardTxn(l.getTxnDate(), amount, TxnClassifier.kind(null, text),
                    TxnClassifier.lineCategory(l.getCategory(), l.getMerchant()), l.getMerchant(), text, null, true));
            }
        }
        out.sort(Comparator.comparing(CardTxn::date));
        return out;
    }

    private static Pattern lastFourPattern(String lastFour) {
        if (lastFour == null || !lastFour.matches("\\d{4}")) return null;
        return Pattern.compile("(?<!\\d)" + lastFour + "(?!\\d)");
    }

    private static String key(LocalDate d, BigDecimal amount) { return d + "|" + amount.setScale(2, java.math.RoundingMode.HALF_UP); }

    private static String join(String a, String b) {
        String x = a == null ? "" : a.trim();
        String y = b == null ? "" : b.trim();
        return (x + " " + y).trim();
    }
}
