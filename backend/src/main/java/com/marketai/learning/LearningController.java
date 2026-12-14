package com.marketai.learning;

import com.marketai.auth.entity.User;
import com.marketai.mf.service.MfSchemeLinkService;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * What the importer has learned from your answers: list it, forget it (reversible), teach a spelling by hand.
 * Forgetting only stops a rule applying; the record of where it came from stays.
 */
@RestController
@RequestMapping("/api/learning")
@RequiredArgsConstructor
public class LearningController {

    private final InstrumentAliasService aliases;
    private final DocKindRuleService docKinds;
    private final LearnedFieldRuleService fieldRules;
    private final ExtractionExampleService examples;
    private final ParserGapService gaps;
    private final ReviewLearningService learning;

    @Autowired(required = false)
    private MfSchemeLinkService schemeLinks;

    @Autowired(required = false)
    private com.marketai.gmail.service.SipMandateService mandates;

    /** One line in the "remembered decisions" list, whatever kind of rule it is. */
    public record RuleView(String type, Long id, String summary, String status, int confirmCount, boolean appliesNow,
                           Long sourceReviewItemId, LocalDateTime updatedAt) { }

    @GetMapping("/rules")
    public List<RuleView> rules(@AuthenticationPrincipal User user) {
        Long uid = user.getId();
        List<RuleView> out = new ArrayList<>();
        for (InstrumentAlias a : aliases.list(uid)) {
            out.add(new RuleView("ALIAS", a.getId(), "“" + a.getRawNameNorm() + "” is " + (a.getResolvedName() != null ? a.getResolvedName() : a.getResolvedCode()),
                a.getStatus().name(), a.getConfirmCount(), a.getStatus() == LearningStatus.ACTIVE, a.getSourceReviewItemId(), a.getUpdatedAt()));
        }
        for (DocKindRule r : docKinds.list(uid)) {
            out.add(new RuleView("DOC_KIND", r.getId(), "Mail from " + r.getSenderDomain() + " like “" + r.getSubjectShape() + "” is "
                + (r.getDocKind() == DocKindRule.Kind.STATEMENT_ONLY ? "a statement that books nothing" : "not a transaction"),
                r.getStatus().name(), r.getConfirmCount(), r.applies(), r.getSourceReviewItemId(), r.getUpdatedAt()));
        }
        for (LearnedFieldRule r : fieldRules.list(uid)) {
            out.add(new RuleView("FIELD", r.getId(), describe(r), r.getStatus().name(), r.getConfirmCount(), r.applies(),
                r.getSourceReviewItemId(), r.getUpdatedAt()));
        }
        if (mandates != null) {
            for (SipMandateRule r : mandates.list(uid)) {
                out.add(new RuleView("MANDATE", r.getId(), "Debits of ₹" + r.getAmount().stripTrailingZeros().toPlainString() + " on bank account ending "
                    + r.getBankLast4() + " under this mandate go to " + r.getSchemeName() + " (folio ending " + r.getFolioTail() + "): "
                    + r.getEvidenceNote(), r.getStatus().name(), r.getEvidenceCount(), r.applies(), null, r.getUpdatedAt()));
            }
        }
        out.sort(Comparator.comparing(RuleView::updatedAt, Comparator.nullsLast(Comparator.reverseOrder())));
        return out;
    }

    static String describe(LearnedFieldRule r) {
        String from = r.getSenderDomain() + " “" + r.getSubjectShape() + "”";
        return switch (r.getFieldName()) {
            case "merchant" -> "For " + from + ": read the merchant “" + r.getFromValue() + "” as “" + r.getToValue() + "”";
            case "sub_type" -> "For " + from + ": treat it as " + (r.getToValue() == null ? "" : r.getToValue().toLowerCase(Locale.ROOT).replace('_', ' '));
            case "amount_inr" -> "For " + from + ": the amount is figure " + (r.getSlotIndex() == null ? "?" : r.getSlotIndex() + 1) + " on the line";
            default -> "HEADER_DATE".equals(r.getDerivation())
                ? "For " + from + ": date the rows from the statement's " + (r.getToValue() == null ? "" : r.getToValue().toLowerCase(Locale.ROOT).replace('_', ' '))
                : "For " + from + ": the date is date " + (r.getSlotIndex() == null ? "?" : r.getSlotIndex() + 1) + " on the line";
        };
    }

