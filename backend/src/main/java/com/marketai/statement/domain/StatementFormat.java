package com.marketai.statement.domain;

import java.util.Locale;

public enum StatementFormat {
    PDF("application/pdf"),
    CSV("text/csv"),
    XLS("application/vnd.ms-excel"),
    XLSX("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"),
    OTHER("application/octet-stream");

    private final String contentType;

    StatementFormat(String contentType) { this.contentType = contentType; }

    public String contentType() { return contentType; }

    /** The format a file name suggests; the bytes are checked separately when it matters. */
    public static StatementFormat fromFilename(String filename) {
        if (filename == null) return OTHER;
        String n = filename.toLowerCase(Locale.ROOT).trim();
        if (n.endsWith(".pdf")) return PDF;
        if (n.endsWith(".csv") || n.endsWith(".txt")) return CSV;
        if (n.endsWith(".xlsx")) return XLSX;
        if (n.endsWith(".xls")) return XLS;
        return OTHER;
    }

    /** Magic-number sniffing, used when the file name is missing or lies. */
    public static StatementFormat sniff(byte[] bytes, StatementFormat fallback) {
        if (bytes == null || bytes.length < 4) return fallback;
        if (bytes[0] == '%' && bytes[1] == 'P' && bytes[2] == 'D' && bytes[3] == 'F') return PDF;
        if (bytes[0] == 'P' && bytes[1] == 'K' && bytes[2] == 3 && bytes[3] == 4) return XLSX;
        if ((bytes[0] & 0xFF) == 0xD0 && (bytes[1] & 0xFF) == 0xCF && (bytes[2] & 0xFF) == 0x11 && (bytes[3] & 0xFF) == 0xE0) return XLS;
        return fallback;
    }
}
