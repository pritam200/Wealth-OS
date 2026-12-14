package com.marketai.charges.service;

import com.marketai.card.entity.CreditCard;
import com.marketai.charges.domain.ChargeCategory;
import com.marketai.charges.domain.ChargeSourceType;
import com.marketai.dataplatform.domain.TransactionType;
import com.marketai.dataplatform.domain.TxnStatus;
import com.marketai.expense.entity.ExpenseCategory;
import com.marketai.statement.domain.LinkedEntityType;
import com.marketai.statement.service.StatementClassifier;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.*;

/**
 * Reads the user's own records for lines that may be bank or institution charges: expenses, card
 * statement lines, bank-statement rows in the ledger and the charges booked on broker trades. Each
 * line is run through {@link ChargeClassifier}; lines that are not charges are dropped here. Nothing
 * is written and every query is scoped to the user.
 */
@Component
public class ChargeSourceReader {

    private static final int LINK_CAP = 40;

    @PersistenceContext
    private EntityManager em;

    @Transactional(readOnly = true)
    public List<ChargeCandidate> read(Long userId, Collection<CreditCard> cards) {
        List<ChargeCandidate> out = new ArrayList<>();
        readExpenses(userId, cards, out);
        readCardLines(userId, cards, out);
        readLedger(userId, out);
        readTradeCharges(userId, out);
        return out;
    }

    /** The earliest date of any expense, card line or ledger row: how far back the user's records go. */
    @Transactional(readOnly = true)
    public LocalDate historyStart(Long userId) {
        LocalDate best = null;
        for (String q : List.of(
            "select min(e.expenseDate) from Expense e where e.userId = :u",
            "select min(l.txnDate) from CardStatementLine l where l.userId = :u",
            "select min(t.transactionDate) from CanonicalTransaction t where t.userId = :u")) {
            LocalDate d = em.createQuery(q, LocalDate.class).setParameter("u", userId).getSingleResult();
            if (d != null && (best == null || d.isBefore(best))) best = d;
        }
        return best;
    }

    // ------------------------------------------------------------------ expenses

    private void readExpenses(Long userId, Collection<CreditCard> cards, List<ChargeCandidate> out) {
        List<Object[]> rows = em.createQuery(
            "select e.id, e.description, e.merchant, e.note, e.amount, e.category, e.expenseDate "
                + "from Expense e where e.userId = :u and e.refundOfExpenseId is null and e.amount > 0", Object[].class)
            .setParameter("u", userId).getResultList();
        for (Object[] r : rows) {
            String text = join((String) r[1], (String) r[2], (String) r[3]);
            boolean hint = r[5] == ExpenseCategory.BANK_CHARGES;
            Optional<ChargeClassifier.Match> m = ChargeClassifier.classify(text, ChargeClassifier.Origin.EXPENSE, hint);
            if (m.isEmpty()) continue;
            ChargeCandidate c = base(ChargeSourceType.EXPENSE, (Long) r[0], (LocalDate) r[6], (BigDecimal) r[4], text, m.get());
            c.institution = StatementClassifier.institutionOf(null, null, text, null);
            c.accountMask = StatementClassifier.maskOf(text);
            attachCard(c, cards);
            c.linkRefs.add(new ChargeCandidate.LinkRef(LinkedEntityType.EXPENSE, c.sourceId));
            out.add(c);
        }
    }

    // ------------------------------------------------------------------ card statement lines

    private void readCardLines(Long userId, Collection<CreditCard> cards, List<ChargeCandidate> out) {
        Map<Long, CreditCard> byId = new HashMap<>();
        for (CreditCard c : cards) byId.put(c.getId(), c);
        List<Object[]> rows = em.createQuery(
            "select l.id, l.merchant, l.amount, l.txnDate, l.cardId, l.matchedExpenseId from CardStatementLine l "
                + "where l.userId = :u and l.debit = true and l.amount > 0", Object[].class)
            .setParameter("u", userId).getResultList();
        for (Object[] r : rows) {
            String text = join((String) r[1]);
            Optional<ChargeClassifier.Match> m = ChargeClassifier.classify(text, ChargeClassifier.Origin.CARD_LINE, false);
            if (m.isEmpty() || r[3] == null) continue;
            ChargeCandidate c = base(ChargeSourceType.CARD_LINE, (Long) r[0], (LocalDate) r[3], (BigDecimal) r[2], text, m.get());
            c.matchedExpenseId = (Long) r[5];
            CreditCard card = r[4] == null ? null : byId.get((Long) r[4]);
            if (card != null) useCard(c, card);
            c.linkRefs.add(new ChargeCandidate.LinkRef(LinkedEntityType.CARD_STATEMENT_LINE, c.sourceId));
            out.add(c);
        }
    }

    // ------------------------------------------------------------------ ledger rows

