package com.marketai.gmail.service;

import com.marketai.ai.review.entity.EmailReviewItem;
import com.marketai.ai.review.entity.ReviewStatus;
import com.marketai.ai.review.repository.EmailReviewItemRepository;
import com.marketai.auth.entity.User;
import com.marketai.auth.repository.UserRepository;
import com.marketai.common.ledger.Provenance;
import com.marketai.gmail.ledger.EmailFinancialEvent;
import com.marketai.gmail.ledger.EmailFinancialEventRepository;
import com.marketai.gmail.ledger.EventState;
import com.marketai.income.entity.Income;
import com.marketai.income.entity.IncomeSource;
import com.marketai.income.repository.IncomeRepository;
import com.marketai.mf.entity.MfNavHistory;
import com.marketai.mf.repository.MfNavHistoryRepository;
import com.marketai.mf.service.MfSchemeLinkService;
import com.marketai.portfolio.dto.AddHoldingRequest;
import com.marketai.portfolio.entity.Holding;
import com.marketai.portfolio.entity.Portfolio;
import com.marketai.portfolio.entity.Transaction;
import com.marketai.portfolio.repository.HoldingRepository;
import com.marketai.portfolio.repository.PortfolioRepository;
import com.marketai.portfolio.repository.TransactionRepository;
import com.marketai.portfolio.service.PortfolioService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doReturn;

/**
 * SBI folio ending 4720 end to end: the 17 Nov scheduled redemptions of 73.307 units (SBI Focused) and 110.65 units
 * (SBI Banking &amp; Financial Services, Regular), the NEFT credits of 19 Nov that were booked as income, and nothing in any
 * imported statement for the folio. The dry run lists every row and writes nothing; the apply books once and a second apply nothing.
 */
@SpringBootTest(properties = "app.mf.own-folio-suffixes=4720")
@ActiveProfiles("test")
@Transactional
class OwnFolioRedemptionRepairTest {

    static final String FOCUSED = "SBI Focused Fund - Direct Plan - Growth";
    static final String BFSI = "SBI Banking & Financial Services Fund - Regular Plan - Growth";
    static final MfFlowRepairService.Options OPTIONS = MfFlowRepairService.Options.from(LocalDate.parse("2026-11-06"));

    @Autowired private UserRepository users;
    @Autowired private PortfolioRepository portfolios;
    @Autowired private HoldingRepository holdings;
    @Autowired private TransactionRepository txns;
    @Autowired private PortfolioService portfolioService;
    @Autowired private EmailFinancialEventRepository events;
    @Autowired private EmailReviewItemRepository items;
    @Autowired private IncomeRepository incomes;
    @Autowired private MfNavHistoryRepository navs;
    @Autowired private MfFlowRepairService repair;
    @MockitoSpyBean private MfSchemeLinkService schemeLinks;

    private User user;
    private Portfolio portfolio;
    private Holding bfsi;
    private EmailReviewItem focusedItem;
    private EmailReviewItem bfsiItem;
    private Income focusedIncome;
    private Income bfsiIncome;

    private void nav(String code, String date, String nav) {
        navs.save(MfNavHistory.builder().schemeCode(code).date(LocalDate.parse(date)).nav(new BigDecimal(nav)).build());
    }

    private EmailReviewItem redemption(String msg, String scheme, String plan, String units) {
        return items.save(EmailReviewItem.builder().userId(user.getId()).gmailMessageId(msg).itemIndex(0).sender("SBI Mutual Fund <donotreply@sbimf.com>")
            .subject("Scheduled redemption processed - folio XXXXX4720").proposedType("UNKNOWN").status(ReviewStatus.PENDING)
            .reviewReason("Redemption of " + units + " units of '" + scheme + "' has no matching holding — import the purchase history first.")
            .extractedFields("{\"instrument_type\":\"MF\",\"transaction_type\":\"REDEMPTION\",\"scheme_name\":\"" + scheme + "\",\"plan_type\":\"" + plan
                + "\",\"option_type\":\"Growth\",\"folio_number\":\"XXXXX4720\",\"transaction_date\":\"2026-11-17\",\"units\":" + units + "}").build());
    }

