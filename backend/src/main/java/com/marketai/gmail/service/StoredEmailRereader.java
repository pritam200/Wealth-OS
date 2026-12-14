package com.marketai.gmail.service;

import com.marketai.ai.audit.entity.AiAuditTrail;
import com.marketai.ai.audit.repository.AiAuditTrailRepository;
import com.marketai.ai.review.entity.EmailReviewItem;
import com.marketai.ai.review.service.EmailReviewService;
import com.marketai.auth.entity.User;
import com.marketai.gmail.ledger.EmailFinancialEvent;
import com.marketai.gmail.ledger.EmailFinancialEventRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Reads queued emails again from what this app already kept of them, with no Gmail call and no
 * model call. Every extraction is stored whole in the AI audit trail — the exact text the extractor
 * was shown, chunk by chunk, and what it answered — so today's rules, checks and importer can be
 * run over it again. That is what lets an item queued under an older reader be settled without
 * waiting for a new email, and without spending model quota.
 *
 * <p>A message is replayed only when its stored text can be identified with certainty: the item's
 * own quoted evidence must appear in exactly the series of chunks chosen, every chunk must have a
 * stored answer, and an attachment must still be known to the ledger. Anything else is left to the
 * regular re-read from Gmail.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class StoredEmailRereader {

    static final String EXTRACT_TASK = "EMAIL_LLM_EXTRACT";
    /** Item indexes below this belong to the email body; the rest to an attachment's block of 1000. */
    static final int BODY_INDEX_LIMIT = 100;

    private static final Pattern SUBJECT_LINE = Pattern.compile("^Subject: (.*?)(?: \\(part (\\d+) of (\\d+)\\))?$");

    private final AiAuditTrailRepository auditRepo;
    private final EmailFinancialEventRepository eventRepo;
    private final EmailLLMParserService parser;
    private final EmailReviewService reviewService;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.marketai.gmail.repository.PendingPdfRepository pendingPdfRepo;

    /**
     * Re-reads statement PDFs currently marked {@code totalsCheck = MISMATCHED} from their stored
     * audit-trail text under today's row-boundary chunking, statement-totals, and duplicate rules
     * (no Gmail call). First replays stored chunk answers (no model call); if totals still mismatch
     * — e.g. a genuinely truncated earlier read — re-reads the joined stored text in row-boundary
     * chunks so every row is extracted while duplicate rules prevent double-booking. Clears the
     * mismatch on the {@code PendingPdf} once the totals add up so the reconciliation issue closes.
     */
    public int rereadMismatchedStatements(User user) {
        if (pendingPdfRepo == null || user == null) return 0;
        int cleared = 0;
        for (var pdf : pendingPdfRepo.findByUserIdAndCounts_TotalsCheck(user.getId(), "MISMATCHED")) {
            if (pdf.getGmailMessageId() == null) continue;
            if (com.marketai.reconciliation.check.StatementTotalsMismatchCheck.isFalsePositive(pdf)) continue;
            List<Series> cands = candidates(user.getId(), pdf.getGmailMessageId());
            if (cands.isEmpty()) continue;
            Series series = cands.stream()
                .max(java.util.Comparator.comparing(Series::newest))
                .orElse(null);
            if (series == null) continue;
            try {
                var doc = new EmailLLMParserService.SourceDoc(
                    pdf.getAttachmentId(), pdf.getFilename(), pdf.getContentHash(),
                    com.marketai.common.ledger.Provenance.PDF_LLM);
                var stored = new EmailLLMParserService.StoredRead(series.chunks(), series.outputs());
                int base = Math.abs((pdf.getAttachmentId() != null ? pdf.getAttachmentId() : String.valueOf(pdf.getId())).hashCode() % 900) * 1000 + 100_000;
                EmailLLMParserService.Result result = parser.reprocessStored(
                    user.getId(), user, series.from(), series.subject(),
                    pdf.getGmailMessageId(), base, doc, stored);
                if (result != null && "MISMATCHED".equals(result.getTotalsCheck())) {
                    // Stored answers themselves missed rows: re-read the stored full text in row-boundary chunks.
                    result = parser.process(
                        user.getId(), user, series.from(), series.subject(),
                        series.joined(), pdf.getGmailMessageId(), null, base, doc);
                }
                if (result != null && !"MISMATCHED".equals(result.getTotalsCheck()) && !result.isIncomplete()) {
                    pdf.getCounts().setTotalsCheck(result.getTotalsCheck() != null ? result.getTotalsCheck() : "MATCHED");
                    pdf.getCounts().setTotalsDetail(null);
                    pendingPdfRepo.save(pdf);
                    cleared++;
                    log.info("Stored re-read cleared totals mismatch on statement PDF #{} ({})", pdf.getId(), pdf.getGmailMessageId());
                }
            } catch (RuntimeException ex) {
                log.warn("Stored re-read of mismatched statement PDF #{} failed: {}", pdf.getId(), ex.toString());
            }
        }
        return cleared;
    }

    /** One stored reading of a source: the chunks, in order, and the answer kept for each. */
    record Series(String from, String subject, List<String> chunks, Map<String, String> outputs,
                  java.time.LocalDateTime newest) {
        String joined() { return String.join("\n", chunks); }
    }

    /** What a pass did: messages replayed, and the ids of every message it attempted. */
    public record Pass(int messagesRead, int messagesSkipped, Set<String> attempted) {}

    /**
     * Replays up to {@code maxMessages} of the messages the given pending items belong to.
     *
     * @param skip message ids already attempted by this process (null to attempt all)
     */
    public Pass reread(User user, Collection<EmailReviewItem> pending, int maxMessages, Set<String> skip) {
        Map<String, List<EmailReviewItem>> byMessage = new LinkedHashMap<>();
        for (EmailReviewItem item : pending) {
            if (item.getGmailMessageId() == null) continue;
            byMessage.computeIfAbsent(item.getGmailMessageId(), k -> new ArrayList<>()).add(item);
        }
        int read = 0, skipped = 0;
        Set<String> attempted = new java.util.LinkedHashSet<>();
        for (Map.Entry<String, List<EmailReviewItem>> e : byMessage.entrySet()) {
            if (read >= maxMessages) break;
            String messageId = e.getKey();
            if (skip != null && skip.contains(messageId)) continue;
            try {
                int groups = rereadMessage(user, messageId, e.getValue());
                attempted.add(messageId);
                if (groups > 0) read++; else skipped++;
            } catch (RuntimeException ex) {
                attempted.add(messageId);
                skipped++;
                log.warn("Stored re-read of {} failed: {}", messageId, ex.toString());
            }
        }
        return new Pass(read, skipped, attempted);
    }

    /** Replays each source of one message that can be identified; returns how many were replayed. */
    int rereadMessage(User user, String messageId, List<EmailReviewItem> items) {
        List<Series> candidates = candidates(user.getId(), messageId);
        if (candidates.isEmpty()) return 0;

        Map<Integer, List<EmailReviewItem>> groups = new TreeMap<>();
        for (EmailReviewItem item : items) groups.computeIfAbsent(sourceBase(item.getItemIndex()), k -> new ArrayList<>()).add(item);

        int replayed = 0;
        for (Map.Entry<Integer, List<EmailReviewItem>> g : groups.entrySet()) {
            int base = g.getKey();
            Series series = choose(candidates, g.getValue(), groups.size() == 1);
            if (series == null) continue;
            EmailLLMParserService.SourceDoc doc = EmailLLMParserService.SourceDoc.BODY;
            if (base >= BODY_INDEX_LIMIT) {
                doc = attachmentOf(user.getId(), messageId, g.getValue());
                if (doc == null) continue;
            }
            var stored = new EmailLLMParserService.StoredRead(series.chunks(), series.outputs());
            if (base < BODY_INDEX_LIMIT) {
                // Only the body's own items may be cleared: an attachment's are read on their own.
                var outer = reviewService.beginAttachmentReread();
                EmailLLMParserService.Result result = null;
                try {
                    result = parser.reprocessStored(user.getId(), user, series.from(), series.subject(), messageId, 0, doc, stored);
                } finally {
                    reviewService.finishAttachmentReread(user.getId(), messageId, -1, BODY_INDEX_LIMIT,
                        result != null && !result.isIncomplete(), outer);
                }
            } else {
                parser.reprocessStored(user.getId(), user, series.from(), series.subject(), messageId, base, doc, stored);
            }
            replayed++;
        }
        return replayed;
    }

    static int sourceBase(int itemIndex) {
        return itemIndex < BODY_INDEX_LIMIT ? 0 : (itemIndex / 1000) * 1000;
    }

    /**
     * The stored reading that these items came from: the one whose text contains the item's quoted
     * evidence, the newest if several do, or the only one when nothing else could be a rival.
     */
    static Series choose(List<Series> candidates, List<EmailReviewItem> items, boolean onlySource) {
        List<Series> matching = new ArrayList<>();
        for (Series s : candidates) {
            String joined = s.joined();
            String text = normalise(joined);
            for (EmailReviewItem item : items) {
                if (evidenceMatches(joined, text, item.getEvidence())) {
                    matching.add(s);
                    break;
                }
            }
        }
        if (!matching.isEmpty()) {
            return matching.stream().max(java.util.Comparator.comparing(Series::newest)).orElse(null);
        }
        boolean anyEvidence = items.stream().anyMatch(i -> evidenceProbe(i.getEvidence()) != null);
        if (!anyEvidence && onlySource && candidates.size() == 1) return candidates.get(0);
        return null;
    }

    private static boolean evidenceMatches(String joined, String normalisedJoined, String evidence) {
        String ev = evidenceProbe(evidence);
        if (ev == null) return false;
        if (normalisedJoined.contains(ev)
                || com.marketai.document.extract.SpanVerifier.appearsIn(joined, rawProbe(evidence))) {
            return true;
        }
        // A split or inverted statement row's evidence does not appear verbatim as one block, but
        // its printed amount + running balance pair and a narrative line from the row do.
        var figs = com.marketai.gmail.parser.StatementRowRepair.extractRowFigures(evidence);
        if (figs.isEmpty()) return false;
        if (!com.marketai.document.extract.SpanVerifier.containsAmount(joined, figs.get().amount())
                || !com.marketai.document.extract.SpanVerifier.containsAmount(joined, figs.get().balance())) {
            return false;
        }
        for (String line : evidence.split("\\R")) {
            String trimmed = line.trim();
            if (trimmed.length() >= 12 && com.marketai.document.extract.SpanVerifier.appearsIn(joined, trimmed)) {
                return true;
            }
        }
        return false;
    }

    private static String evidenceProbe(String evidence) {
        if (evidence == null) return null;
        String n = normalise(evidence);
        if (n.length() < 12) return null;
        return n.length() > 120 ? n.substring(0, 120) : n;
    }

    private static String rawProbe(String evidence) {
        if (evidence == null) return null;
        String n = evidence.replaceAll("\\s+", " ").trim();
        if (n.length() < 12) return null;
        return n.length() > 120 ? n.substring(0, 120) : n;
    }

    static String normalise(String s) {
        return s == null ? "" : s.replaceAll("\\s+", " ").trim().toLowerCase(Locale.ROOT);
    }

    private EmailLLMParserService.SourceDoc attachmentOf(Long userId, String messageId, List<EmailReviewItem> items) {
        for (EmailReviewItem item : items) {
            for (EmailFinancialEvent ev : eventRepo.findByUserIdAndGmailMessageIdAndItemIndex(userId, messageId, item.getItemIndex())) {
                if (ev.getAttachmentId() != null) {
                    return new EmailLLMParserService.SourceDoc(ev.getAttachmentId(), ev.getAttachmentName(),
                        ev.getDocumentHash(), ev.getExtractionMethod());
                }
            }
        }
        return null;
    }

    /**
     * Every complete, unambiguous stored reading of the message: for each subject and part count,
     * the newest answer to each chunk. A part with differing texts makes a multi-part series
     * ambiguous, so it is dropped; single-chunk readings of differing texts are separate candidates.
     */
    List<Series> candidates(Long userId, String messageId) {
        Map<String, Map<Integer, Map<String, AiAuditTrail>>> bySeries = new LinkedHashMap<>();
        Map<String, String[]> headers = new LinkedHashMap<>();
        for (AiAuditTrail row : auditRepo.findByUserIdAndReferenceIdOrderByCreatedAtDesc(userId, messageId)) {
            if (!EXTRACT_TASK.equals(row.getTask()) || row.getPrompt() == null || !row.getPrompt().startsWith("From: ")) continue;
            int split = row.getPrompt().indexOf("\n\n");
            if (split < 0) continue;
            String[] head = row.getPrompt().substring(0, split).split("\n", 2);
            if (head.length < 2) continue;
            Matcher m = SUBJECT_LINE.matcher(head[1]);
            if (!m.matches()) continue;
            int part = m.group(2) == null ? 1 : Integer.parseInt(m.group(2));
            int total = m.group(3) == null ? 1 : Integer.parseInt(m.group(3));
            String key = m.group(1) + "\u0000" + total;
            headers.putIfAbsent(key, new String[]{head[0].substring("From: ".length()), m.group(1), String.valueOf(total)});
            Map<String, AiAuditTrail> byPrompt = bySeries.computeIfAbsent(key, k -> new TreeMap<>())
                .computeIfAbsent(part, k -> new LinkedHashMap<>());
            AiAuditTrail kept = byPrompt.get(row.getPrompt());
            // The newest answer wins, but a reading that failed never hides an earlier one that did not.
            if (kept == null || (!hasOutput(kept) && hasOutput(row))) byPrompt.put(row.getPrompt(), row);
        }
        List<Series> out = new ArrayList<>();
        for (Map.Entry<String, Map<Integer, Map<String, AiAuditTrail>>> e : bySeries.entrySet()) {
            String[] h = headers.get(e.getKey());
            int total = Integer.parseInt(h[2]);
            Map<Integer, Map<String, AiAuditTrail>> parts = e.getValue();
            if (parts.size() != total) continue;
            boolean complete = true;
            for (int p = 1; p <= total; p++) complete &= parts.containsKey(p);
            if (!complete) continue;
            if (total == 1) {
                for (AiAuditTrail row : parts.get(1).values()) addIfPresent(out, series(h, List.of(row)));
            } else if (parts.values().stream().allMatch(v -> v.size() == 1)) {
                List<AiAuditTrail> rows = new ArrayList<>();
                for (int p = 1; p <= total; p++) rows.add(parts.get(p).values().iterator().next());
                addIfPresent(out, series(h, rows));
            }
        }
        return out;
    }

    private static void addIfPresent(List<Series> out, Series s) {
        if (s != null) out.add(s);
    }

    private static boolean hasOutput(AiAuditTrail row) {
        return row.getRawOutput() != null && !row.getRawOutput().isBlank();
    }

    private static Series series(String[] header, List<AiAuditTrail> rows) {
        List<String> chunks = new ArrayList<>();
        Map<String, String> outputs = new LinkedHashMap<>();
        java.time.LocalDateTime newest = null;
        for (AiAuditTrail row : rows) {
            chunks.add(row.getPrompt().substring(row.getPrompt().indexOf("\n\n") + 2));
            if (hasOutput(row)) outputs.put(row.getPrompt(), row.getRawOutput());
            if (row.getCreatedAt() != null && (newest == null || row.getCreatedAt().isAfter(newest))) newest = row.getCreatedAt();
        }
        return outputs.isEmpty() ? null
            : new Series(header[0], header[1], chunks, outputs, newest == null ? java.time.LocalDateTime.MIN : newest);
    }
}
