package com.marketai.card.rewards.api;

import com.marketai.auth.entity.User;
import com.marketai.card.rewards.api.RewardDtos.*;
import com.marketai.card.rewards.service.*;
import com.marketai.card.rewards.spi.RewardProgramView;
import com.marketai.card.rewards.spi.TransferPartnerView;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.Collection;

@RestController
@RequestMapping("/api/cards/rewards")
@RequiredArgsConstructor
public class RewardsController {

    private final BestCardService bestCard;
    private final PointsWalletService wallet;
    private final RewardCatalogService catalog;
    private final CardMilestoneService cardMilestones;
    private final CardCatalogService cardCatalog;

    /** Ranks the user's cards for one purchase by points earned and what those points are worth. */
    @PostMapping("/best-card")
    public BestCardResponse bestCard(@AuthenticationPrincipal User user, @Valid @RequestBody BestCardRequest req) {
        return bestCard.rank(user.getId(), req);
    }

    @PostMapping("/wallet")
    public WalletResponse wallet(@AuthenticationPrincipal User user, @RequestBody(required = false) BestCardRequest req) {
        BestCardRequest r = req != null ? req : new BestCardRequest();
        return wallet.wallet(user.getId(), r.getMode(), r.getGoal(), r.getPartnerValues());
    }

    /** Progress on each stored milestone for one card, counted from its recorded transactions. */
    @GetMapping("/cards/{cardId}/milestones")
    public CardMilestonesResponse milestones(@AuthenticationPrincipal User user, @PathVariable Long cardId,
                                             @RequestParam(required = false) String mode) {
        return cardMilestones.milestones(user.getId(), cardId, mode, null);
    }

    /** Saves the date the card was issued (null clears it); welcome and card-year milestones count from it. */
    @PutMapping("/cards/{cardId}/issue-date")
    public CardMilestonesResponse setIssueDate(@AuthenticationPrincipal User user, @PathVariable Long cardId,
                                               @RequestBody IssueDateRequest req) {
        cardMilestones.setIssueDate(user.getId(), cardId, req.issueDate());
        return cardMilestones.milestones(user.getId(), cardId, null, null);
    }

    /** Every stored term of one card in six buckets, with source, verified date and status, plus its changelog. */
    @GetMapping("/cards/{cardId}/catalog")
    public CardCatalogResponse catalog(@AuthenticationPrincipal User user, @PathVariable Long cardId) {
        return cardCatalog.catalog(user.getId(), cardId);
    }

    @GetMapping("/programs")
    public Collection<RewardProgramView> programs() {
        return catalog.load().programs().values();
    }

    @GetMapping("/partners")
    public Collection<TransferPartnerView> partners() {
        return catalog.load().partners().values();
    }
}