    private EmailFinancialEvent credit(String msg, String amount) {
        return events.save(EmailFinancialEvent.builder().userId(user.getId()).gmailMessageId(msg).eventKey(msg + ":credit").itemIndex(0)
            .sourceKind("BODY").eventType("BANK/CREDIT").state(EventState.IMPORTED).eventDate(LocalDate.parse("2026-11-19"))
            .amount(new BigDecimal(amount)).merchant("SBI MUTUAL FUND").account("HDFC Bank 2548").statementProvider("hdfcbank.bank.in")
            .evidence("19/11/2026 NEFT CR-SBIN0000500-SBI MUTUAL FUND-REDEMPTION Ref ••••7741 " + amount).reason("Imported as income.")
            .extractionMethod("EMAIL_LLM").build());
    }

    private Income income(String amount) {
        return incomes.save(Income.builder().userId(user.getId()).description("SBI MUTUAL FUND").amount(new BigDecimal(amount))
            .source(IncomeSource.OTHER).incomeDate(LocalDate.parse("2026-11-19")).build());
    }

    @AfterEach
    void switchApplyBackOff() {
        ReflectionTestUtils.setField(repair, "allowApply", false);
    }

    @BeforeEach
    void fixture() {
        user = users.save(User.builder().email("ownfolio-" + System.nanoTime() + "@test.local").password("h").name("T").build());
        portfolio = portfolios.save(Portfolio.builder().user(user).name("Mutual Funds").build());

        AddHoldingRequest r = new AddHoldingRequest();
        r.setSymbol("SBIBANKINGFINANCIALSERVICESFUN.MF");
        r.setName(BFSI);
        r.setIsin("INF200K01RZ7");
        r.setFolio("23655953");
        r.setQuantity(new BigDecimal("400.000"));
        r.setPrice(new BigDecimal("40.0000"));
        r.setTransactionDate(LocalDate.parse("2026-10-14"));
        r.setCharges(BigDecimal.ZERO);
        r.setProvenance(Provenance.manual());
        bfsi = portfolioService.addHolding(portfolio.getId(), user.getId(), r);
        bfsi.setAmfiSchemeCode("133858");
        holdings.save(bfsi);

        doReturn(Optional.of("119727")).when(schemeLinks).resolveSameScheme("SBI Focused Fund Direct Plan Growth");
        doReturn(Optional.of("INF200K01RJ1")).when(schemeLinks).isinOf("119727");
        nav("119727", "2026-11-17", "467.90");
        nav("133858", "2026-11-17", "46.30");

        focusedItem = redemption("sbi-focused", "SBI Focused Fund", "Direct", "73.307");
        bfsiItem = redemption("sbi-bfsi", "SBI Banking & Financial Services Fund", "Regular", "110.65");
        credit("cr-focused", "34304.88");
        credit("cr-bfsi", "5122.51");
        focusedIncome = income("34304.88");
        bfsiIncome = income("5122.51");
    }

