package com.marketai.charges.service;

import com.marketai.card.entity.CardStatementLine;
import com.marketai.card.entity.CreditCard;
import com.marketai.card.repository.CardStatementLineRepository;
import com.marketai.card.repository.CreditCardRepository;
import com.marketai.charges.api.ChargeDtos.ChargeDto;
import com.marketai.charges.api.ChargeDtos.ChargePage;
import com.marketai.charges.api.ChargeDtos.Summary;
import com.marketai.charges.domain.*;
import com.marketai.charges.repo.DetectedChargeRepository;
import com.marketai.expense.entity.Expense;
import com.marketai.expense.entity.ExpenseCategory;
import com.marketai.expense.repository.ExpenseRepository;
import com.marketai.statement.service.StatementLinkService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.context.annotation.Import;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DataJpaTest
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Import({ChargeDetectionService.class, ChargeSourceReader.class, StatementLinkService.class})
class ChargeDetectionServiceTest {

    private static final AtomicLong USERS = new AtomicLong(40_000);

    @Autowired ChargeDetectionService service;
    @Autowired ExpenseRepository expenses;
    @Autowired CreditCardRepository cards;
    @Autowired CardStatementLineRepository lines;
    @Autowired DetectedChargeRepository charges;

    private static Long newUser() { return USERS.incrementAndGet(); }

    private Expense expense(Long user, String text, String amount, ExpenseCategory cat, LocalDate date) {
        return expenses.save(Expense.builder().userId(user).description(text).amount(new BigDecimal(amount))
            .category(cat).expenseDate(date).build());
    }

    private static final ChargeDetectionService.Filter ALL =
        new ChargeDetectionService.Filter(null, null, null, null, null, null, null, null, null);

    private ChargePage all(Long user) { return service.list(user, ALL, 0, 200); }

    @Test @DisplayName("finds charges and GST in expenses and card lines, and leaves ordinary spending alone")
    void detectsChargesAndIgnoresSpending() {
        Long u = newUser();
        LocalDate d = LocalDate.now().minusDays(20);
        expense(u, "SMS CHRG Q3", "15.00", ExpenseCategory.BANK_CHARGES, d);
        expense(u, "IGST on SMS charges", "2.70", ExpenseCategory.BANK_CHARGES, d);
        expense(u, "Swiggy order 8291", "450.00", ExpenseCategory.FOOD_DELIVERY, d);
        expense(u, "ABC School annual fee", "25000.00", ExpenseCategory.UNCATEGORIZED, d);
        expense(u, "Society maintenance charges", "3000.00", ExpenseCategory.BILLS, d);

        var result = service.refresh(u);
        ChargePage page = all(u);

        assertThat(result.charges()).isEqualTo(1);
        assertThat(page.items()).hasSize(1);
        ChargeDto sms = page.items().get(0);
        assertThat(sms.category()).isEqualTo("SMS_ALERT_CHARGE");
        assertThat(sms.baseAmount()).isEqualByComparingTo("15.00");
        assertThat(sms.gstAmount()).isEqualByComparingTo("2.70");
        assertThat(sms.totalAmount()).isEqualByComparingTo("17.70");
        assertThat(sms.ruleId()).isEqualTo("sms-alert");
        assertThat(sms.evidence()).contains("SMS CHRG");
        assertThat(sms.status()).isEqualTo("DETECTED");
    }

    @Test @DisplayName("refreshing again changes nothing: same rows, same ids")
    void refreshIsIdempotent() {
        Long u = newUser();
        LocalDate d = LocalDate.now().minusDays(10);
        expense(u, "MIN BAL CHGS", "236.00", ExpenseCategory.BANK_CHARGES, d);
        expense(u, "ATM WDL CHG", "23.60", ExpenseCategory.BANK_CHARGES, d.minusDays(3));

        service.refresh(u);
        List<Long> first = all(u).items().stream().map(ChargeDto::id).sorted().toList();
        var again = service.refresh(u);
        service.refresh(u);
        List<Long> second = all(u).items().stream().map(ChargeDto::id).sorted().toList();

        assertThat(first).hasSize(2).isEqualTo(second);
        assertThat(again.removed()).isZero();
        assertThat(charges.countByUserId(u)).isEqualTo(2);
    }

    @Test @DisplayName("a weak match is a possible charge, kept out of totals until the user decides")
    void possibleChargesAreNotCounted() {
        Long u = newUser();
        LocalDate d = LocalDate.now().minusDays(5);
        expense(u, "SMS CHRG", "15.00", ExpenseCategory.BANK_CHARGES, d);
        expense(u, "ANNUAL FEE", "500.00", ExpenseCategory.UNCATEGORIZED, d);

        service.refresh(u);
        Summary s = service.summary(u, d.getYear());
        ChargePage page = all(u);
        ChargeDto possible = page.items().stream().filter(c -> c.category().equals("CREDIT_CARD_ANNUAL_FEE")).findFirst().orElseThrow();

        assertThat(possible.possible()).isTrue();
        assertThat(possible.counted()).isFalse();
        assertThat(s.thisYear().total()).isEqualByComparingTo("15.00");
        assertThat(s.possibleCount()).isEqualTo(1);
        assertThat(s.possibleAmount()).isEqualByComparingTo("500.00");
        assertThat(page.countedTotal()).isEqualByComparingTo("15.00");
        assertThat(page.possibleTotal()).isEqualByComparingTo("500.00");
    }

