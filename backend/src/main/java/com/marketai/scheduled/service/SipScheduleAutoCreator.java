package com.marketai.scheduled.service;

import com.marketai.auth.repository.UserRepository;
import com.marketai.portfolio.entity.Holding;
import com.marketai.portfolio.entity.Transaction;
import com.marketai.portfolio.repository.HoldingRepository;
import com.marketai.portfolio.repository.PortfolioRepository;
import com.marketai.portfolio.repository.TransactionRepository;
import com.marketai.scheduled.entity.RecurringInvestment;
import com.marketai.scheduled.repository.RecurringInvestmentRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Registers a SIP schedule for a mutual fund that is clearly being bought monthly, so
 * "Scheduled investments" and the due / missed reminders work without anyone filling in the
 * form. The only evidence used is the user's own purchase ledger: three or more purchases of a
 * fund about a month apart (25–35 days), the latest within the last 45 days. A fund that
 * already has any schedule (even a paused or cancelled one) is left alone, so a user's edit or
 * deletion is never overwritten. One-off purchases never create a schedule.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class SipScheduleAutoCreator {

    private static final Pattern OPENING_BALANCE =
        Pattern.compile("(?i)imported from cas summary|opening balance");
    /** Purchases of the latest amount, within this share, count towards the pattern. */
    private static final BigDecimal AMOUNT_TOLERANCE = new BigDecimal("0.05");

    private final UserRepository userRepository;
    private final PortfolioRepository portfolioRepository;
    private final HoldingRepository holdingRepository;
    private final TransactionRepository transactionRepository;
    private final RecurringInvestmentRepository recurringRepository;

    /** Daily, early morning, so the day's reminders already include any new schedule. */
    @Scheduled(cron = "0 30 6 * * *")
    public void runForAllUsers() {
        userRepository.findAll().forEach(u -> {
            try {
                int created = createMissingSchedules(u.getId());
                if (created > 0) log.info("Created {} SIP schedule(s) for user {}", created, u.getId());
            } catch (Exception e) {
                log.warn("SIP schedule detection failed for user {}: {}", u.getId(), e.getMessage());
            }
        });
    }

    /** @return how many schedules were created */
    @Transactional
    public int createMissingSchedules(Long userId) {
        List<RecurringInvestment> existing = recurringRepository.findByUserIdOrderByCreatedAtDesc(userId);
        int created = 0;
        for (var portfolio : portfolioRepository.findByUserId(userId)) {
            for (Holding h : holdingRepository.findByPortfolioId(portfolio.getId())) {
                if (h.getSymbol() == null || !h.getSymbol().endsWith(".MF")) continue;
                boolean hasSchedule = existing.stream().anyMatch(r ->
                    r.getLinkedSymbol() != null && r.getLinkedSymbol().equalsIgnoreCase(h.getSymbol()));
                if (hasSchedule) continue;

                List<Transaction> buys = new ArrayList<>();
                for (Transaction t : transactionRepository.findByHoldingIdOrderByTransactionDateAscIdAsc(h.getId())) {
                    if (t.getType() != Transaction.TransactionType.BUY || t.getTransactionDate() == null) continue;
                    if (t.getNotes() != null && OPENING_BALANCE.matcher(t.getNotes()).find()) continue;
                    buys.add(t);
                }
                Detected d = detect(buys, LocalDate.now());
                if (d == null) continue;

                RecurringInvestment ri = RecurringInvestment.builder()
                    .user(userRepository.getReferenceById(userId))
                    .type(RecurringInvestment.Type.SIP)
                    .label(h.getName() != null && !h.getName().isBlank() ? h.getName() : h.getSymbol())
                    .linkedSymbol(h.getSymbol())
                    .amount(d.amount())
                    .startDate(d.startDate())
                    .status("ACTIVE")
                    .build();
                existing.add(recurringRepository.save(ri));
                created++;
            }
        }
        return created;
    }

    record Detected(BigDecimal amount, LocalDate startDate) { }

    /** The monthly run ending at the latest purchase, or null when there is no SIP pattern. */
    static Detected detect(List<Transaction> buys, LocalDate today) {
        // One purchase per date: the largest, in case a fund shows two lines on one day.
        List<Transaction> byDate = buys.stream()
            .collect(java.util.stream.Collectors.toMap(Transaction::getTransactionDate, t -> t,
                (a, b) -> amount(a).compareTo(amount(b)) >= 0 ? a : b))
            .values().stream()
            .sorted(Comparator.comparing(Transaction::getTransactionDate))
            .toList();
        if (byDate.size() < 3) return null;
        Transaction latest = byDate.get(byDate.size() - 1);
        if (ChronoUnit.DAYS.between(latest.getTransactionDate(), today) > 45) return null;

        // Walk back from the latest purchase while each gap is about a month.
        int start = byDate.size() - 1;
        while (start > 0) {
            long gap = ChronoUnit.DAYS.between(byDate.get(start - 1).getTransactionDate(),
                byDate.get(start).getTransactionDate());
            if (gap < 25 || gap > 35) break;
            start--;
        }
        List<Transaction> run = byDate.subList(start, byDate.size());
        if (run.size() < 3) return null;

        BigDecimal amt = amount(latest);
        if (amt.signum() <= 0) return null;
        BigDecimal low = amt.multiply(BigDecimal.ONE.subtract(AMOUNT_TOLERANCE));
        BigDecimal high = amt.multiply(BigDecimal.ONE.add(AMOUNT_TOLERANCE));
        long similar = run.stream().filter(t -> amount(t).compareTo(low) >= 0 && amount(t).compareTo(high) <= 0).count();
        if (similar < 3) return null;

        return new Detected(amt.setScale(0, RoundingMode.HALF_UP), run.get(0).getTransactionDate());
    }

    private static BigDecimal amount(Transaction t) {
        BigDecimal a = t.getTotalAmount();
        return a == null ? BigDecimal.ZERO : a;
    }
}
