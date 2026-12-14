package com.marketai.charges.service;

import com.marketai.card.entity.CardPayment;
import com.marketai.card.entity.CardPaymentStatus;
import com.marketai.card.entity.CardStatement;
import com.marketai.card.entity.CreditCard;
import com.marketai.card.repository.CardPaymentRepository;
import com.marketai.card.repository.CardStatementRepository;
import com.marketai.card.repository.CreditCardRepository;
import com.marketai.charges.api.ChargeDtos.*;
import com.marketai.charges.domain.*;
import com.marketai.charges.repo.ChargePatternDecisionRepository;
import com.marketai.charges.repo.DetectedChargeRepository;
import com.marketai.statement.domain.LinkedEntityType;
import com.marketai.statement.domain.Statement;
import com.marketai.statement.repo.StatementRepository;
import com.marketai.statement.repo.StatementTransactionLinkRepository;
import com.marketai.statement.service.StatementLinkService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.http.HttpStatus;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

/**
 * Finds the bank and institution charges in a user's own records and keeps them as
 * {@link DetectedCharge} rows. A refresh reads the sources, drops lines that are not charges, pairs GST
 * with its charge, analyses the series and rewrites the rows for the user; rows are keyed on the
 * source record, so running it again changes nothing. Source records are never modified, and every
 * read and write is scoped to the user.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class ChargeDetectionService {

    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    private static final long FRESH_MILLIS = 5 * 60_000L;
    private static final int CHUNK = 400;

    private final DetectedChargeRepository charges;
    private final ChargePatternDecisionRepository decisions;
    private final ChargeSourceReader reader;
    private final CreditCardRepository cardRepo;
    private final CardStatementRepository cardStatementRepo;
    private final CardPaymentRepository paymentRepo;
    private final StatementLinkService statementLinks;
    private final StatementTransactionLinkRepository linkRepo;
    private final StatementRepository statementRepo;
    private final org.springframework.transaction.PlatformTransactionManager txManager;

    private final Map<Long, Object> locks = new ConcurrentHashMap<>();
    private final Map<Long, Long> refreshedAt = new ConcurrentHashMap<>();

    // ------------------------------------------------------------------ reading

    /** Refreshes the user's charges when they were last refreshed more than a few minutes ago. */
    public void ensureFresh(Long userId) {
        Long at = refreshedAt.get(userId);
        if (at != null && System.currentTimeMillis() - at < FRESH_MILLIS) return;
        refresh(userId);
    }

    @Transactional(readOnly = true)
    public ChargePage list(Long userId, Filter f, int page, int size) {
        List<DetectedCharge> rows = charges.findByUserIdOrderByChargeDateDescIdDesc(userId).stream()
            .filter(f::matches).toList();
        BigDecimal counted = rows.stream().filter(c -> c.getStatus().counts()).map(DetectedCharge::getTotalAmount)
            .reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal possible = rows.stream().filter(c -> c.getStatus() == ChargeStatus.POSSIBLE).map(DetectedCharge::getTotalAmount)
            .reduce(BigDecimal.ZERO, BigDecimal::add);
        int p = Math.max(0, page), s = Math.min(Math.max(1, size), 500);
        int from = Math.min(rows.size(), p * s), to = Math.min(rows.size(), from + s);
        return new ChargePage(rows.subList(from, to).stream().map(ChargeDetectionService::toDto).toList(), p, s,
            rows.size(), counted, possible);
    }

    @Transactional(readOnly = true)
    public Summary summary(Long userId, Integer year) {
        LocalDate today = LocalDate.now(IST);
        int y = year == null ? today.getYear() : year;
        return ChargeSummaryBuilder.build(charges.findByUserId(userId), y, today);
    }

    /** Which charges a list request wants; every field is optional. */
    public record Filter(String bank, String account, ChargeCategory category, Integer month, Integer year,
                         ChargeFlag flag, ChargeStatus status, Boolean possibleOnly, String q) {
        boolean matches(DetectedCharge c) {
            if (bank != null && !bank.isBlank()
                && !ChargeCandidate.instKey(c.getInstitution()).equals(ChargeCandidate.instKey(bank))) return false;
            if (account != null && !account.isBlank()) {
                String a = account.toLowerCase(Locale.ROOT);
                boolean hit = (c.getAccountMask() != null && c.getAccountMask().equals(account))
                    || (c.getAccountLabel() != null && c.getAccountLabel().toLowerCase(Locale.ROOT).contains(a));
                if (!hit) return false;
            }
            if (category != null && c.getCategory() != category) return false;
            if (year != null && c.getChargeDate().getYear() != year) return false;
            if (month != null && c.getChargeDate().getMonthValue() != month) return false;
            if (flag != null && !ChargeSummaryBuilder.flagsOf(c).contains(flag)) return false;
            if (status != null && c.getStatus() != status) return false;
            if (Boolean.TRUE.equals(possibleOnly) && c.getStatus() != ChargeStatus.POSSIBLE) return false;
            if (q != null && !q.isBlank()) {
                String needle = q.toLowerCase(Locale.ROOT);
                String hay = (c.getDescription() + " " + c.getInstitution() + " " + c.getAccountLabel()).toLowerCase(Locale.ROOT);
                if (!hay.contains(needle)) return false;
            }
            return true;
        }
    }

    // ------------------------------------------------------------------ the user's decision

    /**
     * Confirms or rejects a charge. By default the decision is remembered for every charge with the
     * same kind of description, now and later, so "SMS CHRG" is answered once.
     */
    @Transactional
    public ChargeDto decide(Long userId, Long chargeId, boolean confirmed, boolean applyToSimilar) {
        DetectedCharge row = charges.findByIdAndUserId(chargeId, userId)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Charge not found"));
        String key = applyToSimilar && row.getPatternKey() != null && !row.getPatternKey().isBlank()
            ? row.getPatternKey() : idKey(row.getSourceType(), row.getSourceId());
        ChargePatternDecision d = decisions.findByUserIdAndPatternKey(userId, key)
            .orElseGet(() -> ChargePatternDecision.builder().userId(userId).patternKey(key).build());
        d.setConfirmed(confirmed);
        d.setDecidedAt(Instant.now());
        decisions.save(d);
        refresh(userId);
        return charges.findByIdAndUserId(chargeId, userId).map(ChargeDetectionService::toDto)
            .orElseGet(() -> toDto(row));
    }

    // ------------------------------------------------------------------ refresh

    public RefreshResult refresh(Long userId) {
        synchronized (locks.computeIfAbsent(userId, k -> new Object())) {
            RefreshResult r = new org.springframework.transaction.support.TransactionTemplate(txManager)
                .execute(status -> doRefresh(userId));
            refreshedAt.put(userId, System.currentTimeMillis());
            return r;
        }
    }

    private RefreshResult doRefresh(Long userId) {
        try {
            statementLinks.syncEmailLinks(userId);
        } catch (RuntimeException e) {
            log.warn("Could not link statements before detecting charges for user {}: {}", userId, e.getMessage());
        }
        List<CreditCard> cards = cardRepo.findByUserIdOrderByCreatedAtDesc(userId);
        List<ChargeCandidate> found = dedupe(reader.read(userId, cards));
        attachStatements(userId, found);
        applyStatus(userId, found);
        GstPairing.pair(found);

        Map<Long, ChargeAnalyzer.CardInfo> cardInfo = new HashMap<>();
        for (CreditCard c : cards) {
            cardInfo.put(c.getId(), new ChargeAnalyzer.CardInfo(c.getId(), c.getName(), c.getIssuer(), c.getLastFour(),
                c.getAnnualFee(), c.getBenefits()));
        }
        List<ChargeAnalyzer.StatementInfo> statements = new ArrayList<>();
        for (CardStatement s : cardStatementRepo.findByUserId(userId)) {
            statements.add(new ChargeAnalyzer.StatementInfo(s.getCardId(), s.getStatementDate(), s.getDueDate(),
                s.getMinimumDue(), s.getTotalDue()));
        }
        List<ChargeAnalyzer.PaymentInfo> payments = new ArrayList<>();
        for (CardPayment p : paymentRepo.findByUserIdOrderByPaymentDateDesc(userId)) {
            if (p.getStatus() == CardPaymentStatus.CONFIRMED) {
                payments.add(new ChargeAnalyzer.PaymentInfo(p.getCardId(), p.getPaymentDate(), p.getAmount()));
            }
        }
        ChargeAnalyzer.analyse(found, new ChargeAnalyzer.Context(cardInfo, statements, payments,
            LocalDate.now(IST), reader.historyStart(userId)));

        return persist(userId, found);
    }

    private RefreshResult persist(Long userId, List<ChargeCandidate> found) {
        Map<String, DetectedCharge> existing = new HashMap<>();
        for (DetectedCharge e : charges.findByUserId(userId)) existing.put(key(e.getSourceType(), e.getSourceId()), e);

        List<DetectedCharge> toSave = new ArrayList<>();
        Set<String> keep = new HashSet<>();
        int possible = 0, total = 0;
        for (ChargeCandidate c : found) {
            if (c.mergedIntoBase) continue;
            String k = key(c.sourceType, c.sourceId);
            keep.add(k);
            DetectedCharge row = existing.get(k);
            if (row == null) row = DetectedCharge.builder().userId(userId).sourceType(c.sourceType).sourceId(c.sourceId).build();
            fill(row, c);
            toSave.add(row);
            total++;
            if (c.status == ChargeStatus.POSSIBLE) possible++;
        }
        List<DetectedCharge> stale = existing.entrySet().stream().filter(e -> !keep.contains(e.getKey()))
            .map(Map.Entry::getValue).toList();
        charges.deleteAll(stale);
        charges.saveAll(toSave);
        return new RefreshResult(total, possible, stale.size());
    }

    private static void fill(DetectedCharge row, ChargeCandidate c) {
        row.setInstitution(cut(c.institution, 120));
        row.setAccountMask(cut(c.accountMask, 30));
        row.setAccountLabel(cut(c.accountLabel != null ? c.accountLabel : ChargeSourceReader.label(c.institution, c.accountMask), 200));
        row.setCardId(c.cardId);
        row.setDescription(cut(c.description, 500));
        row.setChargeDate(c.date);
        row.setBaseAmount(c.base);
        row.setGstAmount(c.gst);
        row.setTotalAmount(c.total());
        row.setCategory(c.category);
        row.setRuleId(cut(c.ruleId, 60));
        row.setEvidence(cut(c.evidence, 300));
        row.setConfidence(c.confidence);
        row.setStatus(c.status);
        row.setPatternKey(cut(c.patternKey, 200));
        row.setRecurring(c.recurring);
        row.setExpected(c.expected);
        row.setFlags(c.status.counts() && !c.flags.isEmpty()
            ? c.flags.keySet().stream().map(Enum::name).collect(Collectors.joining(",")) : null);
        row.setFlagReasons(c.status.counts() && !c.flags.isEmpty() ? cut(ChargeAnalyzer.writeReasons(c.flags), 2000) : null);
        row.setGstSourceKey(c.gstSources.length() == 0 ? null : cut(c.gstSources.toString(), 200));
        row.setStatementId(c.statementId);
        row.setUpdatedAt(Instant.now());
    }

    // ------------------------------------------------------------------ steps

    /**
     * The same fee often arrives twice, as an email alert and as a line on the statement. One copy is
     * kept, preferring the card statement line, then the ledger row, then the expense.
     */
    static List<ChargeCandidate> dedupe(List<ChargeCandidate> in) {
        Set<Long> coveredExpenses = new HashSet<>();
        for (ChargeCandidate c : in) {
            if (c.sourceType == ChargeSourceType.CARD_LINE && c.matchedExpenseId != null) coveredExpenses.add(c.matchedExpenseId);
        }
        List<ChargeCandidate> sorted = in.stream()
            .sorted(Comparator.comparingInt((ChargeCandidate c) -> priority(c.sourceType))
                .thenComparing(c -> c.date).thenComparing(c -> c.sourceId))
            .toList();
        List<ChargeCandidate> kept = new ArrayList<>();
        for (ChargeCandidate c : sorted) {
            if (c.sourceType == ChargeSourceType.EXPENSE && coveredExpenses.contains(c.sourceId)) continue;
            boolean duplicate = false;
            for (ChargeCandidate k : kept) {
                if (k.sourceType != c.sourceType && k.date.equals(c.date) && k.amount.compareTo(c.amount) == 0
                    && k.category == c.category && k.gstLine == c.gstLine && GstPairing.compatible(k, c)
                    && k.sourceType != ChargeSourceType.PORTFOLIO_TXN && c.sourceType != ChargeSourceType.PORTFOLIO_TXN) {
                    duplicate = true;
                    break;
                }
            }
            if (!duplicate) kept.add(c);
        }
        return kept;
    }

    private static int priority(ChargeSourceType t) {
        return switch (t) {
            case CARD_LINE -> 1;
            case CANONICAL -> 2;
            case EXPENSE -> 3;
            case PORTFOLIO_TXN -> 0;
        };
    }

    /** Finds the statement each charge was read from and borrows its bank and account when the charge names none. */
    private void attachStatements(Long userId, List<ChargeCandidate> found) {
        Map<LinkedEntityType, Set<Long>> wanted = new EnumMap<>(LinkedEntityType.class);
        for (ChargeCandidate c : found) {
            for (ChargeCandidate.LinkRef r : c.linkRefs) {
                wanted.computeIfAbsent(r.type(), t -> new HashSet<>()).add(r.id());
            }
        }
        Map<String, Long> statementOf = new HashMap<>();
        for (Map.Entry<LinkedEntityType, Set<Long>> e : wanted.entrySet()) {
            List<Long> ids = new ArrayList<>(e.getValue());
            for (int i = 0; i < ids.size(); i += CHUNK) {
                var links = linkRepo.findByUserIdAndEntityTypeAndEntityIdIn(userId, e.getKey(),
                    ids.subList(i, Math.min(ids.size(), i + CHUNK)));
                for (var l : links) statementOf.merge(e.getKey() + ":" + l.getEntityId(), l.getStatementId(), Math::min);
            }
        }
        Set<Long> statementIds = new HashSet<>();
        for (ChargeCandidate c : found) {
            for (ChargeCandidate.LinkRef r : c.linkRefs) {
                Long s = statementOf.get(r.type() + ":" + r.id());
                if (s != null && (c.statementId == null || s < c.statementId)) c.statementId = s;
            }
            if (c.statementId != null) statementIds.add(c.statementId);
        }
        if (statementIds.isEmpty()) return;
        Map<Long, Statement> statements = new HashMap<>();
        for (Statement s : statementRepo.findByIdInAndUserId(statementIds, userId)) statements.put(s.getId(), s);
        for (ChargeCandidate c : found) {
            Statement s = c.statementId == null ? null : statements.get(c.statementId);
            if (s == null || c.accountKnown) continue;
            if ((c.institution == null || c.institution.isBlank()) && s.getInstitution() != null) c.institution = s.getInstitution();
            if ((c.accountMask == null || c.accountMask.isBlank()) && s.getAccountMask() != null
                && ChargeCandidate.instKey(c.institution).equals(ChargeCandidate.instKey(s.getInstitution()))) {
                c.accountMask = s.getAccountMask();
            }
        }
    }

    private void applyStatus(Long userId, List<ChargeCandidate> found) {
        Map<String, Boolean> decided = new HashMap<>();
        for (ChargePatternDecision d : decisions.findByUserId(userId)) decided.put(d.getPatternKey(), d.isConfirmed());
        for (ChargeCandidate c : found) {
            Boolean byId = decided.get(idKey(c.sourceType, c.sourceId));
            Boolean byPattern = c.patternKey == null || c.patternKey.isBlank() ? null : decided.get(c.patternKey);
            Boolean decision = byId != null ? byId : byPattern;
            if (decision != null) c.status = decision ? ChargeStatus.USER_CONFIRMED : ChargeStatus.REJECTED;
            else c.status = c.confidence >= ChargeClassifier.DETECTED_THRESHOLD ? ChargeStatus.DETECTED : ChargeStatus.POSSIBLE;
        }
    }

    // ------------------------------------------------------------------ helpers

    static ChargeDto toDto(DetectedCharge c) {
        Map<ChargeFlag, String> reasons = ChargeAnalyzer.parseReasons(c.getFlagReasons());
        List<FlagDto> flags = reasons.entrySet().stream().map(e -> new FlagDto(e.getKey().name(), e.getValue())).toList();
        return new ChargeDto(c.getId(), c.getInstitution(), c.getAccountMask(), c.getAccountLabel(), c.getDescription(),
            c.getChargeDate(), c.getBaseAmount(), c.getGstAmount(), c.getTotalAmount(), c.getCategory().name(),
            c.getCategory().label(), c.getStatus().name(), c.getStatus() == ChargeStatus.POSSIBLE, c.getStatus().counts(),
            c.getConfidence(), c.getRuleId(), c.getEvidence(), c.isRecurring(), c.isExpected(), flags, c.getStatementId(),
            c.getSourceType().name());
    }

    private static String key(ChargeSourceType t, Long id) { return t + ":" + id; }

    static String idKey(ChargeSourceType t, Long id) { return "ID:" + t + ":" + id; }

    private static String cut(String v, int max) {
        return v == null ? null : v.length() <= max ? v : v.substring(0, max);
    }
}
