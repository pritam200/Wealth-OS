package com.marketai.gmail.service;

import com.marketai.document.entity.DocumentStatus;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class GmailSyncDocumentOutcomeTest {

    @Test
    void anImportedLineMakesTheDocumentImportedEvenWithOthersQueued() {
        assertThat(GmailSyncService.importedOutcome(2, 1, 3)).isEqualTo(DocumentStatus.IMPORTED);
    }

    @Test
    void queuedLinesWithNothingBookedAwaitReview() {
        assertThat(GmailSyncService.importedOutcome(0, 4, 1)).isEqualTo(DocumentStatus.REQUIRES_REVIEW);
    }

    @Test
    void everyLineAlreadyRecordedIsADuplicate() {
        assertThat(GmailSyncService.importedOutcome(0, 3, 0)).isEqualTo(DocumentStatus.DUPLICATE);
    }

    @Test
    void nothingBookedDuplicatedOrQueuedIsNotALedgerOutcome() {
        assertThat(GmailSyncService.importedOutcome(0, 0, 0)).isNull();
    }
}
