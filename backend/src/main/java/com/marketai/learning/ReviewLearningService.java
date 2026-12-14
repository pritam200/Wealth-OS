package com.marketai.learning;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.marketai.ai.intel.EmailIntelType;
import com.marketai.ai.review.dto.ReviewDecisionRequest;
import com.marketai.ai.review.entity.EmailReviewItem;
import com.marketai.ai.review.entity.ReviewGroup;
import com.marketai.gmail.parser.ParsedEmail;
import com.marketai.mf.service.MfSchemeLinkService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;

import java.util.Locale;

/**
 * What the importer learns from a person's answer in the review queue. One place decides which answers teach what,
 * so the safety rules sit together: nothing is learned from a decision the system took itself, a figure is never
 * learned from a single ambiguous signal, and everything learned names the item it came from and can be revoked.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class ReviewLearningService {

    /** The note on a decision the remembered-decisions rule took, which is not a fresh answer from the person. */
    public static final String RULE_DECIDED_NOTE = "Decided like the earlier";

    private static final ObjectMapper JSON = new ObjectMapper().findAndRegisterModules()
        .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

    private final InstrumentAliasService aliases;
    private final DocKindRuleService docKinds;
    private final LearnedFieldRuleService fieldRules;
    private final ExtractionExampleService examples;
    private final ParserGapService gaps;
    private final ApplicationEventPublisher events;

    @Autowired(required = false)
    private MfSchemeLinkService schemeLinks;

    public void afterDecision(Long userId, EmailReviewItem item, String decision, ReviewDecisionRequest req,
                              LearnedFieldRuleService.Before before) {
        try {
            if (req.getNote() != null && req.getNote().startsWith(RULE_DECIDED_NOTE)) return;
            boolean changed = false;
            switch (decision) {
                case "ACCEPT", "EDIT" -> {
                    changed |= learnAlias(userId, item);
                    examples.record(userId, item, "EDIT".equals(decision) ? req : null, ExtractionExample.USER_EDIT);
                    if ("EDIT".equals(decision) && !Boolean.FALSE.equals(req.getRememberCorrection())) {
                        changed |= !fieldRules.learnFromEdit(userId, item, before, req, Boolean.TRUE.equals(req.getAlwaysDoThis())).isEmpty();
                    }
                    changed |= gaps.resolveRepresentedBy(userId, item.getId()) > 0;
                }
                case "REJECT" -> {
                    boolean explicit = Boolean.TRUE.equals(req.getNotATransaction());
                    ReviewGroup group = ReviewGroup.of(item.getReviewReason());
                    boolean eligible = explicit || group == ReviewGroup.NEEDS_DETAILS || group == ReviewGroup.OTHER;
                    if (eligible) {
                        DocKindRule.Kind kind = EmailIntelType.STATEMENT_ONLY.name().equals(item.getProposedType())
                            ? DocKindRule.Kind.STATEMENT_ONLY : DocKindRule.Kind.NOT_A_TRANSACTION;
                        changed |= docKinds.learn(userId, item.getSender(), item.getSubject(), kind, item.getId(), explicit)
                            .map(DocKindRule::applies).orElse(false);
                    }
                    changed |= gaps.resolveRepresentedBy(userId, item.getId()) > 0;
                }
                default -> { }
            }
            if (changed) events.publishEvent(new LearningChanged(userId, "decision on item " + item.getId()));
        } catch (RuntimeException e) {
            log.warn("Nothing learned from the decision on review item {}: {}", item.getId(), e.toString());
        }
    }

    /** Remembers how a spelling the importer had to guess at was settled, from the booked record the person confirmed. */
    boolean learnAlias(Long userId, EmailReviewItem item) {
        ParsedEmail pe = readPayload(item.getParsedPayload());
        if (pe == null || pe.getType() == null) return false;
        JsonNode fields = LearnedFieldRuleService.parse(item.getExtractedFields());
        if (fields == null) return false;
        String instrument = text(fields, "instrument_type");
        boolean mf = "MF".equalsIgnoreCase(instrument);
        if (mf) {
            String raw = text(fields, "scheme_name");
            String resolved = pe.getFundName() != null ? pe.getFundName() : pe.getSymbol();
            if (raw == null || resolved == null) return false;
            String code = schemeLinks == null ? null : schemeLinks.resolveSchemeCodeByFundName(resolved).orElse(null);
            return aliases.learn(userId, InstrumentAlias.Kind.SCHEME, raw, pe.getFolio(), code == null ? "HELD" : code, pe.getIsin(), resolved, item.getId());
        }
        boolean equity = switch (pe.getType()) {
            case TRADE_BUY, TRADE_SELL, DIVIDEND, CORPORATE_ACTION -> true;
            default -> false;
        };
        if (!equity || pe.getSymbol() == null) return false;
        String raw = firstNonBlank(text(fields, "symbol"), text(fields, "company_name"), text(fields, "scheme_name"));
        if (raw == null) return false;
        return aliases.learn(userId, InstrumentAlias.Kind.EQUITY, raw, null, pe.getSymbol(), pe.getIsin(), pe.getSymbol(), item.getId());
    }

    /** Announces that learned rules changed, so the queue is read again. */
    public void changed(Long userId, String what) {
        events.publishEvent(new LearningChanged(userId, what));
    }

    private static ParsedEmail readPayload(String payload) {
        if (payload == null || payload.isBlank()) return null;
        try {
            return JSON.readValue(payload, ParsedEmail.class);
        } catch (Exception e) {
            return null;
        }
    }

    private static String text(JsonNode n, String f) {
        JsonNode v = n == null ? null : n.get(f);
        return v == null || v.isNull() || v.asText().isBlank() ? null : v.asText().trim();
    }

    private static String firstNonBlank(String... vs) {
        for (String v : vs) if (v != null && !v.isBlank()) return v;
        return null;
    }

    static String lower(String s) { return s == null ? "" : s.toLowerCase(Locale.ROOT); }
}