    @Test
    @DisplayName("the dry run lists an opening, the redemption and the credit match for both funds, and writes nothing")
    void dryRunLists() {
        long txnsBefore = txns.count();
        long incomesBefore = incomes.count();

        MfFlowRepairService.Report report = repair.dryRun(user, OPTIONS);

        report.actions().forEach(a -> System.out.println("DRYRUN-4720 " + a));
        assertThat(report.dryRun()).isTrue();
        assertThat(txns.count()).isEqualTo(txnsBefore);
        assertThat(incomes.count()).isEqualTo(incomesBefore);
        assertThat(items.findById(focusedItem.getId()).orElseThrow().getStatus()).isEqualTo(ReviewStatus.PENDING);

        List<MfFlowRepairService.Action> openings = report.actions().stream().filter(a -> a.kind().equals("OPENING")).toList();
        assertThat(openings).hasSize(2).allMatch(a -> a.status().equals("BOOK") && a.note().contains("acquisition date and cost unknown"));
        assertThat(openings).extracting(MfFlowRepairService.Action::date).containsOnly(LocalDate.parse("2026-11-16"));
        assertThat(openings).extracting(MfFlowRepairService.Action::units)
            .anySatisfy(u -> assertThat(u).isEqualByComparingTo("73.307")).anySatisfy(u -> assertThat(u).isEqualByComparingTo("110.65"));

        List<MfFlowRepairService.Action> sales = report.actions().stream().filter(a -> a.kind().equals("REDEMPTION")).toList();
        assertThat(sales).hasSize(2).allMatch(a -> a.status().equals("BOOK") && a.date().equals(LocalDate.parse("2026-11-17")));

        List<MfFlowRepairService.Action> matches = report.actions().stream().filter(a -> a.kind().equals("CREDIT_MATCH")).toList();
        assertThat(matches).hasSize(2).allMatch(a -> a.status().equals("BOOK"));
        assertThat(matches).anyMatch(a -> a.note().contains("34304.88") && a.note().contains("income #" + focusedIncome.getId()));
        assertThat(matches).anyMatch(a -> a.note().contains("5122.51") && a.note().contains("income #" + bfsiIncome.getId()));
    }

    @Test
    @DisplayName("apply books both redemptions against flagged openings, removes the income rows that were these proceeds, and a second apply books nothing")
    void applyBooksOnce() {
        ReflectionTestUtils.setField(repair, "allowApply", true);

        repair.apply(user, OPTIONS);

        Holding focused = holdings.findByPortfolioIdAndSymbol(portfolio.getId(), "SBIFOCUSEDFUNDDIRECTPLANGROWTH.MF").orElseThrow();
        assertThat(focused.getQuantity()).as("opened and fully redeemed").isEqualByComparingTo("0");
        List<Transaction> ledger = txns.findByHoldingIdOrderByTransactionDateAscIdAsc(focused.getId());
        assertThat(ledger).hasSize(2);
        assertThat(ledger.get(0).isAcquisitionDateUnknown()).isTrue();
        assertThat(ledger.get(0).getNotes()).contains("folio ending 4720");
        assertThat(ledger.get(1).getType()).isEqualTo(Transaction.TransactionType.SELL);
        assertThat(ledger.get(1).getQuantity()).isEqualByComparingTo("73.307");
        assertThat(ledger.get(1).getPrice()).isEqualByComparingTo("467.90");

        assertThat(holdings.findById(bfsi.getId()).orElseThrow().getQuantity()).as("opening 110.65 sold again: the CAS lot is untouched")
            .isEqualByComparingTo("400.000");
        assertThat(incomes.findById(focusedIncome.getId())).isEmpty();
        assertThat(incomes.findById(bfsiIncome.getId())).isEmpty();
        assertThat(items.findById(focusedItem.getId()).orElseThrow().getStatus()).isEqualTo(ReviewStatus.ACCEPTED);
        assertThat(items.findById(bfsiItem.getId()).orElseThrow().getStatus()).isEqualTo(ReviewStatus.ACCEPTED);
        assertThat(events.findByUserIdAndGmailMessageIdOrderByIdAsc(user.getId(), "cr-focused").get(0).getReason()).contains("not income");

        long txnsAfter = txns.count();
        MfFlowRepairService.Report second = repair.apply(user, OPTIONS);
        assertThat(second.toBook()).isZero();
        assertThat(txns.count()).isEqualTo(txnsAfter);
    }

    @Test
    @DisplayName("a credit that does not reconcile with units x NAV is left alone, as an unmatched fund-house credit")
    void unreconciledCreditStays() {
        EmailFinancialEvent odd = events.findByUserIdAndGmailMessageIdOrderByIdAsc(user.getId(), "cr-focused").get(0);
        odd.setAmount(new BigDecimal("30000.00"));
        events.save(odd);
        ReflectionTestUtils.setField(repair, "allowApply", true);

        MfFlowRepairService.Report report = repair.apply(user, OPTIONS);

        assertThat(report.actions()).anyMatch(a -> a.kind().equals("CREDIT_MATCH") && a.status().equals("NOT_BOOKED"));
        assertThat(incomes.findById(focusedIncome.getId())).as("the income row stays: it is not these proceeds").isPresent();
        assertThat(items.findById(focusedItem.getId()).orElseThrow().getStatus()).isEqualTo(ReviewStatus.ACCEPTED);
    }

