package com.marketai.gmail.service;

import com.marketai.auth.entity.User;
import com.marketai.auth.repository.UserRepository;
import com.marketai.common.ledger.Provenance;
import com.marketai.gmail.ledger.EmailFinancialEvent;
import com.marketai.gmail.ledger.EmailFinancialEventRepository;
import com.marketai.gmail.ledger.EventState;
import com.marketai.mf.entity.MfNavHistory;
import com.marketai.mf.repository.MfNavHistoryRepository;
import com.marketai.portfolio.dto.AddHoldingRequest;
import com.marketai.portfolio.entity.Holding;
import com.marketai.portfolio.entity.Portfolio;
import com.marketai.portfolio.entity.Transaction;
import com.marketai.portfolio.repository.HoldingRepository;
import com.marketai.portfolio.repository.PortfolioRepository;
import com.marketai.portfolio.repository.TransactionRepository;
import com.marketai.portfolio.service.PortfolioService;
import com.marketai.redemption.entity.MfRedemption;
import com.marketai.redemption.repository.MfRedemptionRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
@ActiveProfiles("test")
@Transactional
class MfRedemptionBackfillTest {

    private static final String FOLIO = "23326883/01";

    @Autowired private UserRepository users;
    @Autowired private PortfolioRepository portfolios;
    @Autowired private HoldingRepository holdings;
    @Autowired private TransactionRepository txns;
    @Autowired private MfNavHistoryRepository navs;
    @Autowired private EmailFinancialEventRepository events;
    @Autowired private MfRedemptionRepository redemptions;
    @Autowired private PortfolioService portfolioService;
    @Autowired private MfRedemptionBackfillService backfill;

    private User user;
    private Portfolio portfolio;
    private int seq;

    @BeforeEach
    void setup() {
        user = users.save(User.builder()
            .email("mfbf-" + System.nanoTime() + "@test.local")
            .password("h").name("T").build());
        portfolio = portfolios.save(Portfolio.builder().user(user).name("Mutual Funds").build());
    }

    @Test
    @DisplayName("9 Dec All Free Units requests for BFS (BFDGR), Mid Cap (MCOGT) and Small Cap (ACG1G) each become one IN_PROGRESS redemption; IDCW and debt siblings untouched; rerun books nothing")
    void nineDecAllFreeUnitsRequests() {
        Holding bfs = holding("HDFCBANKINGANDFINANCIALSERVICE.MF", "HDFC Banking and Financial Services Fund Direct Growth",
            "INF179KC1BG0", "4030.4170", "18.6085", LocalDate.of(2025, 3, 1), "148986");
        Holding mid = holding("HDFCMIDCAPFUNDDIRECTPLANGROWTH.MF", "HDFC Mid Cap Fund - Direct Plan - Growth Option",
            "INF179K01XQ0", "744.1910", "212.3111", LocalDate.of(2025, 3, 1), "118989");
        Holding small = holding("HDFCSMALLCAPFUNDDIRECTGROWTHPL.MF", "HDFC Small Cap Fund - Direct Growth Plan",
            "INF179KA1RW5", "584.3880", "150.5849", LocalDate.of(2025, 3, 1), "130503");
        Holding midIdcw = holding("HDFCMIDCAPFUNDDIRECTPLANIDCW.MF", "HDFC Mid Cap Fund - Direct Plan - IDCW #",
            "INF179K01XP2", "337.4120", "50.0000", LocalDate.of(2025, 3, 1), "118988");
        Holding smallIdcw = holding("HDFCSMALLCAPFUNDDIRECTIDCWPLAN.MF", "HDFC Small Cap Fund - Direct IDCW # Plan",
            "INF179KA1RY1", "87.7230", "40.0000", LocalDate.of(2025, 3, 1), "130504");
        Holding psu = holding("HDFCBANKINGANDPSUDEBTFUNDDIREC.MF", "HDFC Banking and PSU Debt Fund - Direct Growth Option",
            "INF179KA1IZ7", "391.5860", "22.0000", LocalDate.of(2025, 3, 1), "128629");
        nav("148986", LocalDate.of(2026, 12, 9), "20.3470");
        nav("118989", LocalDate.of(2026, 12, 9), "234.9300");
        nav("130503", LocalDate.of(2026, 12, 9), "157.9020");

        EmailFinancialEvent eBfs = pendingRequest("HDFC Banking & Financial Services Fund Direct Growth(BFDGR)",
            "Transaction Type Redemption Folio Number 23326883 Scheme Name HDFC Banking & Financial Services Fund Direct Growth(BFDGR) "
                + "Units All Free Units Transaction Initiated Date 09-Dec-2026 11:13:40 AM CAMS Reference Number 3806768761");
        EmailFinancialEvent eMid = pendingRequest("HDFC Mid Cap Fund - Direct Plan - Growth Option(MCOGT)",
            "Units: All Free Units; Transaction Initiated Date 09-Dec-2026 11:12:53 AM; CAMS Reference Number 3806768187");
        EmailFinancialEvent eSmall = pendingRequest("HDFC Small Cap Fund - Direct Plan - Growth(ACG1G)",
            "Units: All Free Units; Transaction Initiated Date 09-Dec-2026 11:11:20 AM; CAMS Reference Number 3806767012");

        MfRedemptionBackfillService.Result first = backfill.backfillForUser(user);
        assertThat(first.confirmationsBooked()).isEqualTo(3);

        assertInProgress(eBfs, bfs, "4030.4170", "82006.89", "75000.01");
        assertInProgress(eMid, mid, "744.1910", "174832.79", "158000.01");
        assertInProgress(eSmall, small, "584.3880", "92276.03", "88000.01");
        assertThat(events.findById(eMid.getId()).orElseThrow().getReason()).contains("3806768187");

        for (Holding h : List.of(midIdcw, smallIdcw, psu)) {
            assertThat(sells(h)).isEmpty();
            assertThat(holdings.findById(h.getId()).orElseThrow().getQuantity()).isEqualByComparingTo(h.getQuantity());
        }

        MfRedemptionBackfillService.Result second = backfill.backfillForUser(user);
        assertThat(second.changed()).isFalse();
        assertThat(redemptions.findByUserIdOrderByRedemptionDateDesc(user.getId())).hasSize(3);
        assertThat(sells(bfs)).hasSize(1);
        assertThat(sells(mid)).hasSize(1);
        assertThat(sells(small)).hasSize(1);
    }

