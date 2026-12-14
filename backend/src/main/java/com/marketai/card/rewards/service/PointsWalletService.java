package com.marketai.card.rewards.service;

import com.marketai.card.entity.CreditCard;
import com.marketai.card.repository.CreditCardRepository;
import com.marketai.card.rewards.api.RewardDtos.*;
import com.marketai.card.rewards.domain.RewardDataStatus;
import com.marketai.card.rewards.domain.ValuationMode;
import com.marketai.card.rewards.spi.RewardProgramView;
import com.marketai.card.rewards.valuation.PointValuation;
import com.marketai.card.rewards.valuation.PointValuator;
import com.marketai.card.rewards.valuation.RedemptionQuote;
import com.marketai.card.service.RewardLedgerService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.*;

/**
 * The balance on each card and what it is worth through each redemption route. Unlike ranking, this
 * values the real balance as it stands: a balance below a route's minimum is shown as not redeemable
 * yet rather than quietly topped up.
 */
@Service
@RequiredArgsConstructor
public class PointsWalletService {

    private final CreditCardRepository cards;
    private final RewardLedgerService ledger;
    private final RewardCatalogService catalogService;
    private final RewardProgramResolver resolver;
    private final MilestoneAssembler milestones;

    public WalletResponse wallet(Long userId, String modeParam, String goal, Map<String, BigDecimal> partnerValues) {
        return wallet(userId, cards.findByUserIdOrderByCreatedAtDesc(userId), modeParam, goal, partnerValues);
    }

    public WalletResponse wallet(Long userId, List<CreditCard> userCards, String modeParam, String goal,
                                 Map<String, BigDecimal> partnerValues) {
        ValuationMode mode = ValuationMode.parse(modeParam);
        RewardCatalog catalog = catalogService.load();
        List<WalletCard> out = new ArrayList<>();
        List<UnvaluedCard> unvalued = new ArrayList<>();
        BigDecimal chosenTotal = BigDecimal.ZERO, floorTotal = BigDecimal.ZERO, bestTotal = BigDecimal.ZERO;

        for (CreditCard card : userCards) {
            Optional<RewardProgramResolver.Match> match = resolver.resolve(catalog, userId, card);
            if (match.isEmpty()) {
                unvalued.add(unvalued(card, "This card's reward programme is not in the valuation data."));
                continue;
            }
            RewardProgramView program = match.get().program();
            if (program.cashbackLike() && program.options().stream().noneMatch(o -> o.valuePerPoint() != null)) {
                unvalued.add(unvalued(card, "This card earns cashback rather than convertible points."));
                continue;
            }
            long balance = ledger.getBalance(card.getId(), card.getPointsBalance());
            PointValuation v = PointValuator.value(program, catalog.partners(), partnerValues, balance, mode, goal, false);

            MilestoneAssembler.Result ms = milestones.assemble(userId, card.getId(), program.programKey(),
                match.get().variantAssumed(), LocalDate.now(), v, mode, null);
            List<String> caveats = new ArrayList<>();
            if (match.get().variantAssumed()) {
                caveats.add("Card variant not confirmed: valued as " + program.programName() + ".");
            }
            caveats.addAll(v.caveats());
            if (program.status() != RewardDataStatus.VERIFIED) {
                caveats.add("Programme terms are " + program.status().name().toLowerCase(Locale.ROOT).replace('_', ' ')
                    + " against the issuer's pages.");
            }
            if (program.expiryMonths() != null) {
                caveats.add("Points expire " + program.expiryMonths() + " months after they are earned.");
            }

            List<WalletOption> options = new ArrayList<>();
            for (RedemptionQuote q : v.all()) {
                options.add(new WalletOption(q.label(), q.type().name(), q.liquidity().name(), scale(q.net()),
                    scale(q.gross()), scale(q.fee()), q.netPerPoint().setScale(4, RoundingMode.HALF_UP), q.redemptions(),
                    q.redeemableNow(), q.usesEstimate(), q.status() == null ? null : q.status().name(), q.sourceUrl(),
                    q.note(), q.type().isTransfer() ? q.partnerUnits() : null, q.unitName(), RouteDescriber.describe(q)));
            }
            options.sort(Comparator.comparing(WalletOption::netValue).reversed());

            BigDecimal chosen = v.chosen() == null ? BigDecimal.ZERO : v.chosen().net();
            BigDecimal floor = v.cashFloor() == null ? BigDecimal.ZERO : v.cashFloor().net();
            BigDecimal best = v.best() == null ? BigDecimal.ZERO : v.best().net();
            chosenTotal = chosenTotal.add(chosen);
            floorTotal = floorTotal.add(floor);
            bestTotal = bestTotal.add(best);

            out.add(new WalletCard(card.getId(), card.getName(), card.getIssuer(), card.getLastFour(),
                program.programKey(), program.programName(), program.currencyName(), balance,
                match.get().variantAssumed(), match.get().alternatives(),
                scale(chosen), RouteDescriber.route(v.chosen()), scale(floor), RouteDescriber.route(v.cashFloor()),
                scale(best), RouteDescriber.route(v.best()), options, program.expiryMonths(),
                new ArrayList<>(new LinkedHashSet<>(caveats)), ms.milestones()));
        }
        out.sort(Comparator.comparing(WalletCard::chosenValue).reversed());
        List<String> notes = List.of(
            "Balances come from your reward ledger, or the balance saved on the card when no ledger entries exist.",
            "Transfer values use estimated rupee-per-mile figures; the cash floor is the amount guaranteed against your bill.");
        return new WalletResponse(mode.name(), goal, out, scale(chosenTotal), scale(floorTotal), scale(bestTotal),
            notes, catalog.partners(), unvalued);
    }

    private UnvaluedCard unvalued(CreditCard card, String reason) {
        long balance = ledger.getBalance(card.getId(), card.getPointsBalance());
        BigDecimal pv = card.getPointValue();
        BigDecimal saved = pv == null ? null : pv.multiply(BigDecimal.valueOf(balance));
        return new UnvaluedCard(card.getId(), card.getName(), card.getIssuer(), card.getLastFour(), card.getNetwork(),
            balance, pv, saved == null ? null : scale(saved), reason);
    }

    private static BigDecimal scale(BigDecimal v) { return v == null ? BigDecimal.ZERO : v.setScale(2, RoundingMode.HALF_UP); }
}
