package com.marketai.card.benefits.extract;

import com.fasterxml.jackson.databind.JsonNode;
import com.marketai.ai.llm.LlmCompletion;
import com.marketai.ai.llm.LlmJsonParser;
import com.marketai.ai.llm.LlmService;
import com.marketai.ai.llm.LlmTask;
import com.marketai.ai.llm.LlmUnavailableException;
import com.marketai.card.benefits.CardBenefitsProperties;
import com.marketai.card.benefits.detect.BenefitKeys;
import com.marketai.card.benefits.product.CardProduct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Reads a product's documents with the configured model ({@link LlmTask#DOCUMENT_EXTRACTION}, so
 * whatever provider, fallback and privacy mode the user set for documents applies). Documents are
 * ordered most authoritative first and cut into chunks the model can take; each chunk is one call
 * and the answers are merged by benefit key, keeping the better-evidenced record.
 *
 * <p>One chunk failing fails the whole extraction: a partial read would look like benefits that had
 * disappeared.
 */
@Component
public class LlmBenefitExtractor implements BenefitExtractor {

    private static final Logger log = LoggerFactory.getLogger(LlmBenefitExtractor.class);

    private final LlmService llm;
    private final LlmJsonParser json;
    private final CardBenefitsProperties.Llm cfg;

    public LlmBenefitExtractor(LlmService llm, LlmJsonParser json, CardBenefitsProperties props) {
        this.llm = llm; this.json = json; this.cfg = props.getLlm();
    }

    @Override
    public ExtractionResult extract(CardProduct product, List<SourceDocument> documents) {
        List<String> warnings = new ArrayList<>();
        if (documents.isEmpty()) return ExtractionResult.failed("no source text to read", warnings);
        List<SourceDocument> ordered = documents.stream()
            .sorted(Comparator.comparingInt((SourceDocument d) -> d.kind().authority())).toList();

        List<String> prompts = chunks(product, ordered, warnings);
        boolean complete = warnings.stream().noneMatch(w -> w.startsWith("coverage"));
        Map<String, ExtractedBenefit> merged = new LinkedHashMap<>();
        for (String user : prompts) {
            LlmCompletion c;
            try {
                c = llm.complete(LlmTask.DOCUMENT_EXTRACTION, BenefitPrompts.CARD_BENEFIT_EXTRACTION, user);
            } catch (LlmUnavailableException e) {
                return ExtractionResult.failed("model unavailable: " + e.getMessage(), warnings);
            }
            JsonNode root = json.parse(c.getText()).orElse(null);
            if (root == null) return ExtractionResult.failed("model did not return JSON", warnings);
            BenefitJsonValidator.Validated v = BenefitJsonValidator.validate(root, product, ordered);
            warnings.addAll(v.warnings());
            for (ExtractedBenefit b : v.benefits()) {
                merged.merge(BenefitKeys.of(b.benefitCategory(), b.benefitName()), b, LlmBenefitExtractor::better);
            }
        }
        if (merged.isEmpty()) {
            return ExtractionResult.failed("model found no benefits in the documents", warnings);
        }
        return ExtractionResult.ok(new ArrayList<>(merged.values()), complete, warnings);
    }

    /** Keeps the record with firmer evidence; on a tie the first (more authoritative) one. */
    private static ExtractedBenefit better(ExtractedBenefit a, ExtractedBenefit b) {
        return rank(b) < rank(a) ? b : a;
    }

    private static int rank(ExtractedBenefit b) {
        return switch (b.verificationStatus()) {
            case DISCONTINUED -> 0; case VERIFIED -> 1; case PARTIAL -> 2; case UNVERIFIED -> 3;
        };
    }

    private List<String> chunks(CardProduct product, List<SourceDocument> docs, List<String> warnings) {
        List<String> blocks = new ArrayList<>();
        int n = 0;
        for (SourceDocument d : docs) {
            n++;
            String header = "=== DOCUMENT " + n + " | AUTHORITY " + d.kind().authority() + " | " + d.kind()
                + " | " + d.label() + " | URL: " + d.url() + " ===\n";
            String text = d.text();
            int size = Math.max(2000, cfg.getChunkChars() - header.length() - 400);
            for (int i = 0; i < text.length(); i += size) {
                blocks.add(header + text.substring(i, Math.min(text.length(), i + size)) + "\n");
            }
        }
        String intro = "Card: " + product.cardName() + "\nVariant: " + product.variant()
            + "\nList the benefits of this variant only.\n\n";
        List<String> prompts = new ArrayList<>();
        StringBuilder cur = new StringBuilder(intro);
        for (String b : blocks) {
            if (cur.length() > intro.length() && cur.length() + b.length() > cfg.getChunkChars()) {
                prompts.add(cur.toString());
                cur = new StringBuilder(intro);
            }
            cur.append(b);
        }
        if (cur.length() > intro.length()) prompts.add(cur.toString());
        if (prompts.size() > cfg.getMaxChunksPerProduct()) {
            warnings.add("coverage: " + prompts.size() + " chunks of source text, only the first "
                + cfg.getMaxChunksPerProduct() + " were read");
            prompts = new ArrayList<>(prompts.subList(0, cfg.getMaxChunksPerProduct()));
        }
        log.debug("{}: {} documents in {} model call(s)", product.key(), docs.size(), prompts.size());
        return prompts;
    }
}