    @Test
    @DisplayName("HDFC refs UT0175240738 / UT0175913999 / UT0176069511 on an own folio: one FIFO-linked row per ref, a duplicate copy of a ref is not booked again, and the NEFT payout settles it")
    void threeHdfcReferencesOnOwnFolio() {
        Holding mid = holding("HDFCMIDCAPFUNDDIRECTPLANGROWTH.MF", "HDFC Mid Cap Fund - Direct Plan - Growth Option",
            "INF179K01XQ0", "1000.0000", "150.0000", LocalDate.of(2025, 1, 10), "118989");
        Holding midAgain = holding("HDFCMIDCAPFUNDDIRECTPLANGROWTH.MF", "HDFC Mid Cap Fund - Direct Plan - Growth Option",
            "INF179K01XQ0", "500.0000", "180.0000", LocalDate.of(2025, 6, 10), "118989");
        assertThat(midAgain.getId()).isEqualTo(mid.getId());
        Holding flexi = holding("HDFCFLEXICAPFUNDDIRECTPLANGROW.MF", "HDFC Flexi Cap Fund - Direct Plan - Growth Option",
            "INF179K01UT0", "2600.0000", "60.0000", LocalDate.of(2025, 2, 1), "118955");
        nav("118989", LocalDate.of(2026, 11, 16), "207.4600");

        EmailFinancialEvent e6Nov = heldConfirmation("HDFC Mid Cap Fund - Direct Plan - Growth Option", LocalDate.of(2026, 11, 6),
            "Your redemption request has been processed. Folio No: 23326883/01. Units redeemed: 1,200.803 "
                + "Amount: Rs. 2,43,932.01 Reference No: UT0175240738");
        EmailFinancialEvent e16Nov = heldConfirmation("HDFC Mid Cap Fund - Direct Plan - Growth Option", LocalDate.of(2026, 11, 16),
            "Redemption processed for Folio No 23326883/01: Units: 132.008, Transaction Reference Number: UT0175913999");
        EmailFinancialEvent e23Nov = heldConfirmation("HDFC Flexi Cap Fund - Direct Plan - Growth Option", LocalDate.of(2026, 11, 23),
            "Redemption of 2,494.112 units processed at NAV: 77.6300. Folio No: 23326883/01. Ref No. UT0176069511");
        EmailFinancialEvent e23NovCopy = heldConfirmation("HDFC Flexi Cap Fund Direct Growth", LocalDate.of(2026, 11, 23),
            "CAMS: Redemption of 2494.112 units under folio 23326883/01 processed. Reference No: UT0176069511");

        MfRedemptionBackfillService.Result res = backfill.backfillForUser(user);
        assertThat(res.confirmationsBooked()).isEqualTo(3);
        assertThat(res.alreadyCovered()).isEqualTo(1);
        assertThat(redemptions.findByUserIdOrderByRedemptionDateDesc(user.getId())).hasSize(3);

        MfRedemption r6 = redemptions.findByRequestEventId(e6Nov.getId()).orElseThrow();
        assertThat(r6.getUnitsRedeemed()).isEqualByComparingTo("1200.803");
        assertThat(r6.getEstimatedProceeds()).isEqualByComparingTo("243932.01");
        // FIFO: all 1,000 units of the Jan lot at 150 plus 200.803 of the Jun lot at 180.
        assertThat(r6.getInvestedValueAtRedemption()).isEqualByComparingTo("186144.54");

        MfRedemption r16 = redemptions.findByRequestEventId(e16Nov.getId()).orElseThrow();
        assertThat(r16.getUnitsRedeemed()).isEqualByComparingTo("132.008");
        assertThat(r16.getEstimatedProceeds()).isEqualByComparingTo("27386.38");
        assertThat(r16.getInvestedValueAtRedemption()).isEqualByComparingTo("23761.44");

        MfRedemption r23 = redemptions.findByRequestEventId(e23Nov.getId()).orElseThrow();
        assertThat(r23.getUnitsRedeemed()).isEqualByComparingTo("2494.112");
        assertThat(r23.getNavAtRedemption()).isEqualByComparingTo("77.63");
        assertThat(r23.getEstimatedProceeds()).isEqualByComparingTo("193617.91");
        assertThat(r23.getProceedsStatus()).isEqualTo("IN_PROGRESS");

        assertThat(sells(mid)).hasSize(2);
        assertThat(sells(flexi)).hasSize(1);
        assertThat(holdings.findById(mid.getId()).orElseThrow().getQuantity()).isEqualByComparingTo("167.189");
        assertThat(events.findById(e23NovCopy.getId()).orElseThrow().getReason())
            .startsWith(MfRedemptionRequests.COMPLETED_PREFIX).contains("UT0176069511");

        events.save(EmailFinancialEvent.builder()
            .userId(user.getId())
            .gmailMessageId("msg-neft-26nov-" + seq++)
            .eventKey("msg-neft-26nov:" + seq)
            .itemIndex(0)
            .sourceKind("BODY")
            .eventType("BANK/CREDIT")
            .state(EventState.IMPORTED)
            .eventDate(LocalDate.of(2026, 11, 26))
            .amount(new BigDecimal("193606.01"))
            .merchant("HDFC MUTUAL FUND")
            .account("HDFC Bank 2548")
            .evidence("NEFT CR HDFCH HDFC MUTUAL FUND REDEMPTION 193606.01")
            .reason("Imported as income")
            .extractionMethod("EMAIL_LLM")
            .build());
        MfRedemptionBackfillService.Result settle = backfill.backfillForUser(user);
        assertThat(settle.confirmationsBooked()).isZero();
        assertThat(settle.settled()).isEqualTo(1);
        MfRedemption settled = redemptions.findById(r23.getId()).orElseThrow();
        assertThat(settled.getProceedsStatus()).isEqualTo("SETTLED");
        assertThat(settled.getRedeemedAmount()).isEqualByComparingTo("193606.01");
        assertThat(redemptions.findById(r6.getId()).orElseThrow().getProceedsStatus()).isEqualTo("IN_PROGRESS");
    }