    private void readLedger(Long userId, List<ChargeCandidate> out) {
        List<com.marketai.dataplatform.domain.CanonicalTransaction> bank = em.createQuery(
            "select t from CanonicalTransaction t where t.userId = :u and t.status in :st and t.transactionType in :types",
            com.marketai.dataplatform.domain.CanonicalTransaction.class)
            .setParameter("u", userId)
            .setParameter("st", List.of(TxnStatus.PENDING_RECONCILIATION, TxnStatus.CONFIRMED))
            .setParameter("types", List.of(TransactionType.FEE, TransactionType.TAX, TransactionType.DEBIT,
                TransactionType.WITHDRAWAL, TransactionType.OTHER))
            .getResultList();
        List<com.marketai.dataplatform.domain.CanonicalTransaction> trades = em.createQuery(
            "select t from CanonicalTransaction t where t.userId = :u and t.status in :st and t.transactionType in :types "
                + "and t.legacyTransactionId is null and (t.fees > 0 or t.taxes > 0)",
            com.marketai.dataplatform.domain.CanonicalTransaction.class)
            .setParameter("u", userId)
            .setParameter("st", List.of(TxnStatus.PENDING_RECONCILIATION, TxnStatus.CONFIRMED))
            .setParameter("types", List.of(TransactionType.BUY, TransactionType.SELL))
            .getResultList();

        Set<Long> accountIds = new HashSet<>();
        bank.forEach(t -> accountIds.add(t.getAccountId()));
        trades.forEach(t -> accountIds.add(t.getAccountId()));
        Map<Long, com.marketai.dataplatform.domain.FinancialAccount> accounts = new HashMap<>();
        if (!accountIds.isEmpty()) {
            em.createQuery("select a from FinancialAccount a where a.id in :ids and a.ownerUserId = :u",
                    com.marketai.dataplatform.domain.FinancialAccount.class)
                .setParameter("ids", accountIds).setParameter("u", userId).getResultList()
                .forEach(a -> accounts.put(a.getId(), a));
        }

        for (var t : bank) {
            String text = join(t.getNotes(), t.getSourceReference());
            boolean feeType = t.getTransactionType() == TransactionType.FEE || t.getTransactionType() == TransactionType.TAX;
            ChargeClassifier.Origin origin = feeType && t.getAssetId() != null
                ? ChargeClassifier.Origin.BROKER : ChargeClassifier.Origin.BANK_ROW;
            Optional<ChargeClassifier.Match> m = ChargeClassifier.classify(text, origin, false);
            if (m.isEmpty() && t.getTransactionType() == TransactionType.FEE) {
                m = Optional.of(t.getAssetId() != null
                    ? new ChargeClassifier.Match(ChargeCategory.BROKERAGE_STATUTORY, "ledger.fee-on-holding",
                        "recorded as a fee on a holding", 0.8, false)
                    : new ChargeClassifier.Match(ChargeCategory.OTHER_BANK_DEDUCTION, "ledger.fee-type",
                        "recorded as a fee in the ledger", 0.75, false));
            } else if (m.isEmpty() && t.getTransactionType() == TransactionType.TAX && t.getAssetId() != null) {
                m = Optional.of(new ChargeClassifier.Match(ChargeCategory.BROKERAGE_STATUTORY, "ledger.tax-on-holding",
                    "recorded as a tax or levy on a holding", 0.8, false));
            }
            if (m.isEmpty()) continue;
            BigDecimal amount = firstPositive(t.getGrossAmount(), t.getNetAmount(), t.getFees(), t.getTaxes());
            if (amount == null) continue;
            ChargeCandidate c = base(ChargeSourceType.CANONICAL, t.getId(), t.getTransactionDate(), amount, text, m.get());
            useAccount(c, accounts.get(t.getAccountId()));
            c.linkRefs.add(new ChargeCandidate.LinkRef(LinkedEntityType.CANONICAL_TRANSACTION, t.getId()));
            out.add(c);
        }

        for (var t : trades) {
            BigDecimal amount = nz(t.getFees()).add(nz(t.getTaxes()));
            if (amount.signum() <= 0) continue;
            String text = "brokerage and statutory charges on " + t.getTransactionType().name().toLowerCase(Locale.ROOT);
            ChargeCandidate c = base(ChargeSourceType.CANONICAL, t.getId(), t.getTransactionDate(), amount, text,
                new ChargeClassifier.Match(ChargeCategory.BROKERAGE_STATUTORY, "ledger.trade-fees",
                    "fees and taxes recorded on the trade", 0.9, false));
            useAccount(c, accounts.get(t.getAccountId()));
            c.linkRefs.add(new ChargeCandidate.LinkRef(LinkedEntityType.CANONICAL_TRANSACTION, t.getId()));
            out.add(c);
        }
    }

    // ------------------------------------------------------------------ broker trades