    @Test @DisplayName("confirming a possible charge counts it, and the same wording is confirmed from then on")
    void confirmIsLearned() {
        Long u = newUser();
        LocalDate d = LocalDate.now().minusDays(5);
        Expense first = expense(u, "ANNUAL FEE", "500.00", ExpenseCategory.UNCATEGORIZED, d);
        service.refresh(u);
        Long id = all(u).items().get(0).id();

        ChargeDto confirmed = service.decide(u, id, true, true);
        assertThat(confirmed.status()).isEqualTo("USER_CONFIRMED");
        assertThat(service.summary(u, d.getYear()).thisYear().total()).isEqualByComparingTo("500.00");

        expense(u, "ANNUAL FEE", "500.00", ExpenseCategory.UNCATEGORIZED, d.minusDays(1));
        service.refresh(u);
        assertThat(all(u).items()).hasSize(2).allSatisfy(c -> assertThat(c.status()).isEqualTo("USER_CONFIRMED"));
        assertThat(first.getId()).isNotNull();
    }

    @Test @DisplayName("rejecting a charge removes it from every total, and similar charges stay rejected on later refreshes")
    void rejectIsLearned() {
        Long u = newUser();
        LocalDate d = LocalDate.now().minusDays(5);
        expense(u, "SMS CHRG", "15.00", ExpenseCategory.BANK_CHARGES, d);
        service.refresh(u);
        Long id = all(u).items().get(0).id();

        ChargeDto rejected = service.decide(u, id, false, true);
        assertThat(rejected.status()).isEqualTo("REJECTED");
        assertThat(service.summary(u, d.getYear()).thisYear().total()).isEqualByComparingTo("0");

        expense(u, "SMS CHRG", "15.00", ExpenseCategory.BANK_CHARGES, d.minusDays(30));
        service.refresh(u);
        assertThat(all(u).items()).hasSize(2).allSatisfy(c -> assertThat(c.status()).isEqualTo("REJECTED"));
        assertThat(service.summary(u, d.getYear()).thisYear().count()).isZero();
    }

    @Test @DisplayName("deciding on one charge only can leave similar ones undecided")
    void decisionCanBeForOneChargeOnly() {
        Long u = newUser();
        LocalDate d = LocalDate.now().minusDays(5);
        expense(u, "ANNUAL FEE", "500.00", ExpenseCategory.UNCATEGORIZED, d);
        expense(u, "ANNUAL FEE", "500.00", ExpenseCategory.UNCATEGORIZED, d.minusDays(40));
        service.refresh(u);
        List<ChargeDto> items = all(u).items();

        service.decide(u, items.get(0).id(), true, false);
        var after = all(u).items();
        assertThat(after.stream().filter(c -> c.status().equals("USER_CONFIRMED"))).hasSize(1);
        assertThat(after.stream().filter(c -> c.status().equals("POSSIBLE"))).hasSize(1);
    }

    @Test @DisplayName("ownership: charges are per user, and nobody can decide on someone else's charge")
    void ownershipIsEnforced() {
        Long owner = newUser(), other = newUser();
        expense(owner, "SMS CHRG", "15.00", ExpenseCategory.BANK_CHARGES, LocalDate.now().minusDays(3));
        service.refresh(owner);
        service.refresh(other);
        Long id = all(owner).items().get(0).id();

        assertThat(all(other).items()).isEmpty();
        assertThat(service.summary(other, null).thisYear().total()).isEqualByComparingTo("0");
        assertThatThrownBy(() -> service.decide(other, id, false, true))
            .isInstanceOf(ResponseStatusException.class).hasMessageContaining("404");
        assertThat(all(owner).items().get(0).status()).isEqualTo("DETECTED");
    }