    @Test
    @DisplayName("the same refs on a family folio, or for more units than the folio held, book nothing")
    void familyFolioOrUnitsAboveHoldingAreNotBooked() {
        Holding mid = holding("HDFCMIDCAPFUNDDIRECTPLANGROWTH.MF", "HDFC Mid Cap Fund - Direct Plan - Growth Option",
            "INF179K01XQ0", "744.1910", "212.3111", LocalDate.of(2025, 3, 1), "118989");
        nav("118989", LocalDate.of(2026, 11, 6), "203.1400");

        EmailFinancialEvent family = heldConfirmation("HDFC Mid Cap Fund - Direct Plan - Growth Option", LocalDate.of(2026, 11, 6),
            "Redemption processed. Folio No: 25404720. Units redeemed: 132.008 Reference No: UT0175913999");
        family.setAccount("25404720");
        events.save(family);
        EmailFinancialEvent tooMany = heldConfirmation("HDFC Mid Cap Fund - Direct Plan - Growth Option", LocalDate.of(2026, 11, 6),
            "Redemption processed. Units redeemed: 1,200.803 Reference No: UT0175240738");
        tooMany.setAccount(null);
        events.save(tooMany);

        MfRedemptionBackfillService.Result res = backfill.backfillForUser(user);
        assertThat(res.confirmationsBooked()).isZero();
        assertThat(redemptions.findByUserIdOrderByRedemptionDateDesc(user.getId())).isEmpty();
        assertThat(sells(mid)).isEmpty();
        assertThat(events.findById(tooMany.getId()).orElseThrow().getState()).isEqualTo(EventState.REQUIRES_REVIEW);
    }

