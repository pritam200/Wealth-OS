package com.marketai.document.service;

import com.marketai.document.entity.DocumentSource;
import com.marketai.document.entity.DocumentStatus;
import com.marketai.document.entity.FinancialDocument;
import com.marketai.document.repository.FinancialDocumentRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * Records where each financial document ended up after an ingestion pass, so "what is in flight
 * and where is it stuck" has an answer (see {@code StalledDocumentCheck}).
 *
 * <p>The pipeline reports outcomes, not every intermediate step, so a document is walked along
 * the shortest legal route of the lifecycle to the reported state. The route through VALIDATED to
 * IMPORTED stands for the importer's own checks, which every booked line has passed.
 *
 * <p>Bookkeeping only: a failure here is logged and never fails the sync that called it.
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class DocumentLifecycleRecorder {

    private final FinancialDocumentRepository documents;

    public void record(Long userId, DocumentSource source, String sourceRef, DocumentStatus outcome, String note) {
        if (userId == null || sourceRef == null || outcome == null) return;
        try {
            FinancialDocument doc = documents.findByUserIdAndSourceAndSourceRef(userId, source, sourceRef)
                .orElseGet(() -> FinancialDocument.builder().userId(userId).source(source).sourceRef(sourceRef).build());
            if (advance(doc, outcome, note)) documents.save(doc);
        } catch (RuntimeException e) {
            log.warn("Document lifecycle not recorded for {} {}: {}", source, sourceRef, e.getMessage());
        }
    }

    /** @return false when nothing changed: already there, or no legal route (a terminal document stays put). */
    static boolean advance(FinancialDocument doc, DocumentStatus outcome, String note) {
        DocumentStatus from = doc.getStatus() == null ? DocumentStatus.DISCOVERED : doc.getStatus();
        List<DocumentStatus> path = from.pathTo(outcome);
        if (path == null || path.isEmpty()) return doc.getId() == null;
        for (DocumentStatus step : path) doc.transitionTo(step, step == outcome ? truncate(note) : null);
        return true;
    }

    private static String truncate(String s) {
        return s == null || s.length() <= 900 ? s : s.substring(0, 900);
    }
}
