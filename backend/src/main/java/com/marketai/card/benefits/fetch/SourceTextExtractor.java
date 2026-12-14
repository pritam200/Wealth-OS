package com.marketai.card.benefits.fetch;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

/** Readable text out of an HTML page or a PDF. */
@Component
public class SourceTextExtractor {

    public String html(byte[] body, String contentType) {
        Charset cs = StandardCharsets.UTF_8;
        if (contentType != null) {
            int i = contentType.toLowerCase(Locale.ROOT).indexOf("charset=");
            if (i >= 0) {
                try { cs = Charset.forName(contentType.substring(i + 8).replace("\"", "").split("[;\\s]")[0]); }
                catch (Exception ignored) { /* keep UTF-8 */ }
            }
        }
        Document doc = Jsoup.parse(new String(body, cs));
        doc.select("script, style, noscript, svg, iframe, template, nav, footer, header, form, button, select").remove();
        doc.select("br").after("\\n");
        doc.select("p, div, li, tr, h1, h2, h3, h4, h5, h6, section, article, table, ul, ol, dt, dd, caption").append("\\n");
        doc.select("td, th").append(" | ");
        return tidy(doc.wholeText().replace("\\n", "\n"));
    }

    /** @throws IOException for an unreadable or password-protected PDF */
    public String pdf(byte[] body) throws IOException {
        try (PDDocument pd = Loader.loadPDF(body)) {
            if (pd.isEncrypted()) throw new IOException("PDF is encrypted");
            PDFTextStripper s = new PDFTextStripper();
            s.setSortByPosition(true);
            return tidy(s.getText(pd));
        }
    }

    static String tidy(String raw) {
        StringBuilder out = new StringBuilder();
        String prev = null;
        for (String line : raw.replace('\u00a0', ' ').split("\\R")) {
            String l = line.replaceAll("[ \\t]+", " ").trim();
            if (l.isEmpty() || l.equals("|")) continue;
            if (l.equals(prev)) continue;
            out.append(l).append('\n');
            prev = l;
        }
        return out.toString().trim();
    }
}