    /** Brokerage and statutory charges booked on portfolio trades, summed per portfolio and day. */
    private void readTradeCharges(Long userId, List<ChargeCandidate> out) {
        List<Object[]> rows = em.createQuery(
            "select t.id, t.charges, t.transactionDate, h.broker, p.id, p.name "
                + "from com.marketai.portfolio.entity.Transaction t join t.holding h join h.portfolio p "
                + "where p.user.id = :u and t.charges > 0", Object[].class)
            .setParameter("u", userId).getResultList();
        Map<String, ChargeCandidate> byDay = new LinkedHashMap<>();
        Map<String, Integer> trades = new HashMap<>();
        for (Object[] r : rows) {
            Long portfolioId = (Long) r[4];
            LocalDate date = (LocalDate) r[2];
            String key = portfolioId + "#" + date;
            ChargeCandidate c = byDay.get(key);
            if (c == null) {
                c = base(ChargeSourceType.PORTFOLIO_TXN, portfolioId * 1_000_000L + date.toEpochDay(), date, BigDecimal.ZERO,
                    "brokerage and statutory charges",
                    new ChargeClassifier.Match(ChargeCategory.BROKERAGE_STATUTORY, "portfolio.trade-charges",
                        "charges recorded on the trades of the day", 1.0, false));
                String broker = r[3] == null || ((String) r[3]).isBlank() ? (String) r[5] : (String) r[3];
                c.institution = broker;
                c.accountLabel = broker;
                byDay.put(key, c);
            }
            c.amount = c.amount.add((BigDecimal) r[1]);
            trades.merge(key, 1, Integer::sum);
            if (c.linkRefs.size() < LINK_CAP) {
                c.linkRefs.add(new ChargeCandidate.LinkRef(LinkedEntityType.PORTFOLIO_TRANSACTION, (Long) r[0]));
            }
        }
        for (Map.Entry<String, ChargeCandidate> e : byDay.entrySet()) {
            ChargeCandidate c = e.getValue();
            int n = trades.get(e.getKey());
            c.description = "Brokerage and statutory charges on " + n + " trade" + (n == 1 ? "" : "s");
            c.patternKey = "BROKERAGE AND STATUTORY CHARGES";
            out.add(c);
        }
    }

    // ------------------------------------------------------------------ helpers

    private static ChargeCandidate base(ChargeSourceType type, Long id, LocalDate date, BigDecimal amount, String text,
                                        ChargeClassifier.Match m) {
        ChargeCandidate c = new ChargeCandidate();
        c.sourceType = type;
        c.sourceId = id;
        c.date = date;
        c.amount = amount == null ? BigDecimal.ZERO : amount.abs();
        c.description = text == null ? "" : text.length() > 480 ? text.substring(0, 480) : text;
        c.category = m.category();
        c.ruleId = m.ruleId();
        c.evidence = m.evidence();
        c.confidence = m.confidence();
        c.gstLine = m.gstLine();
        c.patternKey = ChargeClassifier.patternKey(text);
        return c;
    }

    private static void useCard(ChargeCandidate c, CreditCard card) {
        c.cardId = card.getId();
        c.institution = card.getIssuer();
        c.accountMask = card.getLastFour();
        c.accountLabel = label(card.getName() == null ? card.getIssuer() : card.getName(), card.getLastFour());
        c.accountKnown = true;
    }

    private static void attachCard(ChargeCandidate c, Collection<CreditCard> cards) {
        if (c.accountMask == null || c.accountMask.isBlank()) return;
        List<CreditCard> hits = cards.stream().filter(k -> c.accountMask.equals(k.getLastFour())).toList();
        if (hits.size() > 1 && c.institution != null) {
            hits = hits.stream().filter(k -> ChargeCandidate.instKey(k.getIssuer()).equals(ChargeCandidate.instKey(c.institution))).toList();
        }
        if (hits.size() == 1) useCard(c, hits.get(0));
    }

    private static void useAccount(ChargeCandidate c, com.marketai.dataplatform.domain.FinancialAccount a) {
        if (a == null) return;
        c.institution = a.getInstitution();
        c.accountMask = a.getMaskedNumber() == null ? null : StatementClassifier.maskNumber(a.getMaskedNumber());
        c.accountLabel = a.getDisplayName() != null && !a.getDisplayName().isBlank()
            ? a.getDisplayName() : label(a.getInstitution(), c.accountMask);
        c.accountKnown = true;
    }

    static String label(String name, String mask) {
        String n = name == null || name.isBlank() ? "Unknown account" : name.trim();
        return mask == null || mask.isBlank() ? n : n + " ••" + mask;
    }

    private static String join(String... parts) {
        StringBuilder sb = new StringBuilder();
        for (String p : parts) {
            if (p == null || p.isBlank()) continue;
            if (sb.length() > 0) sb.append(' ');
            sb.append(p.trim());
        }
        return sb.toString();
    }

    private static BigDecimal firstPositive(BigDecimal... values) {
        for (BigDecimal v : values) if (v != null && v.signum() != 0) return v.abs();
        return null;
    }

    private static BigDecimal nz(BigDecimal v) { return v == null ? BigDecimal.ZERO : v; }
}