    @GetMapping("/aliases")
    public List<InstrumentAlias> aliases(@AuthenticationPrincipal User user) { return aliases.list(user.getId()); }

    @GetMapping("/doc-kind-rules")
    public List<DocKindRule> docKindRules(@AuthenticationPrincipal User user) { return docKinds.list(user.getId()); }

    @GetMapping("/field-rules")
    public List<LearnedFieldRule> fieldRules(@AuthenticationPrincipal User user) { return fieldRules.list(user.getId()); }

    @GetMapping("/gaps")
    public List<ParserGap> gaps(@AuthenticationPrincipal User user) { return gaps.list(user.getId()); }

    @GetMapping("/examples")
    public List<ExtractionExample> examples(@AuthenticationPrincipal User user) { return examples.list(user.getId()); }

    /** The stored readings as regression fixtures: the masked line and the JSON it must produce. */
    @GetMapping("/examples/export")
    public List<ExtractionExampleService.Fixture> export(@AuthenticationPrincipal User user) { return examples.export(user.getId()); }

    /** Stops a learned rule applying. {@code type}: ALIAS, DOC_KIND, FIELD, EXAMPLE or MANDATE (a forgotten mandate also takes back the purchases it estimated). */
    @DeleteMapping("/{type}/{id}")
    public ResponseEntity<Void> forget(@AuthenticationPrincipal User user, @PathVariable String type, @PathVariable Long id) {
        return setStatus(user, type, id, LearningStatus.REVOKED);
    }

    @PostMapping("/{type}/{id}/restore")
    public ResponseEntity<Void> restore(@AuthenticationPrincipal User user, @PathVariable String type, @PathVariable Long id) {
        return setStatus(user, type, id, LearningStatus.ACTIVE);
    }

    private ResponseEntity<Void> setStatus(User user, String type, Long id, LearningStatus status) {
        Long uid = user.getId();
        boolean ok = switch (type.toUpperCase(Locale.ROOT)) {
            case "ALIAS" -> aliases.setStatus(uid, id, status);
            case "DOC_KIND" -> docKinds.setStatus(uid, id, status);
            case "FIELD" -> fieldRules.setStatus(uid, id, status);
            case "EXAMPLE" -> examples.setStatus(uid, id, status);
            case "MANDATE" -> mandates != null && mandates.setStatus(uid, id, status);
            default -> throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "type must be ALIAS, DOC_KIND, FIELD, EXAMPLE or MANDATE");
        };
        if (!ok) return ResponseEntity.notFound().build();
        learning.changed(uid, type + " " + id + " " + status);
        return ResponseEntity.noContent().build();
    }

    public record TeachAlias(String rawName, String schemeName, String folio) { }

    /**
     * Teaches a fund-name spelling by hand: {@code schemeName} must resolve confidently against the AMFI list,
     * otherwise nothing is learned. The queue is then read again, and what it settles books on its own.
     */
    @PostMapping("/aliases")
    public ResponseEntity<Map<String, Object>> teach(@AuthenticationPrincipal User user, @RequestBody TeachAlias req) {
        if (req == null || req.rawName() == null || req.schemeName() == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "rawName and schemeName are required");
        }
        String code = schemeLinks == null ? null : schemeLinks.resolveSchemeCodeByFundName(req.schemeName()).orElse(null);
        if (code == null) {
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "That scheme name could not be matched to a single fund on the AMFI list");
        }
        String isin = schemeLinks.isinOf(code).orElse(null);
        boolean changed = aliases.learn(user.getId(), InstrumentAlias.Kind.SCHEME, req.rawName(), req.folio(), code, isin, req.schemeName(), null);
        if (changed) learning.changed(user.getId(), "alias taught by hand");
        return ResponseEntity.ok(Map.of("learned", changed, "schemeCode", code));
    }
}