    @Test
    @DisplayName("the redemption from folio 4720 stays folio-scoped on its own holding, leaving folio 5953's lot completely untouched")
    void theSaleIsPairedWithItsOwnFoliosLot() {
        ReflectionTestUtils.setField(repair, "allowApply", true);
        repair.apply(user, OPTIONS);

        // User's own folio 23655953 holding must never receive folio 4720's assumed opening or sale.
        List<Transaction> ownLedger = txns.findByHoldingIdOrderByTransactionDateAscIdAsc(bfsi.getId());
        assertThat(ownLedger).hasSize(1);
        assertThat(ownLedger.get(0).getType()).isEqualTo(Transaction.TransactionType.BUY);
        assertThat(ownLedger.get(0).getQuantity()).isEqualByComparingTo("400.000");

        Holding scoped4720 = holdings.findByPortfolioIdAndSymbol(
            portfolio.getId(), PortfolioService.folioScopedSymbol(bfsi.getSymbol(), "4720")).orElseThrow();
        assertThat(scoped4720.getQuantity()).isEqualByComparingTo("0");
        List<Transaction> ledger4720 = txns.findByHoldingIdOrderByTransactionDateAscIdAsc(scoped4720.getId());
        Transaction assumedLot = ledger4720.stream().filter(Transaction::isAcquisitionDateUnknown).findFirst().orElseThrow();
        Transaction sale = ledger4720.stream().filter(t -> t.getType() == Transaction.TransactionType.SELL).findFirst().orElseThrow();
        assertThat(sale.getNotes()).contains("[from-lot:TXN-" + assumedLot.getId() + "]");

        var fifo = com.marketai.tax.lot.FifoLedger.replay(ledger4720.stream().map(com.marketai.tax.lot.FifoLedger.Trade::of).toList());
        assertThat(fifo.disposals()).singleElement().satisfies(d -> assertThat(d.lotId()).isEqualTo("TXN-" + assumedLot.getId()));
        assertThat(fifo.openLots()).isEmpty();
    }

    @Test
    @DisplayName("a sale booked before the lot link existed is tied to its own folio's lot by the next repair, once")
    void anUnlinkedSaleIsRepaired() {
        ReflectionTestUtils.setField(repair, "allowApply", true);
        repair.apply(user, OPTIONS);
        Holding scoped4720 = holdings.findByPortfolioIdAndSymbol(
            portfolio.getId(), PortfolioService.folioScopedSymbol(bfsi.getSymbol(), "4720")).orElseThrow();
        List<Transaction> ledger = txns.findByHoldingIdOrderByTransactionDateAscIdAsc(scoped4720.getId());
        Transaction sale = ledger.stream().filter(t -> t.getType() == Transaction.TransactionType.SELL).findFirst().orElseThrow();
        sale.setNotes(sale.getNotes().replaceAll(" ?\\[from-lot:TXN-\\d+]", ""));
        txns.save(sale);
        EmailReviewItem reopened = items.findById(bfsiItem.getId()).orElseThrow();
        reopened.setStatus(ReviewStatus.PENDING);
        items.save(reopened);

        MfFlowRepairService.Report again = repair.apply(user, OPTIONS);

        assertThat(again.actions()).anyMatch(a -> a.kind().equals("LOT_LINK") && a.status().equals("BOOK"));
        assertThat(txns.findById(sale.getId()).orElseThrow().getNotes()).contains("[from-lot:TXN-");
        long linked = txns.findByHoldingIdOrderByTransactionDateAscIdAsc(scoped4720.getId()).stream()
            .filter(t -> t.getNotes() != null && t.getNotes().contains("[from-lot:")).count();
        assertThat(linked).isEqualTo(1);
    }
}
