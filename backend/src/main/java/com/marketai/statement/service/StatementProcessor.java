package com.marketai.statement.service;

import com.marketai.auth.entity.User;
import com.marketai.auth.repository.UserRepository;
import com.marketai.cas.CasImportService;
import com.marketai.cas.CasParser;
import com.marketai.cas.DematCasParser;
import com.marketai.dataplatform.domain.AssetClass;
import com.marketai.dataplatform.domain.SourceType;
import com.marketai.dataplatform.service.CsvImportService;
import com.marketai.gmail.service.EmailLLMParserService;
import com.marketai.statement.domain.*;
import com.marketai.statement.repo.StatementArrivalRepository;
import com.marketai.statement.repo.StatementRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.pdfbox.pdmodel.encryption.InvalidPasswordException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.time.ZoneId;
import java.util.*;

/**
 * Reads a stored original with the parsers the app already has — the CAS parser for registrar and
 * depository statements, the CSV importer for spreadsheets, the email reader for bank, card and
 * broker documents that arrived by Gmail — and records what came of it.
 *
 * <p>Reprocessing is idempotent because it adds nothing of its own: every parser hands its rows to
 * the same deduplicating import (event fingerprints, content hashes, ingestion idempotency keys), so
 * a row already booked is counted as "already recorded", never booked again.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class StatementProcessor {

    static final int MIN_TEXT_CHARS = 40;

    private final StatementStore store;
    private final StatementRepository statements;
    private final StatementArrivalRepository arrivals;
    private final StatementRecorder recorder;
    private final StatementIntake intake;
    private final DocumentReader reader;
    private final PdfPasswordSource passwords;
    private final CasImportService casImport;
    private final CsvImportService csvImport;
    private final UserRepository users;

    /** The model-and-rules reader; absent only in slim test contexts. */
    @Autowired(required = false)
    private EmailLLMParserService emailReader;

    /** Result of one run, as the API returns it. */
    public record Result(Long statementId, ProcessingStatus status, ReconciliationState reconciliation,
                         int extracted, int imported, int duplicates, int failed, String message) {}

    /**
     * Reads the statement now. {@code typedPassword} is tried first for a locked PDF and is never stored.
     * The statement must belong to {@code userId}.
     */
    public Result process(Long userId, Long statementId, String typedPassword, String institutionOverride) {
        Statement st = statements.findByIdAndUserId(statementId, userId)
            .orElseThrow(() -> new ResponseStatusException(org.springframework.http.HttpStatus.NOT_FOUND, "Statement not found"));
        ProcessingOutcome outcome;
        try {
            recorder.markProcessing(userId, statementId);
            outcome = read(userId, st, typedPassword, institutionOverride);
        } catch (RuntimeException e) {
            log.warn("Statement {} could not be processed: {}", statementId, e.toString());
            outcome = ProcessingOutcome.failed("Processing failed: " + e.getMessage());
        }
        recorder.complete(userId, statementId, outcome);
        Statement after = statements.findByIdAndUserId(statementId, userId).orElse(st);
        after.setReprocessCount(after.getReprocessCount() + 1);
        statements.save(after);
        return new Result(statementId, outcome.status(), outcome.reconciliation(), outcome.extracted(), outcome.imported(),
            outcome.duplicates(), Math.max(outcome.failed(), outcome.failedRows().size()), outcome.note());
    }

    private ProcessingOutcome read(Long userId, Statement st, String typedPassword, String institutionOverride) {
        var stored = store.read(userId, st.getFileId()).orElse(null);
        if (stored == null) return ProcessingOutcome.failed("The stored original could not be found.");
        byte[] bytes = stored.bytes();
        List<StatementArrival> history = arrivals.findByStatementIdAndUserIdOrderByImportedAtAscIdAsc(st.getId(), userId);
        StatementArrival first = history.isEmpty() ? null : history.get(0);
        StatementArrival gmail = history.stream().filter(a -> a.getGmailMessageId() != null).findFirst().orElse(null);
        String institution = institutionOverride != null && !institutionOverride.isBlank() ? institutionOverride.trim()
            : st.getInstitution();

        return switch (st.getFileFormat()) {
            case PDF -> readPdf(userId, st, bytes, first, gmail, typedPassword, institution);
            case CSV, XLS, XLSX -> readSpreadsheet(userId, st, bytes, institution);
            default -> ProcessingOutcome.failed("This file type is stored but cannot be read automatically.");
        };
    }

    // ------------------------------------------------------------------ PDF

    private ProcessingOutcome readPdf(Long userId, Statement st, byte[] bytes, StatementArrival first, StatementArrival gmail,
                                      String typedPassword, String institution) {
        String text = null;
        try {
            if (reader.isEncryptedPdf(bytes)) {
                List<String> tries = new ArrayList<>();
                if (typedPassword != null && !typedPassword.isBlank()) tries.add(typedPassword.trim());
                tries.addAll(passwords.candidates(userId, st, first != null ? first.getSender() : null));
                for (String pw : tries) {
                    try {
                        text = reader.fullPdfText(bytes, pw);
                        break;
                    } catch (InvalidPasswordException wrong) { /* next candidate */ }
                }
                if (text == null) {
                    return ProcessingOutcome.locked(typedPassword != null && !typedPassword.isBlank()
                        ? "That password did not open the PDF, and neither did the ones the app can work out. The original is kept as received."
                        : "Password-protected PDF — no saved or derived password opened it. Enter its password to read it.");
                }
            } else {
                text = reader.fullPdfText(bytes, null);
            }
        } catch (IOException e) {
            return ProcessingOutcome.failed("The file could not be read as a PDF.");
        }
        if (text.strip().length() < MIN_TEXT_CHARS) {
            return ProcessingOutcome.failed("No text layer — this looks like a scanned image. The original is kept; add its transactions by hand.");
        }

        StatementClassifier.Meta meta = StatementClassifier.classify(StatementClassifier.Hints.of(
            first != null ? first.getOriginalFilename() : st.getOriginalFilename(),
            first != null ? first.getSubject() : null, first != null ? first.getSender() : null, text));

        boolean casLike = DematCasParser.looksLikeDemat(text) || !CasParser.parse(text).schemes.isEmpty();
        if (casLike) return readCas(userId, st, text, institution, meta);

        if (gmail != null && emailReader != null) return readViaEmailReader(userId, st, text, first, gmail, meta);

        return new ProcessingOutcome(ProcessingStatus.RECEIVED, ReconciliationState.NOT_RECONCILED, 0, 0, 0, 0,
            "Stored and classified" + (meta.type() != StatementType.OTHER ? " as " + meta.type().label().toLowerCase(Locale.ROOT) : "")
                + ". Transactions are not read from an uploaded " + (meta.type() == StatementType.OTHER ? "document" : "PDF of this kind")
                + " — only from statements delivered by Gmail sync, consolidated statements (CAS) and CSV/Excel files.",
            List.of(), List.of(), meta.type(), meta.institution(), meta.periodStart(), meta.periodEnd());
    }

    private ProcessingOutcome readCas(Long userId, Statement st, String text, String institution, StatementClassifier.Meta meta) {
        com.marketai.dataplatform.service.IngestionPipeline.Result[] touched = new com.marketai.dataplatform.service.IngestionPipeline.Result[1];
        String label = institution != null ? institution : meta.institution() != null ? meta.institution() : "CAS";
        Optional<CasImportService.Summary> summary = casImport.importEmailedText(userId, text, label, r -> touched[0] = r);
        if (summary.isEmpty()) {
            return ProcessingOutcome.failed("This looks like a consolidated statement, but no holdings or transactions could be read from it.");
        }
        List<String> unparsed = DematCasParser.looksLikeDemat(text) ? DematCasParser.parse(text).unparsed : CasParser.parse(text).unparsed;
        return intake.casOutcome(userId, summary.get(),
            touched[0] == null ? Set.of() : touched[0].touchedEntryIds, unparsed,
            touched[0] == null ? List.of() : touched[0].errors);
    }

    private ProcessingOutcome readViaEmailReader(Long userId, Statement st, String text, StatementArrival first,
                                                 StatementArrival gmail, StatementClassifier.Meta meta) {
        User user = users.findById(userId).orElse(null);
        String filename = first != null ? first.getOriginalFilename() : st.getOriginalFilename();
        String sender = gmail.getSender();
        int base = EmailLLMParserService.attachmentItemIndexBase(filename);
        EmailLLMParserService.Result res = emailReader.process(userId, user, sender, gmail.getSubject(), text,
            gmail.getGmailMessageId(), null, base,
            new EmailLLMParserService.SourceDoc("stmt-" + st.getId(), filename, null,
                com.marketai.common.ledger.Provenance.PDF_LLM,
                () -> gmail.getReceivedAt() == null ? null : gmail.getReceivedAt().atZone(ZoneId.of("Asia/Kolkata")).toLocalDate()));
        intake.linkEmailRecords(userId, gmail.getGmailMessageId());
        ProcessingOutcome o = intake.llmOutcome(userId, res, gmail.getGmailMessageId(), base);
        return new ProcessingOutcome(o.status(), o.reconciliation(), o.extracted(), o.imported(), o.duplicates(), o.failed(),
            o.note(), o.failedRows(), o.links(), meta.type() != StatementType.OTHER ? meta.type() : null, null,
            meta.periodStart(), meta.periodEnd());
    }

    // ------------------------------------------------------------------ spreadsheets

    private ProcessingOutcome readSpreadsheet(Long userId, Statement st, byte[] bytes, String institution) {
        if (institution == null || institution.isBlank()) {
            return new ProcessingOutcome(ProcessingStatus.RECEIVED, ReconciliationState.NOT_RECONCILED, 0, 0, 0, 0,
                "Stored. Say which institution this file is from and reprocess it to import its rows.",
                List.of(), List.of(), null, null, null, null);
        }
        String csv;
        try {
            csv = reader.asCsv(bytes, st.getFileFormat());
        } catch (ResponseStatusException e) {
            return ProcessingOutcome.failed(e.getReason());
        }
        com.marketai.dataplatform.service.IngestionPipeline.Result[] touched = new com.marketai.dataplatform.service.IngestionPipeline.Result[1];
        try {
            CsvImportService.Summary s = csvImport.importCsv(userId, csv, new CsvImportService.Options(
                institution, null, SourceType.STATEMENT, assetClassFor(st.getStatementType()), "file-import", false), r -> touched[0] = r);
            return intake.csvOutcome(userId, s, touched[0] == null ? Set.of() : touched[0].touchedEntryIds,
                st.getStatementType() == StatementType.OTHER ? null : st.getStatementType());
        } catch (ResponseStatusException e) {
            return ProcessingOutcome.failed(e.getReason());
        }
    }

    static AssetClass assetClassFor(StatementType t) {
        return switch (t) {
            case MF_CAS -> AssetClass.MUTUAL_FUND;
            case BROKER, DEMAT -> AssetClass.STOCK;
            case LOAN -> AssetClass.LOAN;
            case FD -> AssetClass.FD;
            case BANK, CREDIT_CARD -> AssetClass.CASH;
            default -> AssetClass.OTHER;
        };
    }
}
