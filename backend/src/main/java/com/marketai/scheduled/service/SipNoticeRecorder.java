package com.marketai.scheduled.service;

import com.marketai.auth.repository.UserRepository;
import com.marketai.portfolio.entity.Holding;
import com.marketai.portfolio.repository.HoldingRepository;
import com.marketai.portfolio.repository.PortfolioRepository;
import com.marketai.scheduled.entity.RecurringInvestment;
import com.marketai.scheduled.repository.RecurringInvestmentRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;

/**
 * Turns a "your SIP is due" notice into a scheduled investment, once per fund. The notice names
 * the fund, the amount and the due date, which is all a schedule needs, so a SIP is picked up
 * from its first reminder instead of waiting for three purchases to show a pattern. A fund that
 * already has a schedule (any status) is left alone, so a user's edit, pause or deletion is
 * never overwritten by the next month's reminder.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class SipNoticeRecorder {

    private static final Set<String> NOISE = Set.of("fund", "plan", "option", "scheme", "the", "and", "erstwhile", "formerly");

    private final UserRepository userRepository;
    private final PortfolioRepository portfolioRepository;
    private final HoldingRepository holdingRepository;
    private final RecurringInvestmentRepository recurringRepository;

    /** @return the new schedule's label, or empty when the notice was not new information. */
    @Transactional
    public Optional<String> record(Long userId, SipNoticeParser.Notice n) {
        Set<String> wanted = tokens(n.fundName());
        if (wanted.isEmpty()) return Optional.empty();

        for (RecurringInvestment ri : recurringRepository.findByUserIdOrderByCreatedAtDesc(userId)) {
            if (ri.getType() != RecurringInvestment.Type.SIP) continue;
            if (same(wanted, tokens(ri.getLabel()))) return Optional.empty();
        }

        String symbol = null;
        for (var portfolio : portfolioRepository.findByUserId(userId)) {
            for (Holding h : holdingRepository.findByPortfolioId(portfolio.getId())) {
                if (h.getSymbol() != null && h.getSymbol().endsWith(".MF") && same(wanted, tokens(h.getName()))) {
                    symbol = h.getSymbol();
                }
            }
        }

        recurringRepository.save(RecurringInvestment.builder()
            .user(userRepository.getReferenceById(userId))
            .type(RecurringInvestment.Type.SIP)
            .label(n.fundName())
            .linkedSymbol(symbol)
            .amount(n.amount())
            // The due date in the notice: the monthly day is taken from it, and no earlier
            // instalment is invented, so nothing before it can read as missed.
            .startDate(n.dueDate())
            .status("ACTIVE")
            .build());
        log.info("Registered a SIP schedule from a due notice for user {}: {} ₹{} on {}",
            userId, n.fundName(), n.amount(), n.dueDate());
        return Optional.of(n.fundName());
    }

    /** Same fund and same plan: the shorter name's words all appear in the other, and direct / regular agree. */
    static boolean same(Set<String> a, Set<String> b) {
        if (a.isEmpty() || b.isEmpty()) return false;
        if (a.contains("direct") != b.contains("direct") && (a.contains("regular") || b.contains("regular"))) return false;
        Set<String> small = a.size() <= b.size() ? a : b, large = small == a ? b : a;
        return large.containsAll(small);
    }

    static Set<String> tokens(String name) {
        Set<String> out = new HashSet<>();
        if (name == null) return out;
        for (String t : name.toLowerCase(Locale.ROOT).split("[^a-z0-9]+")) {
            if (t.length() < 3 || NOISE.contains(t)) continue;
            out.add(switch (t) { case "reg" -> "regular"; case "dir" -> "direct"; case "gr", "gro" -> "growth"; default -> t; });
        }
        return out;
    }
}
