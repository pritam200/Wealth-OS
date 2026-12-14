package com.marketai.card.benefits.fetch;

import com.marketai.card.benefits.CardBenefitsProperties;
import com.marketai.card.benefits.domain.CardBenefitSource;
import com.marketai.card.benefits.domain.DocumentKind;
import com.marketai.card.benefits.domain.SourceFormat;
import com.marketai.card.benefits.domain.SourceOutcome;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("Source fetcher")
class SourceFetcherTest {

    private static final String PAGE = "https://www.indusind.bank.in/in/en/personal/cards/credit-card/legend-credit-card.html";
    private static final String PDF = "https://www.indusind.bank.in/content/dam/indusind-corporate/credit-cards/MITC_Premium.pdf";

    private FakeTransport transport;
    private final List<Long> sleeps = new ArrayList<>();
    private SourceFetcher fetcher;
    private final CardBenefitsProperties props = new CardBenefitsProperties();

    @BeforeEach
    void setUp() {
        props.getFetch().setMinPdfChars(100);
        transport = new FakeTransport();
        FetchPolicy policy = new FetchPolicy(List.of("indusind.bank.in"), h -> new InetAddress[] {InetAddress.getByName("203.0.113.10")});
        fetcher = new SourceFetcher(policy, transport, new SourceTextExtractor(), props, sleeps::add);
    }

    private static CardBenefitSource source(String url, SourceFormat format) {
        return CardBenefitSource.builder().id(1L).issuer("INDUSIND").documentKind(DocumentKind.PRODUCT_PAGE)
            .url(url).sourceType(format).allowedDomain("indusind.bank.in").urlVerified(true).build();
    }

    private static byte[] fixture(String name) throws IOException {
        return Files.readAllBytes(Path.of("src/test/resources/fixtures/card-benefits", name));
    }

    static byte[] pdfWith(String... lines) throws IOException {
        try (PDDocument doc = new PDDocument(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            PDPage page = new PDPage();
            doc.addPage(page);
            try (PDPageContentStream cs = new PDPageContentStream(doc, page)) {
                cs.beginText();
                cs.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 10);
                cs.setLeading(14);
                cs.newLineAtOffset(40, 740);
                for (String l : lines) { cs.showText(l); cs.newLine(); }
                cs.endText();
            }
            doc.save(out);
            return out.toByteArray();
        }
    }

    @Test
    void readsReadableTextFromHtmlAndDropsScriptsNavAndFooter() throws IOException {
        transport.ok(PAGE, "text/html; charset=utf-8", fixture("legend-page.html"));

        FetchResult r = fetcher.fetch(source(PAGE, SourceFormat.HTML));

        assertThat(r.outcome()).isEqualTo(SourceOutcome.FETCHED);
        assertThat(r.text())
            .contains("complimentary domestic airport lounge access, 2 visits per quarter")
            .contains("Annual fee | Rs. 9,999 plus GST, waived on annual spends of Rs. 10,00,000")
            .doesNotContain("should-not-appear-in-text", "Navigation link", "Header text", "Footer text");
        assertThat(r.contentHash()).hasSize(64);
    }

    @Test
    void readsTextFromAPdf() throws IOException {
        String line = "The Most Important Terms and Conditions: annual membership fee is Rs. 9,999 plus GST for the card.";
        transport.ok(PDF, "application/pdf", pdfWith(line, line.replace("9,999", "5,000"), "Lounge visits are limited to two per quarter.",
            "Reward points expire three years after the month in which they were earned."));

        FetchResult r = fetcher.fetch(source(PDF, SourceFormat.PDF));

        assertThat(r.outcome()).isEqualTo(SourceOutcome.FETCHED);
        assertThat(r.text()).contains("annual membership fee is Rs. 9,999 plus GST");
    }

    @Test
    void aScriptRenderedPageIsUnusableNotAnError() throws IOException {
        transport.ok(PAGE, "text/html", fixture("js-shell.html"));

        FetchResult r = fetcher.fetch(source(PAGE, SourceFormat.HTML));

        assertThat(r.outcome()).isEqualTo(SourceOutcome.UNUSABLE);
        assertThat(r.message()).contains("JavaScript");
        assertThat(r.text()).isNull();
    }

    @Test
    void aScannedPdfWithNoTextIsUnusable() throws IOException {
        transport.ok(PDF, "application/pdf", pdfWith("x"));
        assertThat(fetcher.fetch(source(PDF, SourceFormat.PDF)).outcome()).isEqualTo(SourceOutcome.UNUSABLE);
    }

    @Test
    void garbageThatClaimsToBeAPdfIsUnusable() {
        transport.ok(PDF, "application/pdf", "%PDF-1.7 not really".getBytes(StandardCharsets.UTF_8));
        assertThat(fetcher.fetch(source(PDF, SourceFormat.PDF)).outcome()).isEqualTo(SourceOutcome.UNUSABLE);
    }

    @Test
    void sendsValidatorsAndTreats304AsUnchanged() throws IOException {
        CardBenefitSource s = source(PAGE, SourceFormat.HTML);
        s.setContentHash("abc");
        s.setEtag("\"v1\"");
        s.setLastModifiedHeader("Wed, 01 Jan 2025 00:00:00 GMT");
        transport.on(PAGE, 304, Map.of(), new byte[0]);

        FetchResult r = fetcher.fetch(s);

        assertThat(r.outcome()).isEqualTo(SourceOutcome.UNCHANGED);
        assertThat(transport.requestHeaders.getFirst())
            .containsEntry("If-None-Match", "\"v1\"")
            .containsEntry("If-Modified-Since", "Wed, 01 Jan 2025 00:00:00 GMT");
    }

