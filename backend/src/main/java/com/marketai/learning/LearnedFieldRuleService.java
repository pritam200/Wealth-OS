package com.marketai.learning;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.marketai.ai.intel.EmailIntelType;
import com.marketai.ai.review.dto.ReviewDecisionRequest;
import com.marketai.ai.review.entity.EmailReviewItem;
import com.marketai.gmail.parser.StatementHeaderDates;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.function.Predicate;

/**
 * Corrections made in the review queue, generalised to the same email template and applied to the extractor's
 * output before the validators run. Safety: a rule that sets a merchant or a sub-type applies after one confirmed
 * edit; a rule that sets an amount, or a line's date, only after two consistent edits or one explicit
 * "always do this"; nothing is ever learned from one ambiguous signal (an edited figure that sits in no slot of
 * its line teaches nothing).
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class LearnedFieldRuleService {

    public static final int CONFIRMATIONS_FOR_MONEY = 2;

    static final String MERCHANT = "merchant";
    static final String SUB_TYPE = "sub_type";
    static final String AMOUNT = "amount_inr";
    static final String DATE = "transaction_date";

    static final String CONSTANT_MAP = "CONSTANT_MAP";
    static final String AMOUNT_SLOT = "EVIDENCE_AMOUNT_SLOT";
    static final String DATE_SLOT = "EVIDENCE_DATE_SLOT";
    static final String HEADER_DATE = "HEADER_DATE";

    /** Marks a candidate header date on the extracted fields, so a later edit can tell which one the person meant. */
    public static final String HEADER_DATES_FIELD = "_header_dates";
    public static final String APPLIED_FIELD = "learned_rules";

    private static final Map<EmailIntelType, String> SUB_TYPES = Map.of(
        EmailIntelType.REFUND, "REFUND", EmailIntelType.SELF_TRANSFER, "OWN_TRANSFER",
        EmailIntelType.INTERNAL_TRANSFER, "OWN_TRANSFER", EmailIntelType.INTEREST_CREDIT, "INTEREST",
        EmailIntelType.SALARY, "SALARY");

    private static final ObjectMapper JSON = new ObjectMapper();

    private final LearnedFieldRuleRepository repo;

    /** What the item looked like before the person changed it. */
    public record Before(EmailIntelType type, BigDecimal amount, LocalDate date, String counterparty) { }

    /** Learns from one edit. @return the rules that were created or strengthened */
    @Transactional
    public List<LearnedFieldRule> learnFromEdit(Long userId, EmailReviewItem item, Before before, ReviewDecisionRequest req, boolean explicit) {
        List<LearnedFieldRule> out = new ArrayList<>();
        String domain = TemplateShape.domain(item.getSender());
        String shape = TemplateShape.subject(item.getSubject());
        if (userId == null || domain.isEmpty() || shape.isEmpty()) return out;
        JsonNode fields = parse(item.getExtractedFields());
        String docType = docType(fields);
        String evidence = item.getEvidence() != null ? item.getEvidence() : text(fields, "evidence");

        String party = req.getCorrectedCounterparty();
        if (party != null && !party.isBlank()) {
            String was = firstNonBlank(text(fields, MERCHANT), before.counterparty());
            if (was != null && !was.equalsIgnoreCase(party.trim())) {
                touch(userId, item, domain, shape, docType, MERCHANT, CONSTANT_MAP, was.trim().toLowerCase(Locale.ROOT), party.trim(), null, null, explicit).ifPresent(out::add);
            }
        }

        if (req.getCorrectedType() != null && !req.getCorrectedType().isBlank()) {
            EmailIntelType now = EmailIntelType.fromLabel(req.getCorrectedType());
            String sub = SUB_TYPES.get(now);
            if (sub != null && now != before.type()) {
                String was = text(fields, SUB_TYPE) == null ? "" : text(fields, SUB_TYPE).toUpperCase(Locale.ROOT);
                if (!was.equals(sub)) {
                    touch(userId, item, domain, shape, docType, SUB_TYPE, CONSTANT_MAP, was, sub, null, null, explicit).ifPresent(out::add);
                }
            }
        }

        BigDecimal modelAmount = decimal(fields, AMOUNT);
        if (req.getCorrectedAmount() != null && evidence != null
                && (modelAmount == null || req.getCorrectedAmount().compareTo(modelAmount) != 0)) {
            List<BigDecimal> figures = LineShape.amounts(evidence);
            int slot = indexOf(figures, req.getCorrectedAmount());
            if (slot >= 0) {
                touch(userId, item, domain, shape, docType, AMOUNT, AMOUNT_SLOT, null, null, slot, LineShape.of(evidence), explicit).ifPresent(out::add);
            }
        }

        LocalDate modelDate = date(text(fields, DATE));
        if (req.getCorrectedDate() != null && !req.getCorrectedDate().equals(modelDate)) {
            LocalDate corrected = req.getCorrectedDate();
            List<LocalDate> dates = LineShape.dates(evidence);
            int slot = dates.indexOf(corrected);
            if (slot >= 0) {
                touch(userId, item, domain, shape, docType, DATE, DATE_SLOT, null, null, slot, LineShape.of(evidence), explicit).ifPresent(out::add);
            } else {
                String kind = headerKind(fields, corrected);
                if (kind != null) {
                    touch(userId, item, domain, shape, docType, DATE, HEADER_DATE, null, kind, null, null, explicit).ifPresent(out::add);
                }
            }
        }
        return out;
    }

    /**
     * Applies the rules that cover this template to one extracted transaction, in place. Money fields are only
     * changed to a figure the line itself prints; a header date only replaces a date the document does not support.
     *
     * @return the ids of the rules that changed something
     */
    public List<Long> apply(Long userId, String sender, String subject, ObjectNode t, String sourceText, Predicate<LocalDate> dateSupported) {
        List<Long> applied = new ArrayList<>();
        if (userId == null || t == null) return applied;
        String domain = TemplateShape.domain(sender);
        String shape = TemplateShape.subject(subject);
        if (domain.isEmpty() || shape.isEmpty()) return applied;
        List<LearnedFieldRule> rules = repo.findByUserIdAndSenderDomainAndSubjectShapeAndStatus(userId, domain, shape, LearningStatus.ACTIVE);
        if (rules.isEmpty()) return applied;
        String docType = docType(t);
        String evidence = text(t, "evidence");
        for (LearnedFieldRule r : rules) {
            if (!r.applies() || (r.getDocType() != null && !r.getDocType().isEmpty() && !r.getDocType().equals(docType))) continue;
            boolean changed = switch (r.getFieldName()) {
                case MERCHANT -> {
                    String cur = text(t, MERCHANT);
                    if (cur == null || !cur.trim().toLowerCase(Locale.ROOT).equals(r.getFromValue()) || cur.equals(r.getToValue())) yield false;
                    t.put(MERCHANT, r.getToValue());
                    yield true;
                }
                case SUB_TYPE -> {
                    String cur = text(t, SUB_TYPE) == null ? "" : text(t, SUB_TYPE).toUpperCase(Locale.ROOT);
                    if (!cur.equals(r.getFromValue() == null ? "" : r.getFromValue()) || cur.equals(r.getToValue())) yield false;
                    t.put(SUB_TYPE, r.getToValue());
                    yield true;
                }
                case AMOUNT -> {
                    if (evidence == null || !Objects.equals(LineShape.of(evidence), r.getLineShape()) || r.getSlotIndex() == null) yield false;
                    List<BigDecimal> figures = LineShape.amounts(evidence);
                    if (r.getSlotIndex() >= figures.size()) yield false;
                    BigDecimal v = figures.get(r.getSlotIndex()).abs();
                    BigDecimal cur = decimal(t, AMOUNT);
                    if (v.signum() == 0 || cur != null && cur.compareTo(v) == 0) yield false;
                    t.put(AMOUNT, v);
                    yield true;
                }
                case DATE -> HEADER_DATE.equals(r.getDerivation()) ? applyHeaderDate(r, t, sourceText, dateSupported)
                    : applyDateSlot(r, t, evidence);
                default -> false;
            };
            if (changed) applied.add(r.getId());
        }
        if (!applied.isEmpty()) {
            ArrayNode ids = t.putArray(APPLIED_FIELD);
            applied.forEach(ids::add);
        }
        return applied;
    }

    /** Adds the statement's header dates to a node whose own date the document does not support, so an edit can name one. */
    public static void attachHeaderDates(ObjectNode t, String sourceText) {
        List<StatementHeaderDates.Header> headers = StatementHeaderDates.find(sourceText);
        if (headers.isEmpty()) return;
        ArrayNode arr = t.putArray(HEADER_DATES_FIELD);
        for (StatementHeaderDates.Header h : headers) arr.addObject().put("kind", h.kind()).put("date", h.date().toString());
    }

    public List<LearnedFieldRule> list(Long userId) { return repo.findByUserIdOrderByUpdatedAtDesc(userId); }

    @Transactional
    public boolean setStatus(Long userId, Long id, LearningStatus status) {
        return repo.findByIdAndUserId(id, userId).map(r -> {
            r.setStatus(status);
            r.setUpdatedAt(LocalDateTime.now());
            repo.save(r);
            return true;
        }).orElse(false);
    }

    private boolean applyDateSlot(LearnedFieldRule r, ObjectNode t, String evidence) {
        if (evidence == null || !Objects.equals(LineShape.of(evidence), r.getLineShape()) || r.getSlotIndex() == null) return false;
        List<LocalDate> dates = LineShape.dates(evidence);
        if (r.getSlotIndex() >= dates.size()) return false;
        LocalDate d = dates.get(r.getSlotIndex());
        if (d.toString().equals(text(t, DATE))) return false;
        t.put(DATE, d.toString());
        return true;
    }

    private boolean applyHeaderDate(LearnedFieldRule r, ObjectNode t, String sourceText, Predicate<LocalDate> dateSupported) {
        LocalDate cur = date(text(t, DATE));
        if (cur != null && dateSupported != null && dateSupported.test(cur)) return false;
        java.util.Optional<LocalDate> header = StatementHeaderDates.pick(sourceText, r.getToValue());
        if (header.isEmpty()) return false;
        t.put(DATE, header.get().toString());
        t.put("date_derived", true);
        return true;
    }

    private java.util.Optional<LearnedFieldRule> touch(Long userId, EmailReviewItem item, String domain, String shape, String docType,
                                                       String field, String derivation, String from, String to, Integer slot, String lineShape,
                                                       boolean explicit) {
        String key = sha(userId + "|" + domain + "|" + shape + "|" + docType + "|" + field + "|" + derivation + "|" + from + "|" + to
            + "|" + slot + "|" + lineShape);
        LocalDateTime now = LocalDateTime.now();
        LearnedFieldRule r = repo.findByUserIdAndRuleKey(userId, key).orElse(null);
        if (r == null) {
            r = LearnedFieldRule.builder().userId(userId).ruleKey(key).senderDomain(domain).subjectShape(shape).docType(docType)
                .fieldName(field).derivation(derivation).fromValue(trim(from, 200)).toValue(trim(to, 200)).slotIndex(slot).lineShape(lineShape)
                .confirmCount(1).explicitRule(explicit).sourceReviewItemId(item.getId()).status(LearningStatus.ACTIVE)
                .createdAt(now).updatedAt(now).build();
        } else {
            r.setConfirmCount(r.getConfirmCount() + 1);
            r.setExplicitRule(r.isExplicitRule() || explicit);
            r.setStatus(LearningStatus.ACTIVE);
            r.setUpdatedAt(now);
        }
        return java.util.Optional.of(repo.save(r));
    }

    private static String headerKind(JsonNode fields, LocalDate corrected) {
        JsonNode arr = fields == null ? null : fields.get(HEADER_DATES_FIELD);
        if (arr == null || !arr.isArray()) return null;
        // The statement date and the period's end are usually one day; when the picked date fits several, the more specific wins.
        for (String kind : List.of(StatementHeaderDates.STATEMENT_DATE, StatementHeaderDates.PERIOD_END, StatementHeaderDates.PERIOD_START)) {
            for (JsonNode h : arr) if (kind.equals(text(h, "kind")) && corrected.toString().equals(text(h, "date"))) return kind;
        }
        return null;
    }

    /** The extractor's instrument and transaction type, as "BANK/CREDIT". */
    static String docType(JsonNode t) {
        String i = text(t, "instrument_type"), tt = text(t, "transaction_type");
        return ((i == null ? "" : i) + "/" + (tt == null ? "" : tt)).toUpperCase(Locale.ROOT);
    }

    private static int indexOf(List<BigDecimal> figures, BigDecimal v) {
        for (int i = 0; i < figures.size(); i++) if (figures.get(i).abs().compareTo(v.abs()) == 0) return i;
        return -1;
    }

    static JsonNode parse(String s) {
        try {
            return s == null ? null : JSON.readTree(s);
        } catch (Exception e) {
            return null;
        }
    }

    private static String text(JsonNode n, String f) {
        JsonNode v = n == null ? null : n.get(f);
        return v == null || v.isNull() || v.asText().isBlank() ? null : v.asText().trim();
    }

    private static BigDecimal decimal(JsonNode n, String f) {
        String v = text(n, f);
        if (v == null) return null;
        try {
            return new BigDecimal(v.replace(",", ""));
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static LocalDate date(String s) {
        try {
            return s == null ? null : LocalDate.parse(s);
        } catch (Exception e) {
            return null;
        }
    }

    private static String firstNonBlank(String a, String b) { return a != null && !a.isBlank() ? a : b != null && !b.isBlank() ? b : null; }

    private static String trim(String s, int max) { return s == null || s.length() <= max ? s : s.substring(0, max); }

    private static String sha(String s) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
