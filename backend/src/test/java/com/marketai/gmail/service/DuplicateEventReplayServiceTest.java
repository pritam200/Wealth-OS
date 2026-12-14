package com.marketai.gmail.service;

import com.marketai.common.ledger.Provenance;
import com.marketai.gmail.ledger.EmailFinancialEvent;
import com.marketai.gmail.ledger.EmailFinancialEventRepository;
import com.marketai.gmail.ledger.EventState;
import com.marketai.mf.service.HeldFundResolver;
import com.marketai.portfolio.entity.Holding;
import com.marketai.portfolio.entity.Portfolio;
import com.marketai.portfolio.entity.Transaction;
import com.marketai.portfolio.repository.HoldingRepository;
import com.marketai.portfolio.repository.PortfolioRepository;
import com.marketai.portfolio.repository.TransactionRepository;
import com.marketai.portfolio.service.PortfolioService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class DuplicateEventReplayServiceTest {

    private static final Long USER_ID = 7L;
    private static final Long EQUITY_PORTFOLIO_ID = 25L;
    private static final Long MF_PORTFOLIO_ID = 9L;
    private static final String ASSUMED_OPENING_NOTE = "Assumed opening position (buy date unknown)";
    private static final String CAS_OPENING_NOTE = "Imported from CAS summary (cost value only); buy date unknown";

    private EmailFinancialEventRepository eventRepo;
    private PortfolioRepository portfolioRepo;
    private HoldingRepository holdingRepo;
    private TransactionRepository txnRepo;
    private HeldFundResolver heldFunds;
    private PortfolioService portfolioService;
    private DuplicateEventReplayService replayService;

    private final List<EmailFinancialEvent> storedEvents = new ArrayList<>();
    private final Map<Long, Holding> holdingsById = new LinkedHashMap<>();
    private final List<Transaction> storedTxns = new ArrayList<>();
    private final AtomicLong idSeq = new AtomicLong(1000);

    private Portfolio equityPortfolio;
    private Portfolio mfPortfolio;

    @BeforeEach
    void setup() {
        eventRepo = mock(EmailFinancialEventRepository.class);
        portfolioRepo = mock(PortfolioRepository.class);
        holdingRepo = mock(HoldingRepository.class);
        txnRepo = mock(TransactionRepository.class);
        heldFunds = mock(HeldFundResolver.class);

        equityPortfolio = Portfolio.builder().id(EQUITY_PORTFOLIO_ID).name("Broker A").build();
        mfPortfolio = Portfolio.builder().id(MF_PORTFOLIO_ID).name("Mutual Funds").build();

        when(portfolioRepo.findByIdAndUserId(EQUITY_PORTFOLIO_ID, USER_ID)).thenReturn(Optional.of(equityPortfolio));
        when(portfolioRepo.findByIdAndUserId(MF_PORTFOLIO_ID, USER_ID)).thenReturn(Optional.of(mfPortfolio));

        when(holdingRepo.findById(anyLong())).thenAnswer(inv -> Optional.ofNullable(holdingsById.get(inv.getArgument(0))));
        when(holdingRepo.findByIdAndPortfolioId(anyLong(), anyLong())).thenAnswer(inv -> {
            Holding h = holdingsById.get(inv.getArgument(0));
            return h != null && h.getPortfolio() != null && Objects.equals(h.getPortfolio().getId(), inv.getArgument(1))
                ? Optional.of(h) : Optional.empty();
        });
        when(holdingRepo.findByPortfolioIdAndSymbol(anyLong(), anyString())).thenAnswer(inv -> {
            Long pid = inv.getArgument(0);
            String sym = inv.getArgument(1);
            return holdingsById.values().stream()
                .filter(h -> h.getPortfolio() != null && pid.equals(h.getPortfolio().getId())
                    && sym.equalsIgnoreCase(h.getSymbol()))
                .findFirst();
        });
        when(holdingRepo.save(any(Holding.class))).thenAnswer(inv -> {
            Holding h = inv.getArgument(0);
            if (h.getId() == null) h.setId(idSeq.incrementAndGet());
            holdingsById.put(h.getId(), h);
            return h;
        });

        when(txnRepo.save(any(Transaction.class))).thenAnswer(inv -> {
            Transaction t = inv.getArgument(0);
            if (t.getId() == null) t.setId(idSeq.incrementAndGet());
            storedTxns.removeIf(x -> Objects.equals(x.getId(), t.getId()));
            storedTxns.add(t);
            return t;
        });
        doAnswer(inv -> {
            Transaction t = inv.getArgument(0);
            storedTxns.removeIf(x -> Objects.equals(x.getId(), t.getId()));
            return null;
        }).when(txnRepo).delete(any(Transaction.class));
        when(txnRepo.findByHoldingIdOrderByTransactionDateAscIdAsc(anyLong())).thenAnswer(inv -> {
            Long hid = inv.getArgument(0);
            return storedTxns.stream()
                .filter(t -> t.getHolding() != null && hid.equals(t.getHolding().getId()))
                .sorted(Comparator.comparing(Transaction::getTransactionDate).thenComparing(Transaction::getId))
                .toList();
        });
        when(txnRepo.findForUserBetween(eq(USER_ID), any(LocalDate.class), any(LocalDate.class))).thenAnswer(inv -> {
            LocalDate from = inv.getArgument(1);
            LocalDate to = inv.getArgument(2);
            return storedTxns.stream()
                .filter(t -> t.getTransactionDate() != null
                    && !t.getTransactionDate().isBefore(from) && !t.getTransactionDate().isAfter(to))
                .toList();
        });

        when(eventRepo.findByUserIdAndStateOrderByEventDateAscIdAsc(eq(USER_ID), any(EventState.class))).thenAnswer(inv -> {
            EventState st = inv.getArgument(1);
            return storedEvents.stream()
                .filter(e -> e.getState() == st)
                .sorted(Comparator.comparing(EmailFinancialEvent::getEventDate).thenComparing(EmailFinancialEvent::getId))
                .toList();
        });
        when(eventRepo.findByUserIdAndGmailMessageIdOrderByIdAsc(eq(USER_ID), anyString())).thenAnswer(inv -> {
            String msg = inv.getArgument(1);
            return storedEvents.stream()
                .filter(e -> msg.equals(e.getGmailMessageId()))
                .sorted(Comparator.comparing(EmailFinancialEvent::getId))
                .toList();
        });
        when(eventRepo.save(any(EmailFinancialEvent.class))).thenAnswer(inv -> inv.getArgument(0));

        portfolioService = new PortfolioService(portfolioRepo, holdingRepo, txnRepo, null, null, null, null, null);
        replayService = new DuplicateEventReplayService(eventRepo, portfolioService, txnRepo, heldFunds);
    }

    private Holding addHoldingEntity(Long id, Portfolio p, String symbol, String name, String isin, String qty, String avgPrice) {
        Holding h = Holding.builder()
            .id(id).portfolio(p).symbol(symbol).name(name).isin(isin)
            .quantity(new BigDecimal(qty)).averageCost(new BigDecimal(avgPrice))
            .build();
        holdingsById.put(id, h);
        return h;
    }

    private Transaction addTxn(Long id, Holding h, Transaction.TransactionType type, LocalDate date,
                               String qty, String price, String notes, String msgId, String ref) {
        Provenance prov = msgId == null ? null : Provenance.builder()
            .sourceEmailId(msgId).sourceReference(ref).extractionMethod(Provenance.PDF_LLM).build();
        Transaction t = Transaction.builder()
            .id(id).holding(h).type(type).transactionDate(date)
            .quantity(new BigDecimal(qty)).price(new BigDecimal(price))
            .notes(notes).provenance(prov).build();
        storedTxns.add(t);
        return t;
    }

    private EmailFinancialEvent equityEvent(Long id, EventState state, String msgId, String type, LocalDate date,
                                            String inst, String amount, String ref, String evidence) {
        EmailFinancialEvent e = EmailFinancialEvent.builder()
            .id(id).userId(USER_ID).state(state).gmailMessageId(msgId).attachmentId("att-" + msgId)
            .extractionMethod(Provenance.PDF_LLM).eventType(type).eventDate(date)
            .instrument(inst).amount(new BigDecimal(amount)).reference(ref).evidence(evidence)
            .build();
        storedEvents.add(e);
        return e;
    }

    private EmailFinancialEvent mfEvent(Long id, EventState state, String msgId, String method, String type,
                                        LocalDate date, String inst, String amount, String evidence) {
        EmailFinancialEvent e = EmailFinancialEvent.builder()
            .id(id).userId(USER_ID).state(state).gmailMessageId(msgId)
            .attachmentId(Provenance.PDF_LLM.equals(method) ? "att-" + msgId : null)
            .extractionMethod(method).eventType(type).eventDate(date)
            .instrument(inst).amount(new BigDecimal(amount)).evidence(evidence)
            .build();
        storedEvents.add(e);
        return e;
    }

    @Test
    @DisplayName("replaying TITAN & HDFCAMC partial fills replaces assumed-opening placeholder lots instead of adding to them")
    void assumedOpeningLotReplacedByRealLot() {
        // TITAN: 1 real buy on 18 Nov, 1 real buy on 19 Nov, 3 sold on 8 Dec -> 2-share assumed placeholder lot on 7 Dec; current net qty = 1
        Holding titan = addHoldingEntity(39L, equityPortfolio, "TITAN", "Titan Company Ltd", "INE280A01028", "1", "4745.00");
        addTxn(507L, titan, Transaction.TransactionType.BUY, LocalDate.of(2026, 11, 18), "1", "4740.60", null, "msg-nov18", "603323005");
        addTxn(521L, titan, Transaction.TransactionType.BUY, LocalDate.of(2026, 11, 19), "1", "4564.70", null, "msg-nov19", "600597840");
        addTxn(621L, titan, Transaction.TransactionType.BUY, LocalDate.of(2026, 12, 7), "2", "4750.80", ASSUMED_OPENING_NOTE, null, null);
        addTxn(622L, titan, Transaction.TransactionType.SELL, LocalDate.of(2026, 12, 8), "3", "4750.80", null, "msg-dec08", "900001");

        // HDFCAMC: 1 real buy on 19 Nov, 1-share assumed placeholder on 8 Dec, 1 sold on 9 Dec -> net qty = 1
        Holding hdfcamc = addHoldingEntity(14L, equityPortfolio, "HDFCAMC", "HDFC AMC Ltd", "INE127D01025", "1", "2650.00");
        addTxn(518L, hdfcamc, Transaction.TransactionType.BUY, LocalDate.of(2026, 11, 19), "1", "2620.60", null, "msg-nov19", "201204013");
        addTxn(632L, hdfcamc, Transaction.TransactionType.BUY, LocalDate.of(2026, 12, 8), "1", "2679.20", ASSUMED_OPENING_NOTE, null, null);
        addTxn(633L, hdfcamc, Transaction.TransactionType.SELL, LocalDate.of(2026, 12, 9), "1", "2679.20", null, "msg-dec09", "900002");

        // Sibling IMPORTED events + falsely collapsed DUPLICATE_OF_EXISTING fills
        equityEvent(1603L, EventState.IMPORTED, "msg-nov18", "EQUITY/BUY", LocalDate.of(2026, 11, 18),
            "TITAN COMPANY LIMITE", "4740.60", "603323005", "NSE - M TITAN COMPANY LIMITE BUY 1 4740.6000");
        equityEvent(1604L, EventState.DUPLICATE_OF_EXISTING, "msg-nov18", "EQUITY/BUY", LocalDate.of(2026, 11, 18),
            "TITAN COMPANY LIMITE", "4740.60", "603323006", "NSE - M TITAN COMPANY LIMITE BUY 1 4740.6000");

        equityEvent(1625L, EventState.IMPORTED, "msg-nov19", "EQUITY/BUY", LocalDate.of(2026, 11, 19),
            "TITAN COMPANY LIMITE", "4564.70", "600597840", "NSE - M TITAN COMPANY LIMITE BUY 1 4564.7000");
        equityEvent(1626L, EventState.DUPLICATE_OF_EXISTING, "msg-nov19", "EQUITY/BUY", LocalDate.of(2026, 11, 19),
            "TITAN COMPANY LIMITE", "4564.70", "600597861", "NSE - M TITAN COMPANY LIMITE BUY 1 4564.7000");

        equityEvent(1621L, EventState.IMPORTED, "msg-nov19", "EQUITY/BUY", LocalDate.of(2026, 11, 19),
            "HDFC AMC LIMITED", "2620.60", "201204013", "NSE - M HDFC AMC LIMITED BUY 1 2620.6000");
        equityEvent(1622L, EventState.DUPLICATE_OF_EXISTING, "msg-nov19", "EQUITY/BUY", LocalDate.of(2026, 11, 19),
            "HDFC AMC LIMITED", "2620.60", "201205479", "NSE - M HDFC AMC LIMITED BUY 1 2620.6000");

        var first = replayService.replayForUser(USER_ID);
        assertThat(first.equityBooked()).isEqualTo(3);

        // Both assumed-opening placeholder lots were fully carved & deleted, NOT added to!
        assertThat(storedTxns).noneMatch(t -> ASSUMED_OPENING_NOTE.equals(t.getNotes()));
        assertThat(holdingsById.get(39L).getQuantity()).isEqualByComparingTo("1");
        assertThat(holdingsById.get(14L).getQuantity()).isEqualByComparingTo("1");

        // Real lots were recorded with exact trade references
        assertThat(storedTxns).filteredOn(t -> t.getHolding().getId().equals(39L) && t.getType() == Transaction.TransactionType.BUY)
            .hasSize(4)
            .extracting(t -> t.getProvenance().getSourceReference())
            .containsExactlyInAnyOrder("603323005", "603323006", "600597840", "600597861");
        assertThat(storedTxns).filteredOn(t -> t.getHolding().getId().equals(14L) && t.getType() == Transaction.TransactionType.BUY)
            .hasSize(2)
            .extracting(t -> t.getProvenance().getSourceReference())
            .containsExactlyInAnyOrder("201204013", "201205479");

        // Idempotency: re-running replay books 0
        assertThat(replayService.replayForUser(USER_ID).totalBooked()).isZero();
        // Even if an event were reset to DUPLICATE_OF_EXISTING, isDuplicateTrade still prevents double-booking
        storedEvents.stream().filter(e -> e.getId().equals(1622L)).findFirst().orElseThrow()
            .setState(EventState.DUPLICATE_OF_EXISTING);
        assertThat(replayService.replayForUser(USER_ID).totalBooked()).isZero();
    }

    @Test
    @DisplayName("replaying HEROMOTOCO, FINCABLES, and ATHERENERG partial fills updates units accurately and is idempotent")
    void equityPartialFillsAndIdempotency() {
        Holding hero = addHoldingEntity(130L, equityPortfolio, "HEROMOTOCO.NS", "Hero MotoCorp Ltd", "INE158A01026", "3", "5400.00");
        addTxn(500L, hero, Transaction.TransactionType.BUY, LocalDate.of(2026, 10, 27), "4", "5400.00", "Opening balance", null, null);
        addTxn(522L, hero, Transaction.TransactionType.SELL, LocalDate.of(2026, 11, 23), "1", "5571.00", null, "msg-hero", "205602403");
        equityEvent(1644L, EventState.IMPORTED, "msg-hero", "EQUITY/SELL", LocalDate.of(2026, 11, 23),
            "HERO MOTOCORP LIMITE", "5571.00", "205602403", "NSE - M HERO MOTOCORP LIMITE SELL 1 5571.0000");
        equityEvent(1645L, EventState.DUPLICATE_OF_EXISTING, "msg-hero", "EQUITY/SELL", LocalDate.of(2026, 11, 23),
            "HERO MOTOCORP LIMITE", "5571.00", "205602711", "NSE - M HERO MOTOCORP LIMITE SELL 1 5571.0000");

        Holding ather = addHoldingEntity(127L, equityPortfolio, "ATHERENERG.NS", "Ather Energy Ltd", "INE0LEZ01016", "3", "1950.00");
        addTxn(501L, ather, Transaction.TransactionType.BUY, LocalDate.of(2026, 10, 27), "2", "1950.00", "Opening balance", null, null);
        addTxn(599L, ather, Transaction.TransactionType.BUY, LocalDate.of(2026, 12, 9), "1", "2004.00", null, "msg-ather", "5431552");
        equityEvent(1958L, EventState.IMPORTED, "msg-ather", "EQUITY/BUY", LocalDate.of(2026, 12, 9),
            "ATHER ENERGY LIMITED", "2004.00", "5431552", "NSE - M ATHER ENERGY LIMITED BUY 1 2004.0000");
        equityEvent(1959L, EventState.DUPLICATE_OF_EXISTING, "msg-ather", "EQUITY/BUY", LocalDate.of(2026, 12, 9),
            "ATHER ENERGY LIMITED", "2004.00", "5431821", "NSE - M ATHER ENERGY LIMITED BUY 1 2004.0000");

        Holding fincables = addHoldingEntity(112L, equityPortfolio, "FINCABLES.NS", "Finolex Cables Ltd", "INE235A01022", "77", "1200.00");
        addTxn(460L, fincables, Transaction.TransactionType.BUY, LocalDate.of(2026, 10, 27), "88", "1200.00", "Opening balance", null, null);
        addTxn(464L, fincables, Transaction.TransactionType.SELL, LocalDate.of(2026, 11, 12), "11", "1271.40", null, "msg-fin", "205243080");
        equityEvent(1528L, EventState.IMPORTED, "msg-fin", "EQUITY/SELL", LocalDate.of(2026, 11, 12),
            "FINOLEX CABLES LTD", "13985.40", "205243080", "NSE - M FINOLEX CABLES LTD SELL 11 1271.4000");
        equityEvent(1529L, EventState.DUPLICATE_OF_EXISTING, "msg-fin", "EQUITY/SELL", LocalDate.of(2026, 11, 12),
            "FINOLEX CABLES LTD", "13985.40", "205243085", "NSE - M FINOLEX CABLES LTD SELL 11 1271.4000");
        equityEvent(1530L, EventState.DUPLICATE_OF_EXISTING, "msg-fin", "EQUITY/SELL", LocalDate.of(2026, 11, 12),
            "FINOLEX CABLES LTD", "5085.60", "205243086", "NSE - M FINOLEX CABLES LTD SELL 4 1271.4000");
        equityEvent(1531L, EventState.DUPLICATE_OF_EXISTING, "msg-fin", "EQUITY/SELL", LocalDate.of(2026, 11, 12),
            "FINOLEX CABLES LTD", "17799.60", "205243087", "NSE - M FINOLEX CABLES LTD SELL 14 1271.4000");

        var first = replayService.replayForUser(USER_ID);
        assertThat(first.equityBooked()).isEqualTo(5);
        assertThat(holdingsById.get(130L).getQuantity()).isEqualByComparingTo("2");   // 3 -> 2
        assertThat(holdingsById.get(127L).getQuantity()).isEqualByComparingTo("4");   // 3 -> 4
        assertThat(holdingsById.get(112L).getQuantity()).isEqualByComparingTo("48");  // 77 -> 48

        // Second run is a complete no-op
        assertThat(replayService.replayForUser(USER_ID).totalBooked()).isZero();
    }

    @Test
    @DisplayName("SBI Aggressive Hybrid daily Rs 499.98 SIP replay reconciles exactly to CAS 403.198 on 2026-12-09")
    void sbiDailySipReconcilesToCas403198() {
        // Initial state matching Neon: opening lot (2026-10-14) + Oct 14..26 + 6 booked Mondays = 369.505 units
        Holding sbi = addHoldingEntity(90L, mfPortfolio, "MF_119827", "SBI Aggressive Hybrid Fund - Direct Growth", "INF200K01UT4", "369.505", "343.00");
        addTxn(90L, sbi, Transaction.TransactionType.BUY, LocalDate.of(2026, 10, 14), "349.284", "342.1285", CAS_OPENING_NOTE, null, null);
        // Oct 14..26 (8 instalments = 11.853) + 6 Mondays (02-Nov, 09-Nov, 16-Nov, 23-Nov, 30-Nov, 07-Dec = 8.368) -> total 369.505
        String[][] booked = {
            {"2026-10-14", "1.474", "339.2972"}, {"2026-10-15", "1.467", "340.7121"}, {"2026-10-16", "1.462", "341.9807"},
            {"2026-10-19", "1.471", "339.8338"}, {"2026-10-21", "1.484", "336.9193"}, {"2026-10-22", "1.492", "335.0047"},
            {"2026-10-23", "1.507", "331.7540"}, {"2026-10-26", "1.496", "334.2095"},
            {"2026-11-02", "1.457", "343.2559"}, {"2026-11-09", "1.396", "358.2684"}, {"2026-11-16", "1.390", "359.5728"},
            {"2026-11-23", "1.387", "360.4630"}, {"2026-11-30", "1.365", "366.3226"}, {"2026-12-07", "1.373", "364.2625"}
        };
        long txId = 300;
        for (String[] b : booked) {
            addTxn(txId++, sbi, Transaction.TransactionType.BUY, LocalDate.parse(b[0]), b[1], b[2], null, "booked-" + b[0], null);
        }

        var held = new HeldFundResolver.Held(mfPortfolio, sbi);
        when(heldFunds.find(eq(USER_ID), argThat(s -> s != null && s.toLowerCase().contains("sbi aggressive hybrid")), any(), isNull()))
            .thenReturn(Optional.of(held));

        // 1. Pre-opening-lot event (must be skipped by predatesOpeningLot)
        mfEvent(7L, EventState.DUPLICATE_OF_EXISTING, "m-pre", Provenance.EMAIL_LLM, "MF/PURCHASE",
            LocalDate.of(2026, 9, 25), "SBI Aggressive Hybrid Fund - Direct Growth", "499.98",
            "processed your purchase in SBI Aggressive Hybrid Fund - Direct Growth for value date 25-Sep-2026 for Rs. 499.98 at NAV of 344.1641 for units 1.453 in Folio No. ****5953");

        // 2. Already-booked Monday (must be skipped by isDuplicateFundPurchase)
        mfEvent(1358L, EventState.DUPLICATE_OF_EXISTING, "m-mon", Provenance.PDF_LLM, "MF/PURCHASE",
            LocalDate.of(2026, 11, 2), "SBI Aggressive Hybrid Fund - Direct Growth", "499.98",
            "02-Nov-2026 Purchase - Systematic-Normal - Instalment 252/1303 499.98 343.2559 343.2559 1.457 368.517");

        // 3. The 24 missed Tue-Fri instalments from 2026-10-27 to 2026-12-09 (exact units sum = 33.693 -> 369.505 + 33.693 = 403.198!)
        String[][] missedToCas = {
            {"2026-10-27", "336.0053", "1.488"}, {"2026-10-28", "335.7005", "1.489"}, {"2026-10-29", "339.6339", "1.472"},
            {"2026-10-30", "339.2046", "1.474"}, {"2026-11-03", "345.6516", "1.446"}, {"2026-11-04", "348.5143", "1.435"},
            {"2026-11-05", "354.0520", "1.412"}, {"2026-11-06", "356.7154", "1.402"}, {"2026-11-11", "359.9901", "1.389"},
            {"2026-11-12", "361.1584", "1.384"}, {"2026-11-13", "359.5746", "1.390"}, {"2026-11-17", "361.3961", "1.383"},
            {"2026-11-18", "359.6295", "1.390"}, {"2026-11-19", "362.1075", "1.381"}, {"2026-11-20", "364.6384", "1.371"},
            {"2026-11-25", "363.0949", "1.377"}, {"2026-11-26", "362.7032", "1.378"}, {"2026-11-27", "361.6198", "1.383"},
            {"2026-12-01", "364.9866", "1.370"}, {"2026-12-02", "362.8920", "1.378"}, {"2026-12-03", "363.0185", "1.377"},
            {"2026-12-04", "362.9049", "1.378"}, {"2026-12-08", "364.5158", "1.372"}, {"2026-12-09", "363.9675", "1.374"}
        };
        long evId = 1300;
        for (String[] row : missedToCas) {
            LocalDate d = LocalDate.parse(row[0]);
            String inst = row[0].equals("2026-10-28") ? "LD24G SBI AGGRESSIVE HYBRID FUND - DIRECT GROWTH"
                : "SBI Aggressive Hybrid Fund - Direct Growth";
            // RTA PDF row
            mfEvent(evId++, EventState.DUPLICATE_OF_EXISTING, "pdf-" + row[0], Provenance.PDF_LLM, "MF/SIP",
                d, inst, "499.98",
                row[0] + " Purchase - Systematic-Normal - Instalment 250/1303 499.98 " + row[1] + " " + row[1] + " " + row[2] + " 380.000");
            // Duplicate same-day AMC email alert (must NOT double-book!)
            mfEvent(evId++, EventState.DUPLICATE_OF_EXISTING, "eml-" + row[0], Provenance.EMAIL_LLM, "MF/PURCHASE",
                d, "SBI Aggressive Hybrid Fund - Direct Growth", "499.98",
                "processed your purchase in SBI Aggressive Hybrid Fund - Direct Growth for value date " + row[0]
                    + " for Rs. 499.98 at NAV of " + row[1] + " for units " + row[2] + " in Folio No. ****5953");
        }
        // 4. Two post-CAS instalments (10-Dec and 11-Dec, email-only)
        mfEvent(2010L, EventState.DUPLICATE_OF_EXISTING, "eml-2026-12-10", Provenance.EMAIL_LLM, "MF/PURCHASE",
            LocalDate.of(2026, 12, 10), "SBI Aggressive Hybrid Fund - Direct Growth", "499.98",
            "processed your purchase in SBI Aggressive Hybrid Fund - Direct Growth for value date 10-Dec-2026 for Rs. 499.98 at NAV of 361.7912 for units 1.382 in Folio No. ****5953");
        mfEvent(2019L, EventState.DUPLICATE_OF_EXISTING, "eml-2026-12-11", Provenance.EMAIL_LLM, "MF/PURCHASE",
            LocalDate.of(2026, 12, 11), "SBI Aggressive Hybrid Fund - Direct Growth", "499.98",
            "processed your purchase in SBI Aggressive Hybrid Fund - Direct Growth for value date 11-Dec-2026 for Rs. 499.98 at NAV of 363.4303 for units 1.376 in Folio No. ****5953");

        // Dry-run first: computes exact +36.451 units delta without mutating DB
        Map<Long, BigDecimal> dryDelta = new LinkedHashMap<>();
        var dryActions = replayService.planOrApply(USER_ID, false, dryDelta);
        assertThat(dryActions).hasSize(26);
        assertThat(dryDelta.get(90L)).isEqualByComparingTo("36.451");
        assertThat(holdingsById.get(90L).getQuantity()).isEqualByComparingTo("369.505");

        // Apply replay
        var applied = replayService.replayForUser(USER_ID);
        assertThat(applied.mfBooked()).isEqualTo(26);

        // Units through CAS date 2026-12-09 MUST equal 403.198 exactly!
        BigDecimal unitsAsOfCas = storedTxns.stream()
            .filter(t -> t.getHolding().getId().equals(90L) && !t.getTransactionDate().isAfter(LocalDate.of(2026, 12, 9)))
            .map(Transaction::getQuantity)
            .reduce(BigDecimal.ZERO, BigDecimal::add);
        assertThat(unitsAsOfCas).isEqualByComparingTo("403.198");

        // Total units including 10-Dec & 11-Dec = 405.956
        assertThat(holdingsById.get(90L).getQuantity()).isEqualByComparingTo("405.956");

        // Replay is strictly idempotent
        assertThat(replayService.replayForUser(USER_ID).totalBooked()).isZero();
    }
}