    @Test
    void identicalTextIsUnchangedEvenWhenTheServerGivesNoValidators() throws IOException {
        transport.ok(PAGE, "text/html", fixture("legend-page.html"));
        CardBenefitSource s = source(PAGE, SourceFormat.HTML);
        FetchResult first = fetcher.fetch(s);
        s.setContentHash(first.contentHash());

        FetchResult second = fetcher.fetch(s);

        assertThat(second.outcome()).isEqualTo(SourceOutcome.UNCHANGED);
        assertThat(second.text()).isNull();
        assertThat(fetcher.fetch(s, true).outcome()).as("ignoring validators reads it again").isEqualTo(SourceOutcome.FETCHED);
    }

    @Test
    void followsARedirectOnTheSameDomain() throws IOException {
        String moved = "https://www.indusind.bank.in/new/legend.html";
        transport.redirect(PAGE, moved).ok(moved, "text/html", fixture("legend-page.html"));

        FetchResult r = fetcher.fetch(source(PAGE, SourceFormat.HTML));

        assertThat(r.outcome()).isEqualTo(SourceOutcome.FETCHED);
        assertThat(r.finalUrl()).isEqualTo(moved);
    }

    @Test
    void refusesARedirectOffTheAllowedDomain() {
        transport.redirect(PAGE, "https://evil.example.com/steal");

        FetchResult r = fetcher.fetch(source(PAGE, SourceFormat.HTML));

        assertThat(r.outcome()).isEqualTo(SourceOutcome.BLOCKED);
        assertThat(r.message()).contains("redirect refused");
        assertThat(transport.requested).extracting(URI::getHost).doesNotContain("evil.example.com");
    }

    @Test
    void refusesARedirectToHttpOrToAnInternalAddress() {
        transport.redirect(PAGE, "http://www.indusind.bank.in/downgrade");
        assertThat(fetcher.fetch(source(PAGE, SourceFormat.HTML)).outcome()).isEqualTo(SourceOutcome.BLOCKED);

        transport.redirect(PAGE, "https://169.254.169.254/latest/meta-data/");
        assertThat(fetcher.fetch(source(PAGE, SourceFormat.HTML)).outcome()).isEqualTo(SourceOutcome.BLOCKED);
    }

    @Test
    void stopsARedirectLoop() {
        transport.redirect(PAGE, PAGE);
        FetchResult r = fetcher.fetch(source(PAGE, SourceFormat.HTML));
        assertThat(r.outcome()).isEqualTo(SourceOutcome.BLOCKED);
        assertThat(r.message()).contains("too many redirects");
    }

    @Test
    void refusesASourceWhoseUrlIsOffTheAllowlistWithoutRequestingIt() {
        CardBenefitSource s = source("https://evil.example.com/x.html", SourceFormat.HTML);
        FetchResult r = fetcher.fetch(s);
        assertThat(r.outcome()).isEqualTo(SourceOutcome.BLOCKED);
        assertThat(transport.requested).isEmpty();
    }

    @Test
    void anOversizedBodyIsBlocked() {
        props.getFetch().setMaxBytes(1000);
        transport.ok(PAGE, "text/html", new byte[5000]);
        FetchResult r = fetcher.fetch(source(PAGE, SourceFormat.HTML));
        assertThat(r.outcome()).isEqualTo(SourceOutcome.BLOCKED);
        assertThat(r.message()).contains("larger than");
    }

    @Test
    void httpErrorsAndNetworkFailuresAreFailedResultsNotExceptions() {
        assertThat(fetcher.fetch(source(PAGE, SourceFormat.HTML))).satisfies(r -> {
            assertThat(r.outcome()).isEqualTo(SourceOutcome.FAILED);
            assertThat(r.httpStatus()).isEqualTo(404);
        });
        transport.fail(PAGE, new IOException("connection reset"));
        assertThat(fetcher.fetch(source(PAGE, SourceFormat.HTML)).message()).contains("connection reset");
    }

    @Test
    void waitsBetweenRequestsToTheSameHost() throws IOException {
        transport.ok(PAGE, "text/html", fixture("legend-page.html")).ok(PDF, "application/pdf", pdfWith("x"));

        fetcher.fetch(source(PAGE, SourceFormat.HTML));
        assertThat(sleeps).isEmpty();
        fetcher.fetch(source(PDF, SourceFormat.PDF));

        assertThat(sleeps).hasSize(1);
        assertThat(sleeps.getFirst()).isBetween(1L, props.getFetch().getMinIntervalMillis());
    }

    @Test
    void anUnverifiedSourceIsRefusedBeforeAnyLookupOrRequest() throws Exception {
        List<String> lookups = new ArrayList<>();
        FetchPolicy policy = new FetchPolicy(List.of("indusind.bank.in"), h -> { lookups.add(h); return new InetAddress[] {InetAddress.getByName("203.0.113.10")}; });
        SourceFetcher strict = new SourceFetcher(policy, transport, new SourceTextExtractor(), props, sleeps::add);
        transport.ok(PAGE, "text/html", fixture("legend-page.html"));
        CardBenefitSource guessed = source(PAGE, SourceFormat.HTML);
        guessed.setUrlVerified(false);

        FetchResult r = strict.fetch(guessed, true);

        assertThat(r.outcome()).isEqualTo(SourceOutcome.BLOCKED);
        assertThat(r.message()).isEqualTo("skipped: unverified URL");
        assertThat(transport.requested).as("no request").isEmpty();
        assertThat(lookups).as("no DNS lookup").isEmpty();
        assertThat(sleeps).isEmpty();
    }
}