    @Test
    @DisplayName("a confirmation for a sale already on the ledger links to that SELL instead of selling again")
    void confirmationLinksExistingSale() {
        Holding mid = holding("HDFCMIDCAPFUNDDIRECTPLANGROWTH.MF", "HDFC Mid Cap Fund - Direct Plan - Growth Option",
            "INF179K01XQ0", "744.1910", "212.3111", LocalDate.of(2025, 3, 1), "118989");
        portfolioService.sellHolding(portfolio.getId(), mid.getId(), user.getId(),
            new BigDecimal("132.0080"), new BigDecimal("207.4600"), LocalDate.of(2026, 11, 17),
            Provenance.manual(), BigDecimal.ZERO);
        EmailFinancialEvent conf = heldConfirmation("HDFC Mid Cap Fund - Direct Plan - Growth Option", LocalDate.of(2026, 11, 16),
            "Redemption processed for Folio No 23326883/01: Units: 132.008, Transaction Reference Number: UT0175913999");

        MfRedemptionBackfillService.Result res = backfill.backfillForUser(user);
        assertThat(res.confirmationsBooked()).isZero();
        assertThat(res.alreadyCovered()).isEqualTo(1);
        assertThat(sells(mid)).hasSize(1);
        List<MfRedemption> rows = redemptions.findByUserIdOrderByRedemptionDateDesc(user.getId());
        assertThat(rows).hasSize(1);
        assertThat(rows.get(0).getRequestEventId()).isEqualTo(conf.getId());
        assertThat(holdings.findById(mid.getId()).orElseThrow().getQuantity()).isEqualByComparingTo("612.183");
    }

    @Test
    @DisplayName("a fund SELL with no tracker row gets one linked to it; manual position corrections are left alone")
    void unrecordedSaleGetsItsRow() {
        Holding flexi = holding("HDFCFLEXICAPFUNDDIRECTPLANGROW.MF", "HDFC Flexi Cap Fund - Direct Plan - Growth Option",
            "INF179K01UT0", "169.0166", "1500.0000", LocalDate.of(2025, 2, 1), "118955");
        Transaction sale = txns.save(Transaction.builder().holding(flexi).type(Transaction.TransactionType.SELL)
            .quantity(new BigDecimal("142.1789")).price(new BigDecimal("2312.5616")).charges(BigDecimal.ZERO)
            .transactionDate(LocalDate.of(2026, 11, 6)).notes("Sale — units estimated from the credit").build());
        txns.save(Transaction.builder().holding(flexi).type(Transaction.TransactionType.SELL)
            .quantity(new BigDecimal("1.0000")).price(new BigDecimal("2300.0000")).charges(BigDecimal.ZERO)
            .transactionDate(LocalDate.of(2026, 11, 20)).notes("Manual correction — position trued up").build());

        MfRedemptionBackfillService.Result res = backfill.backfillForUser(user);
        assertThat(res.salesLinked()).isEqualTo(1);
        MfRedemption r = redemptions.findBySaleTransactionId(sale.getId()).orElseThrow();
        assertThat(r.getUnitsRedeemed()).isEqualByComparingTo("142.1789");
        assertThat(r.getRedeemedAmount()).isEqualByComparingTo("328797.46");
        assertThat(redemptions.findByUserIdOrderByRedemptionDateDesc(user.getId())).hasSize(1);

        assertThat(backfill.backfillForUser(user).salesLinked()).isZero();
        assertThat(redemptions.findByUserIdOrderByRedemptionDateDesc(user.getId())).hasSize(1);
    }

