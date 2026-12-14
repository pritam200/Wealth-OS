package com.marketai.reconciliation.check;

import com.marketai.reconciliation.dto.ReconciliationIssue;
import com.marketai.redemption.entity.MfRedemption;
import com.marketai.redemption.repository.MfRedemptionRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

/**
 * Flags mutual fund redemptions in progress whose bank settlement credit has not arrived within
 * 10 business days of the AMC/RTA redemption request date. Surfaces a reconciliation issue rather
 * than a review queue item so the user can check the AMC payout or bank statement.
 */
@Component
@RequiredArgsConstructor
public class OverdueRedemptionProceedsCheck implements ReconciliationCheck {

    static final int MAX_BUSINESS_DAYS = 10;

    private final MfRedemptionRepository redemptionRepo;
    private Clock clock = Clock.systemDefaultZone();

    void setClock(Clock clock) {
        this.clock = clock;
    }

    @Override public String id() { return "MF_REDEMPTION_PROCEEDS_OVERDUE"; }
    @Override public String domain() { return "PORTFOLIO"; }
    @Override public String description() {
        return "A mutual fund redemption whose units were removed on the request date has not been "
             + "settled by a bank credit within " + MAX_BUSINESS_DAYS + " business days";
    }

    @Override
    public List<ReconciliationIssue> run(Long userId) {
        LocalDate today = LocalDate.now(clock);
        List<ReconciliationIssue> issues = new ArrayList<>();
        for (MfRedemption r : redemptionRepo.findByUserIdAndProceedsStatus(userId, "IN_PROGRESS")) {
            if (r.getRedemptionDate() == null) continue;
            long bizDays = businessDaysBetween(r.getRedemptionDate(), today);
            if (bizDays <= MAX_BUSINESS_DAYS) continue;
            issues.add(ReconciliationIssue.builder()
                .domain(domain())
                .type(id())
                .severity("HIGH")
                .referenceId(r.getId())
                .description(String.format(
                    "Redemption proceeds of ~₹%s for %s (requested %s) have not been matched to a "
                        + "bank credit after %d business days (limit %d). Check your bank statement "
                        + "or AMC payout status so the receivable can be settled.",
                    r.getPendingReceivableAmount().setScale(2, java.math.RoundingMode.HALF_UP).toPlainString(),
                    r.getFundName() != null ? r.getFundName() : r.getSymbol(),
                    r.getRedemptionDate(),
                    bizDays,
                    MAX_BUSINESS_DAYS))
                .build());
        }
        return issues;
    }

    /** Counts weekdays (Mon–Fri) strictly after {@code start} up to and including {@code end}. */
    static long businessDaysBetween(LocalDate start, LocalDate end) {
        if (start == null || end == null || !end.isAfter(start)) return 0;
        long count = 0;
        LocalDate cursor = start.plusDays(1);
        while (!cursor.isAfter(end)) {
            DayOfWeek d = cursor.getDayOfWeek();
            if (d != DayOfWeek.SATURDAY && d != DayOfWeek.SUNDAY) count++;
            cursor = cursor.plusDays(1);
        }
        return count;
    }
}
