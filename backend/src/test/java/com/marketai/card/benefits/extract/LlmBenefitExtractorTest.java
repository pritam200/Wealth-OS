package com.marketai.card.benefits.extract;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.marketai.ai.llm.LlmCompletion;
import com.marketai.ai.llm.LlmErrorCategory;
import com.marketai.ai.llm.LlmJsonParser;
import com.marketai.ai.llm.LlmService;
import com.marketai.ai.llm.LlmTask;
import com.marketai.ai.llm.LlmUnavailableException;
import com.marketai.card.benefits.CardBenefitsProperties;
import com.marketai.card.benefits.domain.DocumentKind;
import com.marketai.card.benefits.domain.VerificationStatus;
import com.marketai.card.benefits.product.CardProduct;
import com.marketai.card.benefits.product.CardProductRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@DisplayName("LLM benefit extractor (fake model)")
class LlmBenefitExtractorTest {

    private LlmService llm;
    private CardBenefitsProperties props;
    private LlmBenefitExtractor extractor;
    private CardProduct legend;
    private List<SourceDocument> docs;

    @BeforeEach
    void setUp() throws IOException {
        llm = mock(LlmService.class);
        props = new CardBenefitsProperties();
        extractor = new LlmBenefitExtractor(llm, new LlmJsonParser(new ObjectMapper()), props);
        legend = CardProductRegistry.byKey("INDUSIND_LEGEND").orElseThrow();
        String page = new String(Files.readAllBytes(Path.of("src/test/resources/fixtures/card-benefits/legend-page.html")))
            .replaceAll("<[^>]+>", " ");
        docs = List.of(new SourceDocument(1L, "https://www.indusind.bank.in/in/en/personal/cards/credit-card/legend-credit-card.html",
            "Legend page", DocumentKind.PRODUCT_PAGE, page));
    }

    private static LlmCompletion answer(String text) {
        return LlmCompletion.builder().text(text).provider("fake").model("fake-1").build();
    }

    private static String fixture() throws IOException {
        return Files.readString(Path.of("src/test/resources/fixtures/card-benefits/legend-extraction.json"));
    }

    @Test
    void validAnswerBecomesCheckedBenefits() throws IOException {
        when(llm.complete(eq(LlmTask.DOCUMENT_EXTRACTION), any(), any())).thenReturn(answer(fixture()));

        ExtractionResult r = extractor.extract(legend, docs);

        assertThat(r.ok()).isTrue();
        assertThat(r.complete()).isTrue();
        assertThat(r.benefits()).hasSize(3);
        assertThat(r.benefits()).extracting(ExtractedBenefit::verificationStatus)
            .containsExactly(VerificationStatus.VERIFIED, VerificationStatus.VERIFIED, VerificationStatus.UNVERIFIED);
    }

    @Test
    void markdownFencedJsonIsAccepted() throws IOException {
        when(llm.complete(any(), any(), any())).thenReturn(answer("```json\n" + fixture() + "\n```"));
        assertThat(extractor.extract(legend, docs).ok()).isTrue();
    }

    @Test
    void proseInsteadOfJsonFailsTheExtraction() {
        when(llm.complete(any(), any(), any())).thenReturn(answer("Sure! The Legend card has lounge access."));
        ExtractionResult r = extractor.extract(legend, docs);
        assertThat(r.ok()).isFalse();
        assertThat(r.error()).contains("did not return JSON");
        assertThat(r.benefits()).isEmpty();
    }

    @Test
    void truncatedJsonFailsTheExtraction() {
        when(llm.complete(any(), any(), any())).thenReturn(answer("{\"benefits\": [{\"benefit_name\": \"Lounge\""));
        assertThat(extractor.extract(legend, docs).ok()).isFalse();
    }

    @Test
    void anEmptyBenefitListIsAFailureNotAnEmptyProduct() {
        when(llm.complete(any(), any(), any())).thenReturn(answer("{\"benefits\": []}"));
        ExtractionResult r = extractor.extract(legend, docs);
        assertThat(r.ok()).isFalse();
        assertThat(r.error()).contains("no benefits");
    }

    @Test
    void anUnavailableModelFailsTheExtraction() {
        when(llm.complete(any(), any(), any())).thenThrow(new LlmUnavailableException(LlmErrorCategory.NOT_CONFIGURED, "no model"));
        ExtractionResult r = extractor.extract(legend, docs);
        assertThat(r.ok()).isFalse();
        assertThat(r.error()).contains("model unavailable");
    }

    @Test
    void promptCarriesTheVariantAndDocumentAuthorityAndUrl() throws IOException {
        when(llm.complete(any(), any(), any())).thenReturn(answer(fixture()));
        List<SourceDocument> two = List.of(docs.getFirst(),
            new SourceDocument(2L, "https://www.indusind.bank.in/mitc.pdf", "MITC", DocumentKind.MITC, "Annual fee is Rs. 9,999 plus GST for Legend."));

        extractor.extract(legend, two);

        ArgumentCaptor<String> user = ArgumentCaptor.forClass(String.class);
        verify(llm).complete(eq(LlmTask.DOCUMENT_EXTRACTION), any(), user.capture());
        assertThat(user.getValue()).contains("Variant: Legend", "AUTHORITY 1 | MITC", "AUTHORITY 3 | PRODUCT_PAGE",
            "URL: https://www.indusind.bank.in/mitc.pdf");
        assertThat(user.getValue().indexOf("AUTHORITY 1")).isLessThan(user.getValue().indexOf("AUTHORITY 3"));
    }

    @Test
    void longDocumentsAreSplitAcrossCallsAndMerged() throws IOException {
        props.getLlm().setChunkChars(2500);
        String big = "Lorem card text. ".repeat(500);
        when(llm.complete(any(), any(), any())).thenReturn(answer(fixture()));

        ExtractionResult r = extractor.extract(legend, List.of(new SourceDocument(1L, "https://www.indusind.bank.in/a.html", "A",
            DocumentKind.PRODUCT_PAGE, big + docs.getFirst().text())));

        verify(llm, org.mockito.Mockito.atLeast(2)).complete(any(), any(), any());
        assertThat(r.ok()).isTrue();
        assertThat(r.benefits()).as("same benefit from several chunks is merged").extracting(ExtractedBenefit::benefitName).doesNotHaveDuplicates();
    }

    @Test
    void textBeyondTheChunkCapIsReportedAsIncompleteCoverage() throws IOException {
        props.getLlm().setChunkChars(2500);
        props.getLlm().setMaxChunksPerProduct(2);
        when(llm.complete(any(), any(), any())).thenReturn(answer(fixture()));

        ExtractionResult r = extractor.extract(legend, List.of(new SourceDocument(1L, "https://www.indusind.bank.in/a.html", "A",
            DocumentKind.PRODUCT_PAGE, "Lorem card text. ".repeat(2000))));

        verify(llm, times(2)).complete(any(), any(), any());
        assertThat(r.ok()).isTrue();
        assertThat(r.complete()).isFalse();
    }

    @Test
    void noDocumentsMeansNoCall() {
        assertThat(extractor.extract(legend, List.of()).ok()).isFalse();
        verify(llm, org.mockito.Mockito.never()).complete(any(), any(), any());
    }
}
