package com.marketai.card.benefits.api;

import com.marketai.auth.entity.User;
import com.marketai.card.benefits.api.BenefitDtos.*;
import com.marketai.card.benefits.service.CardBenefitQueryService;
import com.marketai.card.benefits.service.CardBenefitRefreshService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;

/**
 * Credit-card benefits read from the banks' own documents. Reads are scoped to the signed-in
 * user's cards; refreshing re-reads the bank sources for those cards (the weekly timer does the
 * same for everyone).
 */
@RestController
@RequestMapping("/api/cards")
public class CardBenefitController {

    private final CardBenefitQueryService query;
    private final CardBenefitRefreshService refresh;

    public CardBenefitController(CardBenefitQueryService query, CardBenefitRefreshService refresh) {
        this.query = query; this.refresh = refresh;
    }

    @GetMapping("/benefits")
    public List<CardBenefitsDto> all(@AuthenticationPrincipal User user) {
        return query.allCards(user.getId());
    }

    @GetMapping("/{cardId}/benefits")
    public CardBenefitsDto one(@AuthenticationPrincipal User user, @PathVariable Long cardId) {
        return query.card(user.getId(), cardId);
    }

    @GetMapping("/{cardId}/benefits/history")
    public List<VersionDto> history(@AuthenticationPrincipal User user, @PathVariable Long cardId,
                                    @RequestParam(defaultValue = "50") int limit) {
        return query.history(user.getId(), cardId, limit);
    }

    /** The user says which variant a card is when its name does not settle it. */
    @PutMapping("/{cardId}/benefits/variant")
    public CardBenefitsDto chooseVariant(@AuthenticationPrincipal User user, @PathVariable Long cardId,
                                         @RequestBody VariantRequest body) {
        if (body == null || body.productKey() == null) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "productKey is required");
        return query.chooseVariant(user.getId(), cardId, body.productKey());
    }

    /**
     * Starts a refresh in the background and returns at once (202). Poll {@code /benefits/runs/{id}}
     * for the result. 409 when a refresh is already running.
     *
     * @param cardId limit the refresh to one card's product(s)
     * @param force  re-read documents even if they have not changed
     */
    @PostMapping("/benefits/refresh")
    public ResponseEntity<RefreshResponse> refreshAll(@AuthenticationPrincipal User user,
                                                      @RequestParam(required = false) Long cardId,
                                                      @RequestParam(defaultValue = "false") boolean force) {
        if (cardId != null) query.card(user.getId(), cardId);   // 404 for a card that is not theirs
        return respond(refresh.startManual(user.getId(), cardId, force));
    }

    @PostMapping("/{cardId}/benefits/refresh")
    public ResponseEntity<RefreshResponse> refreshOne(@AuthenticationPrincipal User user, @PathVariable Long cardId,
                                                      @RequestParam(defaultValue = "false") boolean force) {
        query.card(user.getId(), cardId);
        return respond(refresh.startManual(user.getId(), cardId, force));
    }

    @GetMapping("/benefits/runs")
    public List<RunDto> runs(@RequestParam(defaultValue = "20") int limit) {
        return query.runs(limit);
    }

    @GetMapping("/benefits/runs/{id}")
    public RunDto run(@PathVariable Long id) {
        return query.run(id);
    }

    @GetMapping("/benefits/status")
    public StatusDto status() {
        return query.status();
    }

    private static ResponseEntity<RefreshResponse> respond(CardBenefitRefreshService.Started s) {
        RefreshResponse body = new RefreshResponse(s.started(), s.runId(), s.message());
        if (s.started()) return ResponseEntity.accepted().body(body);
        return ResponseEntity.status(s.runId() == null && s.message().contains("already running") ? HttpStatus.CONFLICT : HttpStatus.UNPROCESSABLE_ENTITY).body(body);
    }
}
