package com.marketai.reconciliation.check;

import com.marketai.portfolio.entity.Portfolio;
import com.marketai.portfolio.repository.PortfolioRepository;
import com.marketai.reconciliation.dto.ReconciliationIssue;
import com.marketai.reconciliation.entity.BrokerHoldingsSnapshot;
import com.marketai.reconciliation.repository.BrokerHoldingsSnapshotRepository;
import com.marketai.reconciliation.service.BrokerStatementDiffService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Lists every way a portfolio differs from the newest broker holdings statement the user saved for
 * it: a share the statement has and the app doesn't (MISSING_IN_APP), a share the app has and the
 * statement doesn't (MISSING_IN_STATEMENT), a different quantity (QTY_MISMATCH), and one share held
 * under two listings (DUPLICATE_LISTING). A portfolio with no saved statement has nothing to check.
 */
@Component
@RequiredArgsConstructor
public class BrokerStatementDifferenceCheck implements ReconciliationCheck {

    public static final String ID = "BROKER_STATEMENT_DIFFERENCE";

    private final PortfolioRepository portfolioRepo;
    private final BrokerHoldingsSnapshotRepository snapshotRepo;
    private final BrokerStatementDiffService diffService;

    @Override public String id() { return ID; }
    @Override public String domain() { return "PORTFOLIO"; }
    @Override public String description() {
        return "Holdings that differ from the broker's holdings statement saved for the portfolio, or that "
             + "are held under two listings of the same share";
    }

    @Override
    public List<ReconciliationIssue> run(Long userId) {
        List<ReconciliationIssue> issues = new ArrayList<>();
        for (Portfolio p : portfolioRepo.findByUserId(userId)) {
            Optional<BrokerHoldingsSnapshot> snapshot =
                snapshotRepo.findFirstByUserIdAndPortfolioIdOrderByAsOfDescIdDesc(userId, p.getId());
            if (snapshot.isEmpty()) continue;
            String asOf = snapshot.get().getAsOf().toString();
            List<BrokerStatementDiffService.Line> lines =
                diffService.compare(p, diffService.readRows(snapshot.get()));
            for (BrokerStatementDiffService.Line l : lines) {
                Long ref = l.getHoldingIds().isEmpty() ? null : l.getHoldingIds().get(0);
                String sym = l.getSymbol();
                switch (l.getStatus()) {
                    case MISSING_IN_APP -> issues.add(issue(p, "MISSING_IN_APP", "HIGH", null,
                        String.format("%s's statement of %s holds %s %s shares; the app has none.",
                            p.getName(), asOf, qty(l.getStatementQuantity()), sym)));
                    case MISSING_IN_STATEMENT -> issues.add(issue(p, "MISSING_IN_STATEMENT", "HIGH", ref,
                        String.format("The app holds %s %s shares in %s; the statement of %s has none.",
                            qty(l.getAppQuantity()), sym, p.getName(), asOf)));
                    case QTY_MISMATCH -> issues.add(issue(p, "QTY_MISMATCH", "HIGH", ref,
                        String.format("%s in %s: the app holds %s shares, the statement of %s has %s.",
                            sym, p.getName(), qty(l.getAppQuantity()), asOf, qty(l.getStatementQuantity()))));
                    default -> { }
                }
                if (!l.getDuplicateListings().isEmpty()) {
                    issues.add(issue(p, "DUPLICATE_LISTING", "LOW", ref,
                        String.format("%s is held in %s under %d listings (%s); merge them so it counts once.",
                            sym, p.getName(), l.getDuplicateListings().size() + 1,
                            String.join(", ", l.getDuplicateListings()))));
                }
            }
        }
        return issues;
    }

    private ReconciliationIssue issue(Portfolio p, String type, String severity, Long referenceId, String description) {
        return ReconciliationIssue.builder()
            .domain("PORTFOLIO").type(type).severity(severity).referenceId(referenceId)
            .description(description).checkId(ID).build();
    }

    private static String qty(BigDecimal q) {
        return q == null ? "0" : q.stripTrailingZeros().toPlainString();
    }
}