    private void assertInProgress(EmailFinancialEvent e, Holding h, String units, String proceeds, String cost) {
        MfRedemption r = redemptions.findByRequestEventId(e.getId()).orElseThrow();
        assertThat(r.getSymbol()).isEqualTo(h.getSymbol());
        assertThat(r.getProceedsStatus()).isEqualTo("IN_PROGRESS");
        assertThat(r.getRedemptionDate()).isEqualTo(LocalDate.of(2026, 12, 9));
        assertThat(r.getUnitsRedeemed()).isEqualByComparingTo(units);
        assertThat(r.getEstimatedProceeds()).isEqualByComparingTo(proceeds);
        assertThat(r.getInvestedValueAtRedemption()).isEqualByComparingTo(cost);
        assertThat(holdings.findById(h.getId()).orElseThrow().getQuantity()).isEqualByComparingTo("0");
    }

    private List<Transaction> sells(Holding h) {
        return txns.findByHoldingIdOrderByTransactionDateAscIdAsc(h.getId()).stream()
            .filter(t -> t.getType() == Transaction.TransactionType.SELL).toList();
    }

    private Holding holding(String symbol, String name, String isin, String qty, String price, LocalDate date, String code) {
        AddHoldingRequest req = new AddHoldingRequest();
        req.setSymbol(symbol);
        req.setName(name);
        req.setIsin(isin);
        req.setFolio(FOLIO);
        req.setQuantity(new BigDecimal(qty));
        req.setPrice(new BigDecimal(price));
        req.setTransactionDate(date);
        req.setCharges(BigDecimal.ZERO);
        req.setProvenance(Provenance.manual());
        Holding h = portfolioService.addHolding(portfolio.getId(), user.getId(), req);
        h.setAmfiSchemeCode(code);
        return holdings.save(h);
    }

    private void nav(String code, LocalDate date, String value) {
        navs.save(MfNavHistory.builder().schemeCode(code).date(date).nav(new BigDecimal(value)).build());
    }

    private EmailFinancialEvent pendingRequest(String instrument, String evidence) {
        String msg = "msg-9dec-" + seq++;
        return events.save(EmailFinancialEvent.builder()
            .userId(user.getId())
            .gmailMessageId(msg)
            .eventKey(msg + ":0")
            .itemIndex(0)
            .sourceKind("BODY")
            .eventType("MF/REDEMPTION")
            .state(EventState.RESOLVED)
            .eventDate(LocalDate.of(2026, 12, 9))
            .merchant("HDFC_AMC")
            .instrument(instrument)
            .account("23326883")
            .statementProvider("HDFCMFOnline")
            .evidence(evidence)
            .reason(MfRedemptionRequests.pendingReason("HDFC confirmation", "Units: All Free Units"))
            .extractionMethod("EMAIL_LLM")
            .build());
    }

    private EmailFinancialEvent heldConfirmation(String instrument, LocalDate date, String evidence) {
        String msg = "msg-conf-" + seq++;
        return events.save(EmailFinancialEvent.builder()
            .userId(user.getId())
            .gmailMessageId(msg)
            .eventKey(msg + ":0")
            .itemIndex(0)
            .sourceKind("BODY")
            .eventType("MF/REDEMPTION")
            .state(EventState.REQUIRES_REVIEW)
            .eventDate(date)
            .merchant("HDFC Mutual Fund")
            .instrument(instrument)
            .account("23326883")
            .evidence(evidence)
            .reason("No held fund matched this redemption; held for review")
            .extractionMethod("EMAIL_LLM")
            .build());
    }
}
