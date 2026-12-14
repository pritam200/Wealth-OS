package com.marketai.learning;

import com.marketai.ai.review.service.ReviewReasonCode;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDateTime;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Collapses one failure that repeats for one sender template into a single gap. The first occurrence waits in
 * the queue as the gap's representative; later ones are closed as "grouped under" it and come back, to be read
 * again under whatever was learned meanwhile, when the representative is decided or a rule changes.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class ParserGapService {

    /** Marker in the note of an item that was grouped, followed by the gap's id and a closing bracket. */
    public static final String NOTE_MARK = "parser gap #";
    private static final Pattern NOTE_ID = Pattern.compile("parser gap #(\\d+)\\)");

    /**
     * Reasons that come from how a template is read, so the same template fails the same way every time. A scheme
     * or symbol that cannot be matched is not here: those differ per fund and are taught by aliases instead.
     */
    static final Set<String> COLLAPSIBLE = Set.of("AMOUNT_NOT_IN_LINE", "FIGURES_NOT_IN_TEXT", "DATE_NOT_STATED",
        "UNITS_NOT_STATED", "NO_EVIDENCE");

    private final ParserGapRepository repo;

    /** An occurrence that belongs to a gap already waiting on a representative. */
    public record Grouping(ParserGap gap, Long representativeItemId) {
        public String note() {
            return "Grouped with item #" + representativeItemId + " (" + NOTE_MARK + gap.getId() + "): the same failure ("
                + gap.getReasonCode() + ") as " + gap.getOpenCount() + " email" + (gap.getOpenCount() == 1 ? "" : "s")
                + " from this sender. It is read again once that item is decided or a rule is learned.";
        }
    }

    /**
     * Records that an item is waiting for this reason. When the same failure already has a representative waiting,
     * returns the grouping so the caller closes this item under it; otherwise this item becomes the representative.
     */
    @Transactional
    public Optional<Grouping> observe(Long userId, String gmailMessageId, Long itemId, String sender, String subject,
                                      String reason, String evidence, Predicate<Long> stillWaiting) {
        String code = ReviewReasonCode.of(reason);
        String domain = TemplateShape.domain(sender), shape = TemplateShape.subject(subject);
        if (userId == null || itemId == null || !COLLAPSIBLE.contains(code) || domain.isEmpty() || shape.isEmpty()) return Optional.empty();
        String key = sha(userId + "|" + domain + "|" + shape + "|" + code);
        LocalDateTime now = LocalDateTime.now();
        ParserGap gap = repo.findByUserIdAndGapKey(userId, key).orElse(null);
        if (gap == null) {
            gap = ParserGap.builder().userId(userId).gapKey(key).senderDomain(domain).subjectShape(shape).reasonCode(code)
                .sample(trim(LearningMask.mask(evidence), 500)).openCount(0).status(ParserGap.Status.OPEN).firstSeen(now).lastSeen(now).build();
        } else if (gap.getStatus() == ParserGap.Status.RESOLVED) {
            gap.setStatus(ParserGap.Status.OPEN);
            gap.setOpenCount(0);
            gap.setMessageIds(null);
            gap.setSample(trim(LearningMask.mask(evidence), 500));
        }
        String ids = gap.getMessageIds() == null ? "" : gap.getMessageIds();
        boolean seen = gmailMessageId != null && List.of(ids.split(",")).contains(gmailMessageId);
        if (!seen) {
            gap.setOpenCount(gap.getOpenCount() + 1);
            if (gmailMessageId != null) {
                ids = ids.isEmpty() ? gmailMessageId : ids + "," + gmailMessageId;
                while (ids.length() > 2000) ids = ids.substring(ids.indexOf(',') + 1);
                gap.setMessageIds(ids);
            }
        }
        gap.setLastSeen(now);
        Long rep = gap.getRepresentativeItemId();
        if (rep != null && !rep.equals(itemId) && stillWaiting.test(rep)) {
            repo.save(gap);
            return Optional.of(new Grouping(gap, rep));
        }
        gap.setRepresentativeItemId(itemId);
        repo.save(gap);
        return Optional.empty();
    }

    /** Reason code of the gap that collects one mandate's debits whose scheme no document names. */
    public static final String MANDATE_REASON = "SIP_SCHEME_UNVERIFIED";

    /**
     * One gap for a bank mandate whose debits name no scheme, however many debits there are: the count is refreshed, the
     * representative item is the one synthetic review item for them all, and the gap reopens if it had been closed.
     */
    @Transactional
    public ParserGap recordMandateGap(Long userId, String mandateKey, int debits, Long itemId, String sample) {
        String key = sha(userId + "|mandate|" + mandateKey);
        LocalDateTime now = LocalDateTime.now();
        ParserGap gap = repo.findByUserIdAndGapKey(userId, key).orElseGet(() -> ParserGap.builder().userId(userId).gapKey(key)
            .senderDomain("bank-mandate").subjectShape("mandate " + (mandateKey == null ? "" : mandateKey.replace("|", " ").trim()))
            .reasonCode(MANDATE_REASON).status(ParserGap.Status.OPEN).firstSeen(now).lastSeen(now).openCount(0).build());
        gap.setStatus(ParserGap.Status.OPEN);
        gap.setOpenCount(debits);
        gap.setRepresentativeItemId(itemId);
        gap.setSample(trim(sample, 500));
        gap.setLastSeen(now);
        return repo.save(gap);
    }

    /** The mandate gap whose representative item was closed because its debits are all attributed. */
    @Transactional
    public void resolveMandateGap(Long userId, Long itemId) {
        resolveRepresentedBy(userId, itemId);
    }

    /** The gap an item represented is settled by a decision on it: the items grouped under it can be read again. */
    @Transactional
    public int resolveRepresentedBy(Long userId, Long itemId) {
        List<ParserGap> gaps = repo.findByUserIdAndRepresentativeItemId(userId, itemId);
        for (ParserGap g : gaps) {
            g.setStatus(ParserGap.Status.RESOLVED);
            repo.save(g);
        }
        return gaps.size();
    }

    /** Whether the gap named in an item's note has been settled, so the item should be read again. */
    public boolean isSettled(Long userId, String note) {
        if (note == null) return false;
        Matcher m = NOTE_ID.matcher(note);
        if (!m.find()) return false;
        return repo.findById(Long.valueOf(m.group(1))).filter(g -> g.getUserId().equals(userId))
            .map(g -> g.getStatus() == ParserGap.Status.RESOLVED).orElse(true);
    }

    public List<ParserGap> list(Long userId) { return repo.findByUserIdOrderByLastSeenDesc(userId); }

    private static String trim(String s, int max) { return s == null || s.length() <= max ? s : s.substring(0, max); }

    private static String sha(String s) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
