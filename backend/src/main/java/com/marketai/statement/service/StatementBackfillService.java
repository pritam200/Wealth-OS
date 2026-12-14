package com.marketai.statement.service;

import com.google.api.services.gmail.Gmail;
import com.google.api.services.gmail.model.Message;
import com.marketai.gmail.entity.GmailToken;
import com.marketai.gmail.entity.PendingPdf;
import com.marketai.gmail.repository.GmailTokenRepository;
import com.marketai.gmail.repository.PendingPdfRepository;
import com.marketai.gmail.service.GmailClientService;
import com.marketai.inbound.InboundItem;
import com.marketai.statement.api.StatementDtos.BackfillResult;
import com.marketai.statement.domain.*;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.time.ZoneId;
import java.util.*;

/**
 * Stores, for statements that arrived before the document store existed, whatever originals the app
 * can still lay hands on. It never invents a record:
 * <ul>
 *   <li>forwarded-mail PDFs still waiting for a password keep their (encrypted) bytes in the inbox
 *       table — those are stored directly;</li>
 *   <li>Gmail attachments were only ever downloaded transiently, so their bytes are gone locally.
 *       When {@code fromGmail} is set, the attachment is fetched from Gmail again; if Gmail no longer
 *       has it (deleted, token revoked) it is counted as unavailable and nothing is recorded;</li>
 *   <li>records with no document behind them (older card statements, CAS rows) get no statement.</li>
 * </ul>
 * Idempotent: an arrival already recorded is recognised by its message/attachment key or by its hash.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class StatementBackfillService {

    /** Gmail round-trips per call: each is a message fetch plus a download. */
    static final int MAX_GMAIL_FETCHES = 60;

    private final StatementRecorder recorder;
    private final StatementLinkService linkService;
    private final PendingPdfRepository pendingPdfs;
    private final GmailTokenRepository tokens;
    private final GmailClientService gmailClient;

    @PersistenceContext
    private EntityManager em;

    public BackfillResult backfill(Long userId, boolean fromGmail) {
        List<String> notes = new ArrayList<>();
        int forwarded = 0, gmailStored = 0, already = 0, unavailable = 0;

        for (InboundItem item : forwardedWithBytes(userId)) {
            byte[] bytes = item.getPdfBytes();
            if (bytes == null || bytes.length == 0) continue;
            StatementRecorder.Request req = new StatementRecorder.Request(userId, bytes, item.getFilename(),
                StatementSourceKind.INTEGRATION, null, item.getFromAddress(), item.getSubject(),
                item.getReceivedAt() == null ? null : item.getReceivedAt().atZone(ZoneId.systemDefault()).toInstant(),
                StatementIntake.forwardedRef(item.getSha256(), item.getReceivedAt()), null, null, null, null);
            var rec = recorder.recordQuietly(req);
            if (rec.isEmpty()) { unavailable++; continue; }
            if (rec.get().newArrival()) forwarded++; else already++;
        }

        List<PendingPdf> pending = pendingPdfs.findByUserIdOrderByCreatedAtDesc(userId);
        if (!pending.isEmpty() && !fromGmail) {
            notes.add(pending.size() + " Gmail statement(s) were read without keeping their file. Run the backfill with “fetch from Gmail” to store the originals Gmail still has.");
        }
        if (fromGmail && !pending.isEmpty()) {
            GmailToken token = tokens.findByUserId(userId).orElse(null);
            Gmail gmail = null;
            if (token == null) notes.add("Gmail is not connected, so the original attachments cannot be fetched.");
            else {
                try { gmail = gmailClient.buildGmailService(token.getAccessToken(), token.getRefreshToken()); }
                catch (Exception e) { notes.add("Could not reach Gmail: " + e.getMessage()); }
            }
            int fetches = 0;
            for (PendingPdf p : pending) {
                if (gmail == null) { unavailable++; continue; }
                if (alreadyRecorded(userId, p.getGmailMessageId(), p.getFilename())) { already++; continue; }
                if (fetches >= MAX_GMAIL_FETCHES) { notes.add("Stopped after " + MAX_GMAIL_FETCHES + " Gmail fetches; run it again for the rest."); break; }
                fetches++;
                try {
                    Message msg = gmailClient.getMessage(gmail, p.getGmailMessageId());
                    String attachmentId = pickAttachment(msg, p);
                    if (attachmentId == null) { unavailable++; continue; }
                    byte[] bytes = gmailClient.downloadAttachment(gmail, p.getGmailMessageId(), attachmentId);
                    Instant received = msg.getInternalDate() == null ? null : Instant.ofEpochMilli(msg.getInternalDate());
                    var rec = recorder.record(StatementRecorder.Request.gmail(userId, bytes, p.getFilename(),
                        p.getGmailMessageId(), p.getSender(), p.getSubject(), received));
                    if (rec.newArrival()) gmailStored++; else already++;
                    if (rec.newStatement() || rec.statement().getProcessingStatus() == ProcessingStatus.RECEIVED
                            || rec.statement().getProcessingStatus() == ProcessingStatus.LOCKED) {
                        recorder.complete(userId, rec.statement().getId(), StatementIntake.outcomeOf(p));
                    }
                } catch (Exception e) {
                    unavailable++;
                    log.info("Backfill: attachment of message {} is no longer available: {}", p.getGmailMessageId(), e.getMessage());
                }
            }
        } else {
            unavailable += pending.size();
        }

        int links = 0;
        try { links = linkService.syncEmailLinks(userId); } catch (RuntimeException e) { notes.add("Linking records failed: " + e.getMessage()); }
        if (unavailable > 0) notes.add(unavailable + " original(s) could not be recovered; no statement was created for them.");
        return new BackfillResult(forwarded, gmailStored, already, unavailable, links, notes);
    }

    @SuppressWarnings("unchecked")
    private List<InboundItem> forwardedWithBytes(Long userId) {
        return em.createQuery("select i from InboundItem i where i.userId = :u and i.pdfBytes is not null order by i.id")
            .setParameter("u", userId).getResultList();
    }

    private boolean alreadyRecorded(Long userId, String messageId, String filename) {
        Long n = (Long) em.createQuery("select count(a) from StatementArrival a where a.userId = :u and a.externalRef = :r")
            .setParameter("u", userId).setParameter("r", messageId + "|" + (filename == null ? "" : filename)).getSingleResult();
        return n > 0;
    }

    /** Gmail may hand out a new attachment id on every fetch, so the stored id is tried and the file name is the fallback. */
    private String pickAttachment(Message msg, PendingPdf p) {
        var refs = gmailClient.findPdfAttachments(msg);
        for (var r : refs) if (r.attachmentId.equals(p.getAttachmentId())) return r.attachmentId;
        for (var r : refs) if (Objects.equals(r.filename, p.getFilename())) return r.attachmentId;
        return refs.size() == 1 && p.getFilename() == null ? refs.get(0).attachmentId : null;
    }
}
