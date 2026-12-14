package com.marketai.card.benefits.detect;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.marketai.card.benefits.CardBenefitsProperties;
import com.marketai.card.benefits.domain.*;
import com.marketai.card.benefits.extract.ExtractedBenefit;
import com.marketai.card.benefits.product.CardProduct;
import com.marketai.card.benefits.repo.CardBenefitRepository;
import com.marketai.card.benefits.repo.CardBenefitVersionRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.*;

/**
 * Compares a fresh extraction with the stored benefits of a product and records the difference.
 *
 * <ul>
 *   <li>A benefit is matched by its key, then — to survive the model rewording a title — by the
 *       most similar unmatched name in the same category.</li>
 *   <li>New ones are ADDED; changed fields give a CHANGED version listing old and new values;
 *       a source saying a benefit has ended gives DISCONTINUED.</li>
 *   <li>A stored benefit the extraction no longer shows is not removed on the first miss: the run
 *       counts a miss, and only the second consecutive complete run marks it REMOVED. Runs where
 *       a source failed or the extraction is implausibly small count no misses at all.</li>
 *   <li>Free-text fields are compared by word overlap, so rewording alone is not a change.</li>
 * </ul>
 */
@Service
public class BenefitChangeDetector {

    static final double FUZZY_NAME_MATCH = 0.67;
    static final double SAME_TEXT = 0.85;

    private final CardBenefitRepository benefits;
    private final CardBenefitVersionRepository versions;
    private final ObjectMapper mapper;
    private final int removalThreshold;

    public BenefitChangeDetector(CardBenefitRepository benefits, CardBenefitVersionRepository versions,
                                 ObjectMapper mapper, CardBenefitsProperties props) {
        this.benefits = benefits; this.versions = versions; this.mapper = mapper;
        this.removalThreshold = Math.max(1, props.getRefresh().getRemovalMissThreshold());
    }

    /**
     * @param coverageComplete every source of the product was read and shown to the model; only then
     *                         does a benefit's absence count as a miss
     */
    @Transactional
    public DetectionResult apply(CardProduct product, List<ExtractedBenefit> extracted, boolean coverageComplete,
                                 Long runId, Instant now) {
        DetectionResult result = new DetectionResult();
        List<CardBenefit> current = benefits.findByProductKey(product.key());
        Map<String, CardBenefit> byKey = new LinkedHashMap<>();
        current.forEach(c -> byKey.put(c.getBenefitKey(), c));

        long active = current.stream().filter(c -> c.isActive() && c.getVerificationStatus() != VerificationStatus.DISCONTINUED).count();
        if (coverageComplete && active >= 4 && extracted.size() < active * 0.3) {
            coverageComplete = false;
            result.warnings.add("extraction found " + extracted.size() + " benefits against " + active
                + " on record — treated as incomplete, nothing counted as missing");
        }

        Set<Long> matchedIds = new HashSet<>();
        for (ExtractedBenefit e : dedupe(extracted)) {
            String key = BenefitKeys.of(e.benefitCategory(), e.benefitName());
            CardBenefit cur = byKey.get(key);
            if (cur != null && matchedIds.contains(cur.getId())) cur = null;
            if (cur == null) cur = fuzzyMatch(e, current, matchedIds);
            if (cur == null) {
                CardBenefit created = create(product, key, e, now);
                recordCreation(created, e, runId, now, result);
                byKey.put(key, created);
                continue;
            }
            matchedIds.add(cur.getId());
            update(cur, e, runId, now, result);
        }

        for (CardBenefit c : current) {
            if (matchedIds.contains(c.getId()) || !c.isActive()) continue;
            if (c.getVerificationStatus() == VerificationStatus.DISCONTINUED || !coverageComplete) continue;
            c.setMissingRuns(c.getMissingRuns() + 1);
            if (c.getMissingRuns() >= removalThreshold) {
                c.setRemovedAt(now);
                c.setUpdatedAt(now);
                benefits.save(c);
                result.removed++;
                version(c, BenefitChangeType.REMOVED, true, Map.of(), runId, now);
                result.events.add(new DetectionResult.Event(product.key(), c.getBenefitName(), c.getBenefitCategory(),
                    BenefitChangeType.REMOVED, true, List.of(),
                    c.getBenefitName() + " is no longer listed on the official sources"));
            } else {
                c.setUpdatedAt(now);
                benefits.save(c);
            }
        }
        return result;
    }

