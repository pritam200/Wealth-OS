package com.marketai.statement.service;

import com.marketai.statement.domain.LinkedEntityType;
import com.marketai.statement.domain.ProcessingStatus;
import com.marketai.statement.domain.ReconciliationState;
import com.marketai.statement.domain.StatementType;

import java.time.LocalDate;
import java.util.List;

/** What reading a statement produced, in the shape the statement record keeps. */
public record ProcessingOutcome(ProcessingStatus status, ReconciliationState reconciliation,
                                int extracted, int imported, int duplicates, int failed,
                                String note, List<FailedRow> failedRows, List<LinkRef> links,
                                StatementType type, String institution,
                                LocalDate periodStart, LocalDate periodEnd) {

    public record FailedRow(String rawText, String reason) {}

    public record LinkRef(LinkedEntityType type, Long id) {}

    public ProcessingOutcome {
        failedRows = failedRows == null ? List.of() : List.copyOf(failedRows);
        links = links == null ? List.of() : List.copyOf(links);
    }

    public static ProcessingOutcome failed(String note) {
        return new ProcessingOutcome(ProcessingStatus.FAILED, ReconciliationState.NOT_RECONCILED,
            0, 0, 0, 0, note, List.of(), List.of(), null, null, null, null);
    }

    public static ProcessingOutcome locked(String note) {
        return new ProcessingOutcome(ProcessingStatus.LOCKED, ReconciliationState.NOT_RECONCILED,
            0, 0, 0, 0, note, List.of(), List.of(), null, null, null, null);
    }
}
