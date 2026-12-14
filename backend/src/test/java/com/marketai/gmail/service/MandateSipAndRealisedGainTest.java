package com.marketai.gmail.service;

import com.marketai.auth.entity.User;
import com.marketai.auth.repository.UserRepository;
import com.marketai.common.ledger.Provenance;
import com.marketai.gmail.ledger.EmailFinancialEvent;
import com.marketai.gmail.ledger.EmailFinancialEventRepository;
import com.marketai.gmail.ledger.EventState;
import com.marketai.learning.SipMandateRule;
import com.marketai.learning.SipMandateRuleRepository;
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
class MandateSipAndRealisedGainTest {

    static final String FLEXI = "HDFC Flexi Cap Fund - Direct Plan - Growth Option";

    @Autowired private UserRepository users;
    @Autowired private PortfolioRepository portfolios;
    @Autowired private HoldingRepository holdings;
    @Autowired private TransactionRepository txns;
    @Autowired private MfNavHistoryRepository navs;
    @Autowired private EmailFinancialEventRepository events;
    @Autowired private SipMandateRuleRepository mandateRules;
    @Autowired private MfRedemptionRepository redemptions;
    @Autowired private PortfolioService portfolioService;
    @Autowired private MfFlowRepairService repair;

    private User user;
    private Portfolio portfolio;
    private Holding flexi;

    @BeforeEach
    void setup() {
        user = users.save(User.builder()
            .email("flexi-sip-" + System.nanoTime() + "@test.local")
            .password("h").name("T").build());
        portfolio = portfolios.save(Portfolio.builder().user(user).name("Mutual Funds").build());

        // 14 Oct CAS opening lot: 133.0810 units @ ₹2194.1524 = ₹2,92,000.00
        AddHoldingRequest opening = new AddHoldingRequest();
        opening.setSymbol("HDFCFLEXICAPFUNDDIRECTPLANGROW.MF");
        opening.setName(FLEXI);
        opening.setIsin("INF179K01UT0");
        opening.setFolio("23326883/0");
        opening.setQuantity(new BigDecimal("133.0810"));
        opening.setPrice(new BigDecimal("2194.1524"));
        opening.setTransactionDate(LocalDate.of(2026, 10, 14));
        opening.setCharges(BigDecimal.ZERO);
        opening.setNotes("Imported from CAS summary of 2026-10-14.");
        opening.setProvenance(Provenance.manual());
        flexi = portfolioService.addHolding(portfolio.getId(), user.getId(), opening);
        flexi.setAmfiSchemeCode("118955");
        flexi.setCurrentPrice(new BigDecimal("2395.8470"));
        holdings.save(flexi);

        // Published AMFI NAVs
        nav("2026-10-15", "2180.4680");
        nav("2026-10-22", "2134.1770");
        nav("2026-10-29", "2180.5000");
        nav("2026-11-05", "2305.3460");
        nav("2026-11-06", "2335.9420");
        nav("2026-11-12", "2374.1320");
        nav("2026-11-19", "2395.8470");

        // Pre-existing 6 Nov whole-holding redemption booked before the 4 Oct/Nov SIPs existed:
        // Proceeds ₹3,28,797.46 against only 133.0810 units (₹2,92,000 cost -> overstated gain ₹36,797.46).
        portfolioService.sellHolding(
            portfolio.getId(), flexi.getId(), user.getId(),
            new BigDecimal("133.0810"), new BigDecimal("2470.6567"),
            LocalDate.of(2026, 11, 6), Provenance.manual(), BigDecimal.ZERO,
            "REDEMPTION", null, null,
            "Sale — Units estimated as the ₹328797.46 credited ÷ the AMFI NAV of 2026-11-06 (₹2335.942), read as the whole holding being redeemed; redemption requested on 2026-11-06.");

        // Active mandate rule learned from verified alerts on HDFC Bank ...2548
        mandateRules.save(SipMandateRule.builder()
            .userId(user.getId())
            .bankLast4("2548")
            .mandateKey("0633|2408")
            .payeeKey("hdfcmutualfund")
            .amount(new BigDecimal("5000.00"))
            .schemeCode("118955")
            .schemeName(FLEXI)
            .folioTail("6883")
            .isin("INF179K01UT0")
            .status(com.marketai.learning.LearningStatus.ACTIVE)
            .evidenceCount(2)
            .createdAt(java.time.LocalDateTime.now())
            .updatedAt(java.time.LocalDateTime.now())
            .build());
    }

    private void nav(String date, String value) {
        navs.save(MfNavHistory.builder().schemeCode("118955").date(LocalDate.parse(date)).nav(new BigDecimal(value)).build());
    }

    private void debit(String date) {
        events.save(EmailFinancialEvent.builder()
            .userId(user.getId())
            .gmailMessageId("sip-debit-" + date)
            .eventKey("sip-debit-" + date + ":0")
            .itemIndex(0)
            .sourceKind("BODY")
            .eventType("BANK/DEBIT")
            .state(EventState.RESOLVED)
            .eventDate(LocalDate.parse(date))
            .amount(new BigDecimal("5000.00"))
            .merchant("HDFC Mutual Fund")
            .account("HDFC Bank 2548")
            .evidence("Rs. 5000.00 debited from account XX2548 towards HDFC Mutual Fund Ref ••••0633 with UMRN HDFC••••2408 on " + date)
            .reason(EmailLLMParserService.INVESTMENT_MONEY_REASON)
            .extractionMethod("EMAIL_LLM")
            .build());
    }