    private List<ExtractedBenefit> dedupe(List<ExtractedBenefit> in) {
        Map<String, ExtractedBenefit> m = new LinkedHashMap<>();
        for (ExtractedBenefit e : in) m.putIfAbsent(BenefitKeys.of(e.benefitCategory(), e.benefitName()), e);
        return new ArrayList<>(m.values());
    }

    private CardBenefit fuzzyMatch(ExtractedBenefit e, List<CardBenefit> current, Set<Long> matched) {
        Set<String> words = BenefitKeys.significantWords(e.benefitName());
        CardBenefit best = null;
        double bestScore = FUZZY_NAME_MATCH;
        for (CardBenefit c : current) {
            if (matched.contains(c.getId()) || c.getBenefitCategory() != e.benefitCategory()) continue;
            double s = BenefitKeys.similarity(words, BenefitKeys.significantWords(c.getBenefitName()));
            if (s >= bestScore) { best = c; bestScore = s; }
        }
        return best;
    }

    private CardBenefit create(CardProduct product, String key, ExtractedBenefit e, Instant now) {
        CardBenefit c = CardBenefit.builder().productKey(product.key()).benefitKey(key)
            .firstSeenAt(now).updatedAt(now).missingRuns(0).build();
        copy(c, e);
        c.setLastVerifiedAt(verifiedAt(e, now));
        return benefits.save(c);
    }

    private void recordCreation(CardBenefit c, ExtractedBenefit e, Long runId, Instant now, DetectionResult r) {
        boolean discontinued = e.verificationStatus() == VerificationStatus.DISCONTINUED;
        BenefitChangeType type = discontinued ? BenefitChangeType.DISCONTINUED : BenefitChangeType.ADDED;
        // A benefit first seen already ended was never shown to the user, so there is nothing to tell them.
        boolean material = !discontinued;
        version(c, type, material, Map.of(), runId, now);
        if (discontinued) r.discontinued++; else r.added++;
        r.events.add(new DetectionResult.Event(c.getProductKey(), c.getBenefitName(), c.getBenefitCategory(), type, material,
            List.of(), discontinued ? c.getBenefitName() + " is listed as discontinued"
                : "New benefit: " + c.getBenefitName() + valueSuffix(c.getBenefitValue())));
    }

    private void update(CardBenefit cur, ExtractedBenefit e, Long runId, Instant now, DetectionResult r) {
        boolean reappeared = !cur.isActive();
        boolean wasDiscontinued = cur.getVerificationStatus() == VerificationStatus.DISCONTINUED;
        boolean nowDiscontinued = e.verificationStatus() == VerificationStatus.DISCONTINUED;
        Map<String, String[]> diff = diff(cur, e);
        cur.setMissingRuns(0);

        if (reappeared) {
            Map<String, String[]> none = new LinkedHashMap<>();
            copy(cur, e);
            cur.setRemovedAt(null);
            touch(cur, e, now);
            benefits.save(cur);
            version(cur, BenefitChangeType.ADDED, true, none, runId, now);
            r.added++;
            r.events.add(new DetectionResult.Event(cur.getProductKey(), cur.getBenefitName(), cur.getBenefitCategory(),
                BenefitChangeType.ADDED, true, List.of(), cur.getBenefitName() + " is listed again" + valueSuffix(cur.getBenefitValue())));
            return;
        }

        if (nowDiscontinued && !wasDiscontinued) {
            copy(cur, e);
            touch(cur, e, now);
            benefits.save(cur);
            version(cur, BenefitChangeType.DISCONTINUED, true, diff, runId, now);
            r.discontinued++;
            r.events.add(new DetectionResult.Event(cur.getProductKey(), cur.getBenefitName(), cur.getBenefitCategory(),
                BenefitChangeType.DISCONTINUED, true, new ArrayList<>(diff.keySet()),
                cur.getBenefitName() + " has been discontinued"));
            return;
        }
        if (nowDiscontinued) {                      // already discontinued: just note we looked
            cur.setLastVerifiedAt(now);
            cur.setUpdatedAt(now);
            benefits.save(cur);
            return;
        }

        if (diff.isEmpty()) {
            // Nothing the user would notice. Keep the stored wording; refresh provenance and the check time.
            cur.setOfficialSourceUrl(e.officialSourceUrl() != null ? e.officialSourceUrl() : cur.getOfficialSourceUrl());
            cur.setSourceDocument(e.sourceDocument() != null ? e.sourceDocument() : cur.getSourceDocument());
            cur.setConflictNote(e.conflictNote());
            if (e.evidenceQuote() != null) cur.setEvidenceQuote(e.evidenceQuote());
            cur.setLastVerifiedAt(verifiedAt(e, now) != null ? now : cur.getLastVerifiedAt());
            cur.setUpdatedAt(now);
            benefits.save(cur);
            return;
        }

        boolean material = isMaterial(cur.getBenefitCategory(), diff.keySet(), wasDiscontinued);
        copy(cur, e);
        touch(cur, e, now);
        benefits.save(cur);
        version(cur, BenefitChangeType.CHANGED, material, diff, runId, now);
        r.changed++;
        r.events.add(new DetectionResult.Event(cur.getProductKey(), cur.getBenefitName(), cur.getBenefitCategory(),
            BenefitChangeType.CHANGED, material, new ArrayList<>(diff.keySet()), describe(cur.getBenefitName(), diff)));
    }

