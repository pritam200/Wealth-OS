package com.marketai.dataplatform.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.marketai.dataplatform.domain.CanonicalTransaction;
import com.marketai.dataplatform.domain.RawFinancialData;
import com.marketai.dataplatform.domain.SourceType;
import com.marketai.dataplatform.domain.TransactionSource;
import com.marketai.dataplatform.repo.CanonicalTransactionRepository;
import com.marketai.dataplatform.repo.RawFinancialDataRepository;
import com.marketai.dataplatform.repo.TransactionSourceRepository;
import com.marketai.portfolio.entity.Transaction;
import com.marketai.portfolio.repository.TransactionRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Repairs broken email-sourced provenance links between {@code transactions},
 * {@code canonical_transactions}, {@code transaction_sources}, and {@code raw_financial_data}
 * without ever modifying any transaction amount.
 *
 * <ol>
 *   <li>Re-links any {@code EMAIL} {@link TransactionSource} whose {@code raw_record_id} points to
 *       a missing or mismatched {@link RawFinancialData} row (e.g. shifted by an ID offset after
 *       rejected raw records) to the raw record matching its {@code gmailMessageId} and amount.</li>
 *   <li>Backfills {@code canonical_transactions.legacy_transaction_id} for email-sourced legacy
 *       {@link Transaction} rows whose canonical entry was created by {@link EmailSignalRecorder}
 *       without a legacy link, matching by fingerprint or {@code gmailMessageId} + amount.</li>
 * </ol>
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class TransactionProvenanceRepairService {

    private static final BigDecimal RELATIVE_TOLERANCE = new BigDecimal("0.02");
    private static final BigDecimal FLOOR_TOLERANCE = new BigDecimal("50.00");

    private final RawFinancialDataRepository rawRepo;
    private final RawDataStore rawStore;
    private final CanonicalTransactionRepository canonicalRepo;
    private final TransactionSourceRepository sourceRepo;
    private final TransactionRepository legacyRepo;
    private final ObjectMapper mapper;

    public record RepairSummary(int sourcesChecked, int sourcesRelinked, int legacyLinked) {}

    private record ParsedRaw(RawFinancialData raw, String gmailMessageId, LocalDate tradeDate,
                             BigDecimal amount, String tradeReference) {}

    @Transactional
    public RepairSummary repairForUser(Long userId) {
        if (userId == null) return new RepairSummary(0, 0, 0);

        List<RawFinancialData> emailRaws = rawRepo.findByUserIdAndSourceTypeOrderByIdAsc(userId, SourceType.EMAIL);
        if (emailRaws.isEmpty()) return new RepairSummary(0, 0, 0);

        Map<Long, ParsedRaw> rawById = new LinkedHashMap<>();
        Map<String, List<ParsedRaw>> rawsByExternalId = new HashMap<>();
        Map<String, List<ParsedRaw>> rawsByGmailId = new HashMap<>();
        for (RawFinancialData r : emailRaws) {
            ParsedRaw pr = parseRaw(r);
            rawById.put(r.getId(), pr);
            if (r.getExternalRecordId() != null && !r.getExternalRecordId().isBlank()) {
                rawsByExternalId.computeIfAbsent(r.getExternalRecordId(), k -> new ArrayList<>()).add(pr);
            }
            if (pr.gmailMessageId() != null && !pr.gmailMessageId().isBlank()) {
                rawsByGmailId.computeIfAbsent(pr.gmailMessageId(), k -> new ArrayList<>()).add(pr);
            }
        }

        List<CanonicalTransaction> canonicals = canonicalRepo.findByUserIdOrderByIdAsc(userId);
        if (canonicals.isEmpty()) return new RepairSummary(0, 0, 0);

        Map<Long, CanonicalTransaction> canonicalById = new LinkedHashMap<>();
        for (CanonicalTransaction ct : canonicals) canonicalById.put(ct.getId(), ct);

        List<Transaction> legacyTxns = legacyRepo.findForUserBetween(userId, LocalDate.of(1990, 1, 1), LocalDate.of(2100, 1, 1));
        Map<Long, Transaction> legacyById = new HashMap<>();
        for (Transaction t : legacyTxns) legacyById.put(t.getId(), t);

        List<TransactionSource> allSources = sourceRepo.findByTransactionIdIn(canonicalById.keySet());
        List<TransactionSource> emailSources = allSources.stream()
            .filter(s -> s.getSourceType() == SourceType.EMAIL)
            .toList();

        // Pass 1: Re-link any EMAIL TransactionSource whose raw_record_id points to a mismatched raw record.
        int sourcesChecked = 0;
        int sourcesRelinked = 0;
        Set<Long> claimedRawIds = new HashSet<>();
        for (TransactionSource ts : emailSources) {
            CanonicalTransaction ct = canonicalById.get(ts.getTransactionId());
            if (ct == null) continue;
            ParsedRaw current = rawById.get(ts.getRawRecordId());
            if (current != null && matchesSource(ts, ct, legacyById.get(ct.getLegacyTransactionId()), current)) {
                claimedRawIds.add(current.raw().getId());
            }
        }

        for (TransactionSource ts : emailSources) {
            CanonicalTransaction ct = canonicalById.get(ts.getTransactionId());
            if (ct == null) continue;
            sourcesChecked++;
            Transaction linkedLegacy = ct.getLegacyTransactionId() != null ? legacyById.get(ct.getLegacyTransactionId()) : null;
            ParsedRaw current = rawById.get(ts.getRawRecordId());
            if (current != null && matchesSource(ts, ct, linkedLegacy, current)) {
                continue;
            }

            ParsedRaw best = findBestRawForSource(ts, ct, linkedLegacy, rawById, rawsByExternalId, rawsByGmailId, claimedRawIds);
            if (best != null && !best.raw().getId().equals(ts.getRawRecordId())) {
                if (!sourceRepo.existsByTransactionIdAndRawRecordId(ts.getTransactionId(), best.raw().getId())) {
                    ts.setRawRecordId(best.raw().getId());
                    sourceRepo.save(ts);
                    claimedRawIds.add(best.raw().getId());
                    sourcesRelinked++;
                }
            }
        }

        // Index email sources by rawRecordId after Pass 1 for clean Pass 2 linking.
        Map<Long, List<TransactionSource>> sourcesByRawId = new HashMap<>();
        for (TransactionSource ts : emailSources) {
            if (ts.getRawRecordId() != null) {
                sourcesByRawId.computeIfAbsent(ts.getRawRecordId(), k -> new ArrayList<>()).add(ts);
            }
        }

        // Pass 2: Backfill canonical_transactions.legacy_transaction_id for unlinked email-sourced transactions.
        Set<Long> alreadyLinkedLegacyIds = new HashSet<>();
        for (CanonicalTransaction ct : canonicals) {
            if (ct.getLegacyTransactionId() != null) alreadyLinkedLegacyIds.add(ct.getLegacyTransactionId());
        }

        int legacyLinked = 0;
        for (Transaction t : legacyTxns) {
            if (alreadyLinkedLegacyIds.contains(t.getId())) continue;
            if (isAssumedOpening(t)) continue;
            if (!isEmailSourced(t)) continue;

            CanonicalTransaction matched = matchCanonicalForLegacy(t, rawsByExternalId, rawsByGmailId, sourcesByRawId, canonicalById);
            if (matched != null && matched.getLegacyTransactionId() == null) {
                matched.setLegacyTransactionId(t.getId());
                canonicalRepo.save(matched);
                alreadyLinkedLegacyIds.add(t.getId());
                legacyLinked++;
            }
        }

        if (sourcesRelinked > 0 || legacyLinked > 0) {
            log.info("event=provenance_repair userId={} sourcesChecked={} sourcesRelinked={} legacyLinked={}",
                userId, sourcesChecked, sourcesRelinked, legacyLinked);
        }
        return new RepairSummary(sourcesChecked, sourcesRelinked, legacyLinked);
    }

    private ParsedRaw findBestRawForSource(TransactionSource ts, CanonicalTransaction ct, Transaction linkedLegacy,
                                           Map<Long, ParsedRaw> rawById,
                                           Map<String, List<ParsedRaw>> rawsByExternalId,
                                           Map<String, List<ParsedRaw>> rawsByGmailId,
                                           Set<Long> claimedRawIds) {
        // 1. If we know the linked legacy transaction's fingerprint or gmailMessageId, search that exact pool first.
        if (linkedLegacy != null && linkedLegacy.getProvenance() != null) {
            String fp = linkedLegacy.getProvenance().getSourceFingerprint();
            if (fp != null && rawsByExternalId.containsKey(fp)) {
                ParsedRaw hit = pickBest(rawsByExternalId.get(fp), ts, ct, linkedLegacy, claimedRawIds);
                if (hit != null) return hit;
            }
            String gmailId = linkedLegacy.getProvenance().getSourceEmailId();
            if (gmailId != null && rawsByGmailId.containsKey(gmailId)) {
                ParsedRaw hit = pickBest(rawsByGmailId.get(gmailId), ts, ct, linkedLegacy, claimedRawIds);
                if (hit != null) return hit;
            }
        }

        // 2. If sourceReference is a gmailMessageId or tradeReference, search matching pool.
        String ref = ts.getSourceReference();
        if (ref != null && !ref.isBlank() && rawsByGmailId.containsKey(ref)) {
            ParsedRaw hit = pickBest(rawsByGmailId.get(ref), ts, ct, linkedLegacy, claimedRawIds);
            if (hit != null) return hit;
        }

        // 3. Fallback across all EMAIL raw records for this user (prefer exact tradeReference + date + amount).
        return pickBest(rawById.values(), ts, ct, linkedLegacy, claimedRawIds);
    }

    private ParsedRaw pickBest(Iterable<ParsedRaw> candidates, TransactionSource ts, CanonicalTransaction ct,
                               Transaction linkedLegacy, Set<Long> claimedRawIds) {
        BigDecimal targetAmt = targetAmount(ts, ct);
        LocalDate targetDate = ts.getReportedDate() != null ? ts.getReportedDate() : ct.getTransactionDate();
        String targetGmail = linkedLegacy != null && linkedLegacy.getProvenance() != null
            ? linkedLegacy.getProvenance().getSourceEmailId() : null;
        String targetRef = ts.getSourceReference();

        ParsedRaw best = null;
        int bestScore = -1;
        BigDecimal bestDiff = null;
        for (ParsedRaw cand : candidates) {
            if (claimedRawIds.contains(cand.raw().getId()) && !cand.raw().getId().equals(ts.getRawRecordId())) continue;
            if (!amountCompatible(targetAmt, cand.amount())) continue;
            if (targetDate != null && cand.tradeDate() != null
                    && Math.abs(ChronoUnit.DAYS.between(targetDate, cand.tradeDate())) > 1) {
                continue;
            }
            if (targetGmail != null && cand.gmailMessageId() != null && !targetGmail.equals(cand.gmailMessageId())) {
                continue;
            }
            int score = 0;
            if (targetGmail != null && targetGmail.equals(cand.gmailMessageId())) score += 100;
            if (targetRef != null && !targetRef.isBlank() && targetRef.equalsIgnoreCase(cand.tradeReference())) score += 80;
            if (targetDate != null && targetDate.equals(cand.tradeDate())) score += 20;
            BigDecimal diff = (targetAmt != null && cand.amount() != null)
                ? targetAmt.subtract(cand.amount()).abs() : BigDecimal.ZERO;
            if (diff.compareTo(new BigDecimal("1.00")) <= 0) score += 30;
            if (score > bestScore || (score == bestScore && bestDiff != null && diff.compareTo(bestDiff) < 0)) {
                best = cand;
                bestScore = score;
                bestDiff = diff;
            }
        }
        return best;
    }

    private CanonicalTransaction matchCanonicalForLegacy(Transaction t,
                                                         Map<String, List<ParsedRaw>> rawsByExternalId,
                                                         Map<String, List<ParsedRaw>> rawsByGmailId,
                                                         Map<Long, List<TransactionSource>> sourcesByRawId,
                                                         Map<Long, CanonicalTransaction> canonicalById) {
        BigDecimal legacyAmt = legacyAmount(t);
        LocalDate legacyDate = t.getTransactionDate();
        var prov = t.getProvenance();

        // 1. Exact fingerprint -> raw_financial_data -> transaction_sources -> canonical_transactions
        if (prov != null && prov.getSourceFingerprint() != null) {
            for (ParsedRaw pr : rawsByExternalId.getOrDefault(prov.getSourceFingerprint(), List.of())) {
                CanonicalTransaction ct = unlinkedCanonicalForRaw(pr.raw().getId(), legacyAmt, legacyDate, sourcesByRawId, canonicalById);
                if (ct != null) return ct;
            }
        }

        // 2. Matching gmailMessageId + amount + date
        if (prov != null && prov.getSourceEmailId() != null) {
            CanonicalTransaction best = null;
            BigDecimal bestDiff = null;
            for (ParsedRaw pr : rawsByGmailId.getOrDefault(prov.getSourceEmailId(), List.of())) {
                if (!amountCompatible(legacyAmt, pr.amount())) continue;
                CanonicalTransaction ct = unlinkedCanonicalForRaw(pr.raw().getId(), legacyAmt, legacyDate, sourcesByRawId, canonicalById);
                if (ct == null) continue;
                BigDecimal ctAmt = ct.getNetAmount() != null ? ct.getNetAmount() : ct.getGrossAmount();
                BigDecimal diff = (legacyAmt != null && ctAmt != null) ? legacyAmt.subtract(ctAmt).abs() : BigDecimal.ZERO;
                if (best == null || diff.compareTo(bestDiff) < 0) {
                    best = ct;
                    bestDiff = diff;
                }
            }
            return best;
        }
        return null;
    }

    private CanonicalTransaction unlinkedCanonicalForRaw(Long rawId, BigDecimal legacyAmt, LocalDate legacyDate,
                                                         Map<Long, List<TransactionSource>> sourcesByRawId,
                                                         Map<Long, CanonicalTransaction> canonicalById) {
        for (TransactionSource ts : sourcesByRawId.getOrDefault(rawId, List.of())) {
            CanonicalTransaction ct = canonicalById.get(ts.getTransactionId());
            if (ct == null || ct.getLegacyTransactionId() != null) continue;
            BigDecimal ctAmt = targetAmount(ts, ct);
            if (!amountCompatible(legacyAmt, ctAmt)) continue;
            if (legacyDate != null && ct.getTransactionDate() != null
                    && Math.abs(ChronoUnit.DAYS.between(legacyDate, ct.getTransactionDate())) > 2) {
                continue;
            }
            return ct;
        }
        return null;
    }

    private boolean matchesSource(TransactionSource ts, CanonicalTransaction ct, Transaction linkedLegacy, ParsedRaw pr) {
        BigDecimal targetAmt = targetAmount(ts, ct);
        if (!amountCompatible(targetAmt, pr.amount())) return false;
        LocalDate targetDate = ts.getReportedDate() != null ? ts.getReportedDate() : ct.getTransactionDate();
        if (targetDate != null && pr.tradeDate() != null
                && Math.abs(ChronoUnit.DAYS.between(targetDate, pr.tradeDate())) > 2) {
            return false;
        }
        if (linkedLegacy != null && linkedLegacy.getProvenance() != null) {
            String gmailId = linkedLegacy.getProvenance().getSourceEmailId();
            if (gmailId != null && pr.gmailMessageId() != null && !gmailId.equals(pr.gmailMessageId())) {
                return false;
            }
        }
        return true;
    }

    private ParsedRaw parseRaw(RawFinancialData raw) {
        try {
            String json = rawStore.payload(raw);
            if (json == null || json.isBlank()) return new ParsedRaw(raw, null, null, null, null);
            JsonNode n = mapper.readTree(json);
            String gmailId = text(n, "gmailMessageId");
            LocalDate date = parseDate(text(n, "tradeDate"));
            if (date == null) date = parseDate(text(n, "date"));
            String ref = text(n, "tradeReference");
            if (ref == null) ref = text(n, "reference");
            BigDecimal amt = decimal(n, "amount");
            if (amt == null) {
                BigDecimal qty = decimal(n, "quantity");
                BigDecimal px = decimal(n, "price");
                if (qty != null && px != null) amt = qty.multiply(px).setScale(2, RoundingMode.HALF_UP);
            }
            if (amt == null) {
                BigDecimal units = decimal(n, "units");
                BigDecimal nav = decimal(n, "nav");
                if (units != null && nav != null) amt = units.multiply(nav).setScale(2, RoundingMode.HALF_UP);
            }
            if (amt == null) amt = decimal(n, "principal");
            return new ParsedRaw(raw, gmailId, date, amt, ref);
        } catch (Exception e) {
            return new ParsedRaw(raw, null, null, null, null);
        }
    }

    private static BigDecimal targetAmount(TransactionSource ts, CanonicalTransaction ct) {
        if (ts.getReportedNetAmount() != null && ts.getReportedNetAmount().signum() > 0) return ts.getReportedNetAmount();
        if (ts.getReportedGrossAmount() != null && ts.getReportedGrossAmount().signum() > 0) return ts.getReportedGrossAmount();
        if (ct.getNetAmount() != null && ct.getNetAmount().signum() > 0) return ct.getNetAmount();
        return ct.getGrossAmount();
    }

    private static BigDecimal legacyAmount(Transaction t) {
        if (t == null || t.getQuantity() == null || t.getPrice() == null) return null;
        return t.getQuantity().multiply(t.getPrice()).setScale(2, RoundingMode.HALF_UP);
    }

    static boolean amountCompatible(BigDecimal a, BigDecimal b) {
        if (a == null || b == null || a.signum() <= 0 || b.signum() <= 0) return true;
        BigDecimal tol = a.max(b).multiply(RELATIVE_TOLERANCE).max(FLOOR_TOLERANCE);
        return a.subtract(b).abs().compareTo(tol) <= 0;
    }

    private static boolean isAssumedOpening(Transaction t) {
        return t.getNotes() != null && t.getNotes().contains("Assumed opening position");
    }

    private static boolean isEmailSourced(Transaction t) {
        var p = t.getProvenance();
        return p != null && (p.getSourceEmailId() != null
            || (p.getExtractionMethod() != null && p.getExtractionMethod().contains("LLM")));
    }

    private static String text(JsonNode n, String field) {
        JsonNode v = n.get(field);
        if (v == null || v.isNull()) return null;
        String s = v.asText();
        return s == null || s.isBlank() ? null : s.trim();
    }

    private static BigDecimal decimal(JsonNode n, String field) {
        String s = text(n, field);
        if (s == null) return null;
        try { return new BigDecimal(s); } catch (NumberFormatException e) { return null; }
    }

    private static LocalDate parseDate(String s) {
        if (s == null) return null;
        try { return LocalDate.parse(s); } catch (Exception e) { return null; }
    }
}
