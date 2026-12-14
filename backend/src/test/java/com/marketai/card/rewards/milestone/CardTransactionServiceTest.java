package com.marketai.card.rewards.milestone;

import com.marketai.card.entity.CardStatementLine;
import com.marketai.card.entity.CardStatementLine.Status;
import com.marketai.expense.entity.Expense;
import com.marketai.expense.entity.ExpenseCategory;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class CardTransactionServiceTest {

    private static final LocalDate D = LocalDate.of(2026, 12, 3);

    private static Expense expense(String amount, ExpenseCategory cat, String merchant, String description) {
        return Expense.builder().id((long) (merchant + amount).hashCode()).userId(1L).amount(new BigDecimal(amount)).category(cat)
            .expenseDate(D).merchant(merchant).description(description).build();
    }

    private static CardStatementLine line(String amount, boolean debit, Status status, String merchant) {
        return CardStatementLine.builder().cardId(1L).userId(1L).statementId(1L).txnDate(D).merchant(merchant)
            .amount(new BigDecimal(amount)).debit(debit).status(status).build();
    }

    private static BigDecimal net(List<CardTxn> txns, TxnKind kind) {
        return txns.stream().filter(t -> t.kind() == kind).map(CardTxn::amount).reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    @Test
    @DisplayName("A refund booked as a negative expense nets against the purchase it reverses")
    void expenseRefundNets() {
        List<CardTxn> txns = CardTransactionService.assemble(List.of(
            expense("5000", ExpenseCategory.SHOPPING, "Myntra", "order"),
            expense("-1200", ExpenseCategory.SHOPPING, "Myntra", "refund")), List.of());
        assertThat(net(txns, TxnKind.SPEND)).isEqualByComparingTo("3800");
        assertThat(txns).anyMatch(CardTxn::refund);
    }

    @Test
    @DisplayName("Statement credits: a merchant refund nets, but a bill payment, cashback and a fee reversal do not")
    void creditLinesClassified() {
        List<CardTxn> txns = CardTransactionService.assemble(List.of(), List.of(
            line("2000", true, Status.MISSING, "Amazon"),
            line("500", false, Status.CREDIT, "Amazon refund"),
            line("20000", false, Status.CREDIT, "Payment received - thank you"),
            line("150", false, Status.CREDIT, "Cashback credit"),
            line("590", false, Status.CREDIT, "Annual fee reversal")));
        assertThat(net(txns, TxnKind.SPEND)).isEqualByComparingTo("1500");
        assertThat(txns).hasSize(2);
    }

    @Test
    @DisplayName("A statement line already represented by an expense is counted once; only the unmatched debit is added")
    void statementLineNotDoubleCounted() {
        List<CardTxn> txns = CardTransactionService.assemble(
            List.of(expense("3000", ExpenseCategory.GROCERIES, "BigBasket", "groceries")),
            List.of(line("3000", true, Status.MATCHED, "BigBasket"),
                line("3000", true, Status.MISSING, "BigBasket (booked elsewhere)"),
                line("750", true, Status.MISSING, "Swiggy")));
        assertThat(net(txns, TxnKind.SPEND)).isEqualByComparingTo("3750");
        assertThat(txns).hasSize(2);
    }

    @Test
    @DisplayName("A removed (IGNORED) expense still counts: the spend happened on the card")
    void ignoredLineStillCounts() {
        List<CardTxn> txns = CardTransactionService.assemble(List.of(), List.of(line("900", true, Status.IGNORED, "Zomato")));
        assertThat(net(txns, TxnKind.SPEND)).isEqualByComparingTo("900");
    }

    @Test
    @DisplayName("Fees, ATM cash and EMI are classified apart from purchases; bill payments and investments are not spend")
    void classification() {
        List<CardTxn> txns = CardTransactionService.assemble(List.of(
            expense("590", ExpenseCategory.BANK_CHARGES, "HDFC Bank", "Annual fee"),
            expense("5000", ExpenseCategory.UNCATEGORIZED, "ATM", "Cash withdrawal at ATM"),
            expense("8000", ExpenseCategory.EMI, "Croma", "EMI conversion"),
            expense("40000", ExpenseCategory.ACCOUNT_TRANSFER, "CRED", "Card bill payment"),
            expense("100", ExpenseCategory.UNCATEGORIZED, "Finance charges", "Interest charged"),
            expense("250", ExpenseCategory.FOOD, "Cafe", "coffee")), List.of());
        assertThat(net(txns, TxnKind.FEE)).isEqualByComparingTo("690");
        assertThat(net(txns, TxnKind.CASH)).isEqualByComparingTo("5000");
        assertThat(net(txns, TxnKind.EMI)).isEqualByComparingTo("8000");
        assertThat(net(txns, TxnKind.SPEND)).isEqualByComparingTo("250");
        assertThat(txns).hasSize(5);
    }

    @Test
    @DisplayName("Merchant and expense category map onto the earn engine's categories")
    void categories() {
        assertThat(TxnClassifier.category(ExpenseCategory.SHOPPING, "Myntra", "Myntra order")).isEqualTo("Online Shopping");
        assertThat(TxnClassifier.category(ExpenseCategory.FUEL, "Local pump", "fuel")).isEqualTo("Fuel");
        assertThat(TxnClassifier.category(ExpenseCategory.UNCATEGORIZED, "Landlord", "House rent Dec")).isEqualTo("Rent");
        assertThat(TxnClassifier.category(ExpenseCategory.UNCATEGORIZED, "Unknown", "misc")).isEqualTo("Other");
    }
}
