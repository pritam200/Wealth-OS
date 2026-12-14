package com.marketai.statement.api;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/** Wire shapes of the statements API. */
public final class StatementDtos {

    private StatementDtos() {}

    public record StatementSummary(
        Long id, String type, String typeLabel, String institution, String accountMask,
        LocalDate periodStart, LocalDate periodEnd, LocalDate statementDate, Instant importedAt,
        String originalFilename, String format, String source,
        String processingStatus, String reconciliationStatus, String processingNote,
        int extractedCount, int importedCount, int duplicateCount, int failedCount,
        boolean passwordProtected, long sizeBytes, int arrivalCount,
        boolean exactDuplicate, boolean probableDuplicate, Long probableDuplicateOfId,
        Instant lastProcessedAt) {}

    public record ArrivalDto(Long id, String source, String gmailMessageId, String originalFilename,
                             String sender, String subject, Instant receivedAt, Instant importedAt) {}

    public record DuplicateRef(Long id, String relation, String institution, String accountMask,
                               LocalDate periodStart, LocalDate periodEnd, String originalFilename, Instant importedAt) {}

    public record StatementDetail(StatementSummary statement, String sha256, List<ArrivalDto> arrivals,
                                  List<DuplicateRef> duplicates, int linkedCount, Map<String, Integer> linkedByType) {}

    public record LinkedTransaction(String entityType, Long entityId, LocalDate date, String description,
                                    BigDecimal amount, String direction) {}

    public record TransactionsPage(long total, List<LinkedTransaction> items) {}

    public record FailedRowDto(int rowIndex, String rawText, String reason) {}

    public record TablePreview(String kind, List<List<String>> rows, boolean truncated) {}

    public record PageResponse<T>(List<T> items, int page, int size, long total, int totalPages) {}

    public record ReprocessRequest(String password, String institution) {}

    public record ReprocessResult(Long statementId, String processingStatus, String reconciliationStatus,
                                  int extracted, int imported, int duplicates, int failed, String message) {}

    public record UploadResult(StatementDetail statement, boolean newStatement, boolean exactDuplicate,
                               String message, ReprocessResult processing) {}

    public record BackfillResult(int storedFromForwardedMail, int storedFromGmail, int alreadyStored,
                                 int originalsUnavailable, int linksAdded, List<String> notes) {}

    public record Institutions(List<String> institutions) {}
}