    private void touch(CardBenefit c, ExtractedBenefit e, Instant now) {
        c.setLastVerifiedAt(verifiedAt(e, now));
        c.setUpdatedAt(now);
    }

    private static Instant verifiedAt(ExtractedBenefit e, Instant now) {
        return e.verificationStatus() == VerificationStatus.UNVERIFIED ? null : now;
    }

    private static void copy(CardBenefit c, ExtractedBenefit e) {
        c.setCardName(e.cardName());
        c.setCardVariant(e.cardVariant());
        c.setBenefitName(e.benefitName());
        c.setBenefitCategory(e.benefitCategory());
        c.setBenefitDescription(e.benefitDescription());
        c.setBenefitValue(e.benefitValue());
        c.setEligibilityRequirements(e.eligibilityRequirements());
        c.setMinimumSpendingRequirement(e.minimumSpendingRequirement());
        c.setSpendingPeriod(e.spendingPeriod());
        c.setUsageFrequency(e.usageFrequency());
        c.setRedemptionProcess(e.redemptionProcess());
        c.setExpiryDate(e.expiryDate());
        c.setApplicableExclusions(e.applicableExclusions());
        c.setOfficialSourceUrl(e.officialSourceUrl());
        c.setSourceDocument(e.sourceDocument());
        c.setEffectiveFrom(e.effectiveFrom());
        c.setEffectiveTo(e.effectiveTo());
        c.setVerificationStatus(e.verificationStatus());
        c.setEvidenceQuote(e.evidenceQuote());
        c.setConflictNote(e.conflictNote());
    }

    // ── comparison ──

    private static final List<String> STRICT = List.of(
        "benefit_value", "minimum_spending_requirement", "spending_period", "usage_frequency", "expiry_date");
    private static final List<String> FUZZY = List.of(
        "benefit_description", "eligibility_requirements", "redemption_process", "applicable_exclusions");

    static final Set<String> ALWAYS_MATERIAL = Set.of(
        "benefit_value", "minimum_spending_requirement", "spending_period", "usage_frequency",
        "expiry_date", "effective_to");

    static final Set<String> SENSITIVE_TEXT = Set.of(
        "benefit_description", "eligibility_requirements", "applicable_exclusions");

    /** Field name to {old, new}, for fields that differ in a way that matters. */
    Map<String, String[]> diff(CardBenefit cur, ExtractedBenefit e) {
        Map<String, String[]> d = new LinkedHashMap<>();
        strict(d, "benefit_value", cur.getBenefitValue(), e.benefitValue());
        strict(d, "minimum_spending_requirement", cur.getMinimumSpendingRequirement(), e.minimumSpendingRequirement());
        strict(d, "spending_period", cur.getSpendingPeriod(), e.spendingPeriod());
        strict(d, "usage_frequency", cur.getUsageFrequency(), e.usageFrequency());
        strict(d, "expiry_date", cur.getExpiryDate(), e.expiryDate());
        fuzzy(d, "benefit_description", cur.getBenefitDescription(), e.benefitDescription());
        fuzzy(d, "eligibility_requirements", cur.getEligibilityRequirements(), e.eligibilityRequirements());
        fuzzy(d, "redemption_process", cur.getRedemptionProcess(), e.redemptionProcess());
        fuzzy(d, "applicable_exclusions", cur.getApplicableExclusions(), e.applicableExclusions());
        strict(d, "effective_from", str(cur.getEffectiveFrom()), str(e.effectiveFrom()));
        strict(d, "effective_to", str(cur.getEffectiveTo()), str(e.effectiveTo()));
        if (cur.getVerificationStatus() != e.verificationStatus()) {
            d.put("verification_status", new String[] {String.valueOf(cur.getVerificationStatus()), String.valueOf(e.verificationStatus())});
        }
        return d;
    }

