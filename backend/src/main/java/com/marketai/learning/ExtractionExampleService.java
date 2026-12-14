package com.marketai.learning;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.marketai.ai.review.dto.ReviewDecisionRequest;
import com.marketai.ai.review.entity.EmailReviewItem;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;

/**
 * Readings a person confirmed or corrected, kept masked as few-shot examples for the extractor and as regression
 * fixtures. At most {@value #IN_PROMPT} per sender template reach the prompt, newest first; at most
 * {@value #KEPT_PER_TEMPLATE} are kept per template.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class ExtractionExampleService {

    public static final int IN_PROMPT = 3;
    static final int KEPT_PER_TEMPLATE = 10;

    private static final ObjectMapper JSON = new ObjectMapper();

    private final ExtractionExampleRepository repo;

    /** One stored example, as exported for a regression fixture. */
    public record Fixture(String senderDomain, String subjectShape, String input, String expected, String source) { }

    @Transactional
    public boolean record(Long userId, EmailReviewItem item, ReviewDecisionRequest req, String source) {
        try {
            String domain = TemplateShape.domain(item.getSender()), shape = TemplateShape.subject(item.getSubject());
            if (userId == null || domain.isEmpty() || shape.isEmpty() || item.getEvidence() == null || item.getEvidence().isBlank()) return false;
            JsonNode fields = JSON.readTree(item.getExtractedFields() == null ? "null" : item.getExtractedFields());
            if (!(fields instanceof ObjectNode node)) return false;
            node = node.deepCopy();
            node.remove(List.of(LearnedFieldRuleService.HEADER_DATES_FIELD, LearnedFieldRuleService.APPLIED_FIELD));
            if (req != null) {
                if (req.getCorrectedCounterparty() != null && !req.getCorrectedCounterparty().isBlank()) node.put("merchant", req.getCorrectedCounterparty().trim());
                if (req.getCorrectedAmount() != null) node.put("amount_inr", req.getCorrectedAmount());
                if (req.getCorrectedDate() != null) node.put("transaction_date", req.getCorrectedDate().toString());
            }
            String evidence = LearningMask.mask(item.getEvidence());
            node.put("evidence", evidence);
            if (node.hasNonNull("folio_number")) {
                String f = node.get("folio_number").asText();
                node.put("folio_number", "••••" + f.substring(Math.max(0, f.length() - 4)));
            }
            String expected = JSON.writeValueAsString(node);
            String key = sha(userId + "|" + domain + "|" + shape + "|" + evidence + "|" + expected);
            if (repo.existsByUserIdAndExampleKey(userId, key)) return false;
            repo.save(ExtractionExample.builder().userId(userId).exampleKey(key).senderDomain(domain).subjectShape(shape)
                .inputText(evidence).expectedJson(expected).source(source).sourceReviewItemId(item.getId())
                .status(LearningStatus.ACTIVE).createdAt(LocalDateTime.now()).build());
            prune(userId, domain, shape);
            return true;
        } catch (Exception e) {
            log.debug("Extraction example not recorded for item {}: {}", item.getId(), e.toString());
            return false;
        }
    }

    private void prune(Long userId, String domain, String shape) {
        List<ExtractionExample> all = repo.findByUserIdAndSenderDomainAndSubjectShapeAndStatusOrderByCreatedAtDescIdDesc(userId, domain, shape, LearningStatus.ACTIVE);
        for (int i = KEPT_PER_TEMPLATE; i < all.size(); i++) {
            all.get(i).setStatus(LearningStatus.REVOKED);
            repo.save(all.get(i));
        }
    }

    /** The text appended to the extractor's instructions for this template, or empty when there are no examples. */
    public String promptBlock(Long userId, String sender, String subject) {
        if (userId == null) return "";
        String domain = TemplateShape.domain(sender), shape = TemplateShape.subject(subject);
        if (domain.isEmpty() || shape.isEmpty()) return "";
        List<ExtractionExample> examples = repo.findByUserIdAndSenderDomainAndSubjectShapeAndStatusOrderByCreatedAtDescIdDesc(userId, domain, shape, LearningStatus.ACTIVE);
        if (examples.isEmpty()) return "";
        StringBuilder sb = new StringBuilder("\n\nReadings the account holder has already confirmed for mail like this "
            + "(identifiers are hidden; read this email the same way, from its own text only):\n");
        int n = 0;
        for (ExtractionExample e : examples) {
            if (n++ == IN_PROMPT) break;
            sb.append("Example line: ").append(LearningMask.mask(e.getInputText())).append("\nExample output: ").append(e.getExpectedJson()).append('\n');
        }
        return sb.toString();
    }

    public List<ExtractionExample> list(Long userId) { return repo.findByUserIdOrderByCreatedAtDescIdDesc(userId); }

    /** Every active example as a regression fixture: the masked line and the JSON it must produce. */
    public List<Fixture> export(Long userId) {
        List<Fixture> out = new ArrayList<>();
        for (ExtractionExample e : repo.findByUserIdOrderByCreatedAtDescIdDesc(userId)) {
            if (e.getStatus() == LearningStatus.ACTIVE) out.add(new Fixture(e.getSenderDomain(), e.getSubjectShape(), e.getInputText(), e.getExpectedJson(), e.getSource()));
        }
        return out;
    }

    @Transactional
    public boolean setStatus(Long userId, Long id, LearningStatus status) {
        return repo.findByIdAndUserId(id, userId).map(e -> {
            e.setStatus(status);
            repo.save(e);
            return true;
        }).orElse(false);
    }

    private static String sha(String s) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
