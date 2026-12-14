package com.marketai.statement.service;

import com.marketai.dataplatform.service.ExcelCsvConverter;
import com.marketai.statement.domain.StatementFormat;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.encryption.InvalidPasswordException;
import org.apache.pdfbox.text.PDFTextStripper;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Reads stored originals back as text or as a table, without ever altering them. Used to classify a
 * statement when it arrives, to preview spreadsheets, and to feed the existing parsers on reprocess.
 */
@Component
public class DocumentReader {

    static final int HEAD_PAGES = 3;
    public static final int PREVIEW_ROWS = 200;

    /** True when the PDF cannot be opened without a password. */
    public boolean isEncryptedPdf(byte[] bytes) {
        try (PDDocument ignored = Loader.loadPDF(bytes, "")) {
            return false;
        } catch (InvalidPasswordException e) {
            return true;
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }

    /** Text of the first pages (or the first rows of a spreadsheet); null when it cannot be read. */
    public String headText(byte[] bytes, StatementFormat format, String password) {
        try {
            return switch (format) {
                case PDF -> {
                    try (PDDocument doc = Loader.loadPDF(bytes, password == null ? "" : password)) {
                        PDFTextStripper stripper = new PDFTextStripper();
                        stripper.setSortByPosition(true);
                        stripper.setStartPage(1);
                        stripper.setEndPage(Math.min(HEAD_PAGES, Math.max(1, doc.getNumberOfPages())));
                        yield stripper.getText(doc);
                    }
                }
                case CSV -> head(new String(bytes, StandardCharsets.UTF_8));
                case XLS, XLSX -> head(ExcelCsvConverter.toCsv(bytes));
                default -> null;
            };
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    /** Every page's text; throws {@link InvalidPasswordException} when the password is wrong or missing. */
    public String fullPdfText(byte[] bytes, String password) throws IOException {
        try (PDDocument doc = Loader.loadPDF(bytes, password == null ? "" : password)) {
            PDFTextStripper stripper = new PDFTextStripper();
            stripper.setSortByPosition(true);
            return stripper.getText(doc);
        }
    }

    /** The spreadsheet or CSV as CSV text (what the import path takes), or null for any other format. */
    public String asCsv(byte[] bytes, StatementFormat format) {
        return switch (format) {
            case CSV -> new String(bytes, StandardCharsets.UTF_8);
            case XLS, XLSX -> ExcelCsvConverter.toCsv(bytes);
            default -> null;
        };
    }

    /** The first rows of a CSV or Excel statement, for a table preview; empty for other formats. */
    public List<List<String>> previewTable(byte[] bytes, StatementFormat format, int maxRows) {
        String csv;
        try {
            csv = asCsv(bytes, format);
        } catch (RuntimeException e) {
            return List.of();
        }
        return csv == null ? List.of() : parseCsv(csv, maxRows);
    }

    private static String head(String s) { return s.length() > 8000 ? s.substring(0, 8000) : s; }

    /** RFC 4180-style: quoted fields, doubled quotes, separators and newlines inside quotes. */
    static List<List<String>> parseCsv(String csv, int maxRows) {
        List<List<String>> rows = new ArrayList<>();
        List<String> row = new ArrayList<>();
        StringBuilder f = new StringBuilder();
        boolean quoted = false;
        for (int i = 0; i < csv.length() && rows.size() < maxRows; i++) {
            char c = csv.charAt(i);
            if (quoted) {
                if (c == '"') {
                    if (i + 1 < csv.length() && csv.charAt(i + 1) == '"') { f.append('"'); i++; } else quoted = false;
                } else f.append(c);
            } else if (c == '"') quoted = true;
            else if (c == ',') { row.add(f.toString()); f.setLength(0); }
            else if (c == '\n' || c == '\r') {
                if (c == '\r' && i + 1 < csv.length() && csv.charAt(i + 1) == '\n') i++;
                row.add(f.toString()); f.setLength(0);
                if (!row.stream().allMatch(String::isBlank)) rows.add(row);
                row = new ArrayList<>();
            } else f.append(c);
        }
        if ((f.length() > 0 || !row.isEmpty()) && rows.size() < maxRows) {
            row.add(f.toString());
            if (!row.stream().allMatch(String::isBlank)) rows.add(row);
        }
        return rows;
    }
}
