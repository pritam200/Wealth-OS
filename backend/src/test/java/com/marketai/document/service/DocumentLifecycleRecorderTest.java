package com.marketai.document.service;

import com.marketai.document.entity.DocumentSource;
import com.marketai.document.entity.DocumentStatus;
import com.marketai.document.entity.FinancialDocument;
import com.marketai.document.repository.FinancialDocumentRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class DocumentLifecycleRecorderTest {

    private final FinancialDocumentRepository repo = mock(FinancialDocumentRepository.class);
    private final DocumentLifecycleRecorder recorder = new DocumentLifecycleRecorder(repo);

    private FinancialDocument saved() {
        ArgumentCaptor<FinancialDocument> c = ArgumentCaptor.forClass(FinancialDocument.class);
        verify(repo).save(c.capture());
        return c.getValue();
    }

    @Test
    @DisplayName("Nothing reaches IMPORTED without passing VALIDATED: the shortest legal route is walked")
    void importWalksThroughValidated() {
        assertThat(DocumentStatus.DISCOVERED.pathTo(DocumentStatus.IMPORTED))
            .containsExactly(DocumentStatus.PROCESSING, DocumentStatus.PARSED, DocumentStatus.VALIDATED, DocumentStatus.IMPORTED);
        assertThat(DocumentStatus.IMPORTED.pathTo(DocumentStatus.FAILED)).isNull();
        assertThat(DocumentStatus.REQUIRES_REVIEW.pathTo(DocumentStatus.REQUIRES_REVIEW)).isEmpty();
    }

    @Test
    @DisplayName("A new Gmail message that imports is saved as IMPORTED under its message id")
    void newDocumentImported() {
        when(repo.findByUserIdAndSourceAndSourceRef(1L, DocumentSource.GMAIL, "m1")).thenReturn(Optional.empty());
        recorder.record(1L, DocumentSource.GMAIL, "m1", DocumentStatus.IMPORTED, null);
        FinancialDocument d = saved();
        assertThat(d.getStatus()).isEqualTo(DocumentStatus.IMPORTED);
        assertThat(d.getSourceRef()).isEqualTo("m1");
        assertThat(d.getUserId()).isEqualTo(1L);
    }

    @Test
    @DisplayName("A failed document that later imports restarts from DISCOVERED and counts the attempt")
    void retryAfterFailure() {
        FinancialDocument failed = FinancialDocument.builder().id(5L).userId(1L).source(DocumentSource.GMAIL)
            .sourceRef("m2").status(DocumentStatus.FAILED).build();
        when(repo.findByUserIdAndSourceAndSourceRef(1L, DocumentSource.GMAIL, "m2")).thenReturn(Optional.of(failed));
        recorder.record(1L, DocumentSource.GMAIL, "m2", DocumentStatus.IMPORTED, null);
        FinancialDocument d = saved();
        assertThat(d.getStatus()).isEqualTo(DocumentStatus.IMPORTED);
        assertThat(d.getAttempts()).isEqualTo(1);
        assertThat(d.getLastError()).isNull();
    }

    @Test
    @DisplayName("A failure keeps its reason; an imported document is never demoted; an unchanged one is not rewritten")
    void failureReasonAndTerminalStates() {
        when(repo.findByUserIdAndSourceAndSourceRef(1L, DocumentSource.GMAIL, "m3")).thenReturn(Optional.empty());
        recorder.record(1L, DocumentSource.GMAIL, "m3", DocumentStatus.FAILED, "Sync error: timeout");
        assertThat(saved().getLastError()).isEqualTo("Sync error: timeout");

        FinancialDocument imported = FinancialDocument.builder().id(6L).userId(1L).source(DocumentSource.GMAIL)
            .sourceRef("m4").status(DocumentStatus.IMPORTED).build();
        FinancialDocument review = FinancialDocument.builder().id(7L).userId(1L).source(DocumentSource.GMAIL)
            .sourceRef("m5").status(DocumentStatus.REQUIRES_REVIEW).build();
        when(repo.findByUserIdAndSourceAndSourceRef(1L, DocumentSource.GMAIL, "m4")).thenReturn(Optional.of(imported));
        when(repo.findByUserIdAndSourceAndSourceRef(1L, DocumentSource.GMAIL, "m5")).thenReturn(Optional.of(review));
        recorder.record(1L, DocumentSource.GMAIL, "m4", DocumentStatus.FAILED, "later error");
        recorder.record(1L, DocumentSource.GMAIL, "m5", DocumentStatus.REQUIRES_REVIEW, "still queued");
        assertThat(imported.getStatus()).isEqualTo(DocumentStatus.IMPORTED);
        verify(repo, times(1)).save(any());
    }

    @Test
    @DisplayName("Bookkeeping never breaks the sync: a repository failure is swallowed")
    void repositoryFailureIsSwallowed() {
        when(repo.findByUserIdAndSourceAndSourceRef(any(), any(), any())).thenThrow(new IllegalStateException("db down"));
        assertThatCode(() -> recorder.record(1L, DocumentSource.GMAIL, "m6", DocumentStatus.IMPORTED, null))
            .doesNotThrowAnyException();
        verify(repo, never()).save(any());
        assertThat(List.of()).isEmpty();
    }
}
