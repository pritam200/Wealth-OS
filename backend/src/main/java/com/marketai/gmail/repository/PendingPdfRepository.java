package com.marketai.gmail.repository;

import com.marketai.gmail.entity.PendingPdf;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface PendingPdfRepository extends JpaRepository<PendingPdf, Long> {
    /**
     * Content-identity lookup for attachment deduplication. Scoped to the user so two people
     * receiving the same provider circular never collide, and restricted to rows that actually
     * produced an import — a previously-failed or still-locked copy of the same document should
     * not block a fresh attempt at it.
     */
    java.util.Optional<PendingPdf> findFirstByUserIdAndContentHashAndStatus(
        Long userId, String contentHash, String status);

    List<PendingPdf> findByUserIdAndStatusOrderByCreatedAtDesc(Long userId, String status);
    List<PendingPdf> findByUserIdAndStatusInOrderByCreatedAtDesc(Long userId, List<String> statuses);
    boolean existsByUserIdAndGmailMessageIdAndAttachmentId(Long userId, String gmailMessageId, String attachmentId);
    Optional<PendingPdf> findByUserIdAndGmailMessageIdAndAttachmentId(Long userId, String gmailMessageId, String attachmentId);
    // Gmail's attachmentId is not guaranteed stable across separate messages.get() calls for
    // the same physical attachment, so the attachmentId-keyed lookup above silently fails to
    // catch re-syncs and spawns a fresh PendingPdf row every time. filename is stable per
    // email and is the dedup key that actually works across repeated syncs.
    Optional<PendingPdf> findByUserIdAndGmailMessageIdAndFilename(Long userId, String gmailMessageId, String filename);
    Optional<PendingPdf> findByIdAndUserId(Long id, Long userId);
    // Reuse a known password-format hint across statements from the same institution —
    // once one email from a provider reveals the format, every other statement from that
    // same sender domain gets it for free instead of re-guessing per email.
    Optional<PendingPdf> findFirstByUserIdAndProviderKeyAndPasswordHintIsNotNull(Long userId, String providerKey);
    List<PendingPdf> findByUserIdOrderByCreatedAtDesc(Long userId);

    List<PendingPdf> findByUserIdAndGmailMessageId(Long userId, String gmailMessageId);

    /** Same-sender statements queued around the same time (one mailback request often sends several). */
    List<PendingPdf> findByUserIdAndSenderAndCreatedAtBetween(Long userId, String sender, java.time.LocalDateTime from, java.time.LocalDateTime to);

    // Used by the reconciliation report to count PDFs per status without loading every row.
    long countByUserIdAndStatus(Long userId, String status);

    java.util.List<PendingPdf> findByUserIdAndCounts_TotalsCheck(Long userId, String totalsCheck);

    /** Statement attachments by status. */
    @org.springframework.data.jpa.repository.Query("select p.status, count(p) from PendingPdf p where p.userId = :userId group by p.status")
    java.util.List<Object[]> countByStatus(@org.springframework.data.repository.query.Param("userId") Long userId);

    /** Event totals across every statement: extracted, imported, duplicate, conflict, needs review, failed. */
    @org.springframework.data.jpa.repository.Query("select coalesce(sum(p.counts.extracted), 0), coalesce(sum(p.counts.imported), 0), "
        + "coalesce(sum(p.counts.duplicates), 0), coalesce(sum(p.counts.conflicts), 0), "
        + "coalesce(sum(p.counts.needsReview), 0), coalesce(sum(p.counts.failed), 0) "
        + "from PendingPdf p where p.userId = :userId")
    java.util.List<Object[]> eventTotals(@org.springframework.data.repository.query.Param("userId") Long userId);
}