    @Test
    @DisplayName("books 12/19 Nov and 15 Oct-5 Nov SIPs without allow-apply, and recomputes 6 Nov Flexi Cap FIFO realised gain idempotently")
    void booksAllMandateSipsAndRecomputesSixNovRealisedGain() {
        // Verify investment-debit reason no longer falsely claims "booked from the contract note".
        assertThat(EmailLLMParserService.INVESTMENT_MONEY_REASON)
            .doesNotContain("booked from the contract note");

        // Two verified AMC alerts (15 Oct & 22 Oct), matching real Neon — with 15 Oct's alert
        // falsely marked DUPLICATE_OF_EXISTING despite NO real BUY transaction on the ledger.
        // The debit must NOT be skipped as covered when no purchase actually exists!
        events.save(EmailFinancialEvent.builder()
            .userId(user.getId())
            .gmailMessageId("stale-alert-2026-10-15")
            .eventKey("stale-alert-2026-10-15:0")
            .itemIndex(0)
            .sourceKind("BODY")
            .eventType("MF/SIP")
            .state(EventState.DUPLICATE_OF_EXISTING)
            .eventDate(LocalDate.of(2026, 10, 15))
            .amount(new BigDecimal("5000.00"))
            .merchant("HDFC_AMC")
            .instrument(FLEXI)
            .account("23326883")
            .reason("Collapsed earlier without writing a purchase")
            .extractionMethod("EMAIL_LLM")
            .build());
        events.save(EmailFinancialEvent.builder()
            .userId(user.getId())
            .gmailMessageId("alert-2026-10-22")
            .eventKey("alert-2026-10-22:0")
            .itemIndex(0)
            .sourceKind("BODY")
            .eventType("MF/SIP")
            .state(EventState.REQUIRES_REVIEW)
            .eventDate(LocalDate.of(2026, 10, 22))
            .amount(new BigDecimal("5000.00"))
            .merchant("HDFC_AMC")
            .instrument(FLEXI)
            .account("23326883")
            .reason("SIP debit alert awaiting NAV")
            .extractionMethod("EMAIL_LLM")
            .build());

        debit("2026-10-15");
        debit("2026-10-22");
        debit("2026-10-29");
        debit("2026-11-05");
        debit("2026-11-12");
        debit("2026-11-19");

        // Confirm allow-apply is OFF (default) — startup mandate path must still work automatically!
        repair.bookRecentMandateDebits(user, null);

        List<Transaction> ledger = txns.findByHoldingIdOrderByTransactionDateAscIdAsc(flexi.getId());
        List<LocalDate> sipDates = ledger.stream()
            .filter(t -> t.getType() == Transaction.TransactionType.BUY && t.getTransactionDate().isAfter(LocalDate.of(2026, 10, 14)))
            .map(Transaction::getTransactionDate)
            .toList();
        assertThat(sipDates).containsExactly(
            LocalDate.of(2026, 10, 15),
            LocalDate.of(2026, 10, 22),
            LocalDate.of(2026, 10, 29),
            LocalDate.of(2026, 11, 5),
            LocalDate.of(2026, 11, 12),
            LocalDate.of(2026, 11, 19));

        // 6 Nov whole-holding redemption must now include all 4 pre-redemption SIPs (9.0979 units, ₹20,000 cost):
        // Total redeemed units = 133.0810 + 9.0979 = 142.1789; cost basis = ₹3,12,000.00; gain = ₹16,797.46!
        List<MfRedemption> reds = redemptions.findByUserIdOrderByRedemptionDateDesc(user.getId());
        assertThat(reds).hasSize(1);
        MfRedemption nov6 = reds.get(0);
        assertThat(nov6.getUnitsRedeemed()).isEqualByComparingTo("142.1789");
        assertThat(nov6.getRedeemedAmount()).isEqualByComparingTo("328797.46");
        // Opening cost ₹2,92,000 + 4 SIPs @ 4-dp rounded units (~₹20,000.15) = ₹3,12,000.15 -> gain ₹16,797.31 (down ~₹20,000 from ₹36,797.46)
        assertThat(nov6.getInvestedValueAtRedemption()).isBetween(new BigDecimal("311999.00"), new BigDecimal("312001.00"));
        assertThat(nov6.getCapitalGain()).isBetween(new BigDecimal("16796.00"), new BigDecimal("16798.50"));

        // Remaining holding contains ONLY the 12 Nov (2.1060) + 19 Nov (2.0869) = 4.1929 units (~₹10,000 invested).
        Holding after = holdings.findById(flexi.getId()).orElseThrow();
        assertThat(after.getQuantity()).isEqualByComparingTo("4.1929");
        assertThat(after.getInvestedValue()).isBetween(new BigDecimal("9999.00"), new BigDecimal("10001.00"));

        // Second run is strictly idempotent.
        BigDecimal gainAfterFirstRun = nov6.getCapitalGain();
        repair.bookRecentMandateDebits(user, null);
        assertThat(txns.findByHoldingIdOrderByTransactionDateAscIdAsc(flexi.getId())).hasSize(ledger.size());
        assertThat(redemptions.findById(nov6.getId()).orElseThrow().getCapitalGain()).isEqualByComparingTo(gainAfterFirstRun);
    }
}