    private static String str(Object o) { return o == null ? null : o.toString(); }

    private static void strict(Map<String, String[]> d, String field, String oldV, String newV) {
        if (!norm(oldV).equals(norm(newV))) d.put(field, new String[] {oldV, newV});
    }

    private static void fuzzy(Map<String, String[]> d, String field, String oldV, String newV) {
        String a = norm(oldV), b = norm(newV);
        if (a.equals(b)) return;
        if (!a.isEmpty() && !b.isEmpty()
            && BenefitKeys.similarity(BenefitKeys.tokens(a), BenefitKeys.tokens(b)) >= SAME_TEXT) return;
        d.put(field, new String[] {oldV, newV});
    }

    static String norm(String s) {
        return s == null ? "" : s.toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{N}]+", " ").trim();
    }

    static boolean isMaterial(BenefitCategory category, Set<String> fields, boolean wasDiscontinued) {
        if (wasDiscontinued) return true;                       // a benefit came back
        for (String f : fields) if (ALWAYS_MATERIAL.contains(f)) return true;
        if (category.sensitive()) for (String f : fields) if (SENSITIVE_TEXT.contains(f)) return true;
        return false;
    }

    // ── recording ──

    private void version(CardBenefit c, BenefitChangeType type, boolean material, Map<String, String[]> diff,
                         Long runId, Instant now) {
        versions.save(CardBenefitVersion.builder()
            .benefitId(c.getId()).productKey(c.getProductKey()).benefitKey(c.getBenefitKey())
            .benefitName(c.getBenefitName()).benefitCategory(c.getBenefitCategory())
            .changeType(type).material(material)
            .changedFieldsJson(diffJson(diff)).snapshotJson(snapshotJson(c))
            .runId(runId).sourceUrl(c.getOfficialSourceUrl()).createdAt(now).build());
    }

    private String diffJson(Map<String, String[]> diff) {
        if (diff.isEmpty()) return null;
        Map<String, Map<String, String>> out = new LinkedHashMap<>();
        diff.forEach((k, v) -> {
            Map<String, String> pair = new LinkedHashMap<>();
            pair.put("old", v[0]);
            pair.put("new", v[1]);
            out.put(k, pair);
        });
        return write(out);
    }

    String snapshotJson(CardBenefit c) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("card_name", c.getCardName());
        m.put("card_variant", c.getCardVariant());
        m.put("benefit_name", c.getBenefitName());
        m.put("benefit_category", str(c.getBenefitCategory()));
        m.put("benefit_description", c.getBenefitDescription());
        m.put("benefit_value", c.getBenefitValue());
        m.put("eligibility_requirements", c.getEligibilityRequirements());
        m.put("minimum_spending_requirement", c.getMinimumSpendingRequirement());
        m.put("spending_period", c.getSpendingPeriod());
        m.put("usage_frequency", c.getUsageFrequency());
        m.put("redemption_process", c.getRedemptionProcess());
        m.put("expiry_date", c.getExpiryDate());
        m.put("applicable_exclusions", c.getApplicableExclusions());
        m.put("official_source_url", c.getOfficialSourceUrl());
        m.put("source_document", c.getSourceDocument());
        m.put("effective_from", str(c.getEffectiveFrom()));
        m.put("effective_to", str(c.getEffectiveTo()));
        m.put("last_verified_at", str(c.getLastVerifiedAt()));
        m.put("verification_status", str(c.getVerificationStatus()));
        return write(m);
    }

    private String write(Object o) {
        try {
            return mapper.writeValueAsString(o);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("could not serialise benefit history", e);
        }
    }

    private static String valueSuffix(String value) { return value == null ? "" : " (" + value + ")"; }

    private static String describe(String name, Map<String, String[]> diff) {
        StringBuilder sb = new StringBuilder(name).append(": ");
        int i = 0;
        for (var en : diff.entrySet()) {
            if (i++ > 0) sb.append("; ");
            sb.append(en.getKey().replace('_', ' ')).append(" ")
              .append(show(en.getValue()[0])).append(" → ").append(show(en.getValue()[1]));
            if (i >= 3) break;
        }
        if (diff.size() > 3) sb.append("; and ").append(diff.size() - 3).append(" more");
        return sb.toString();
    }

    private static String show(String v) {
        if (v == null) return "not stated";
        return v.length() > 80 ? v.substring(0, 77) + "…" : v;
    }
}