    @Test @DisplayName("a fee on a card recorded as lifetime free is flagged for dispute, with the reason")
    void lifetimeFreeCardFeeIsFlagged() {
        Long u = newUser();
        CreditCard card = cards.save(CreditCard.builder().userId(u).name("HDFC Millennia").issuer("HDFC").lastFour("4321")
            .annualFee(BigDecimal.ZERO).benefits("Lifetime free credit card").build());
        lines.save(CardStatementLine.builder().statementId(1L).cardId(card.getId()).userId(u)
            .txnDate(LocalDate.now().minusDays(15)).merchant("ANNUAL FEE").amount(new BigDecimal("500.00")).debit(true)
            .status(CardStatementLine.Status.ADDED).build());
        lines.save(CardStatementLine.builder().statementId(1L).cardId(card.getId()).userId(u)
            .txnDate(LocalDate.now().minusDays(14)).merchant("SWIGGY BANGALORE").amount(new BigDecimal("320.00")).debit(true)
            .status(CardStatementLine.Status.ADDED).build());

        service.refresh(u);
        List<ChargeDto> items = all(u).items();

        assertThat(items).hasSize(1);
        ChargeDto fee = items.get(0);
        assertThat(fee.category()).isEqualTo("CREDIT_CARD_ANNUAL_FEE");
        assertThat(fee.accountLabel()).contains("HDFC Millennia").contains("4321");
        assertThat(fee.flags()).extracting("flag").contains("DISPUTE");
        assertThat(fee.flags().stream().filter(f -> f.flag().equals("DISPUTE")).findFirst().orElseThrow().reason())
            .contains("lifetime free");
        Summary s = service.summary(u, LocalDate.now().minusDays(15).getYear());
        assertThat(s.flaggedCount()).isEqualTo(1);
        assertThat(s.alerts()).anySatisfy(a -> assertThat(a.flag()).isEqualTo("DISPUTE"));
    }

    @Test @DisplayName("the same fee seen as an email alert and as a card statement line is counted once")
    void sameFeeFromTwoSourcesIsOne() {
        Long u = newUser();
        LocalDate d = LocalDate.now().minusDays(12);
        CreditCard card = cards.save(CreditCard.builder().userId(u).name("Axis Magnus").issuer("Axis").lastFour("9876")
            .annualFee(new BigDecimal("12500")).build());
        Expense alert = expense(u, "Axis credit card annual fee XX9876", "12500.00", ExpenseCategory.BANK_CHARGES, d);
        lines.save(CardStatementLine.builder().statementId(2L).cardId(card.getId()).userId(u).txnDate(d)
            .merchant("ANNUAL FEE").amount(new BigDecimal("12500.00")).debit(true).matchedExpenseId(alert.getId())
            .status(CardStatementLine.Status.MATCHED).build());

        service.refresh(u);
        var items = all(u).items();

        assertThat(items).hasSize(1);
        assertThat(items.get(0).sourceType()).isEqualTo("CARD_LINE");
        assertThat(service.summary(u, d.getYear()).thisYear().total()).isEqualByComparingTo("12500.00");
    }

    @Test @DisplayName("filters: bank, category, flag and month narrow the list")
    void filtersNarrowTheList() {
        Long u = newUser();
        LocalDate d = LocalDate.now().minusDays(7);
        expense(u, "HDFC Bank SMS CHRG", "15.00", ExpenseCategory.BANK_CHARGES, d);
        expense(u, "ICICI Bank ATM WDL CHG", "23.60", ExpenseCategory.BANK_CHARGES, d);
        service.refresh(u);

        var hdfc = service.list(u, new ChargeDetectionService.Filter("HDFC", null, null, null, null, null, null, null, null), 0, 50);
        var atm = service.list(u, new ChargeDetectionService.Filter(null, null, ChargeCategory.ATM_WITHDRAWAL_CHARGE, null, null, null, null, null, null), 0, 50);
        var avoidable = service.list(u, new ChargeDetectionService.Filter(null, null, null, null, null, ChargeFlag.AVOIDABLE, null, null, null), 0, 50);
        var otherMonth = service.list(u, new ChargeDetectionService.Filter(null, null, null, d.minusMonths(2).getMonthValue(), d.getYear(), null, null, null, null), 0, 50);

        assertThat(hdfc.items()).hasSize(1);
        assertThat(hdfc.items().get(0).category()).isEqualTo("SMS_ALERT_CHARGE");
        assertThat(atm.items()).hasSize(1);
        assertThat(avoidable.items()).hasSize(2);
        assertThat(otherMonth.items()).isEmpty();
    }

    @Test @DisplayName("dedupe keeps the card statement line over the ledger row over the expense")
    void dedupePrefersStatementLines() {
        var expense = ChargeTestData.charge("HDFC Bank", "1234", ChargeCategory.SMS_ALERT_CHARGE, "2026-03-31", "15.00");
        expense.sourceType = ChargeSourceType.EXPENSE;
        var ledger = ChargeTestData.charge("HDFC Bank", "1234", ChargeCategory.SMS_ALERT_CHARGE, "2026-03-31", "15.00");
        ledger.sourceType = ChargeSourceType.CANONICAL;
        var elsewhere = ChargeTestData.charge("HDFC Bank", "1234", ChargeCategory.SMS_ALERT_CHARGE, "2026-04-30", "15.00");
        elsewhere.sourceType = ChargeSourceType.EXPENSE;

        var kept = ChargeDetectionService.dedupe(List.of(expense, ledger, elsewhere));

        assertThat(kept).containsExactlyInAnyOrder(ledger, elsewhere);
    }
}
