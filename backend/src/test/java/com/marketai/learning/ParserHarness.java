package com.marketai.learning;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.marketai.ai.audit.service.AiAuditService;
import com.marketai.ai.llm.LlmCompletion;
import com.marketai.ai.llm.LlmJsonParser;
import com.marketai.ai.llm.LlmService;
import com.marketai.ai.prompt.PromptTemplate;
import com.marketai.ai.review.service.EmailReviewService;
import com.marketai.auth.entity.User;
import com.marketai.document.classify.SenderTrustEvaluator;
import com.marketai.gmail.ledger.FinancialEventLedger;
import com.marketai.gmail.parser.ParsedEmail;
import com.marketai.gmail.service.EmailLLMParserService;
import com.marketai.gmail.service.ParsedEmailImporter;
import com.marketai.market.service.MarketDataService;
import com.marketai.mf.repository.CasBalanceSnapshotRepository;
import com.marketai.mf.service.MfSchemeLinkService;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** The extractor with the model mocked and the reading real, to show what a learned rule changes. */
final class ParserHarness {

    final LlmService llm = mock(LlmService.class);
    final MfSchemeLinkService mf = mock(MfSchemeLinkService.class);
    final EmailReviewService review = mock(EmailReviewService.class);
    final ParsedEmailImporter importer = mock(ParsedEmailImporter.class);
    final EmailLLMParserService parser;
    final User user;
    private int n;

    ParserHarness(Long userId) {
        parser = new EmailLLMParserService(llm, new LlmJsonParser(new ObjectMapper()), mock(AiAuditService.class),
            mock(MarketDataService.class), mf, new SenderTrustEvaluator(), review, importer,
            mock(CasBalanceSnapshotRepository.class), mock(FinancialEventLedger.class));
        ReflectionTestUtils.setField(parser, "minConfidence", 0.85);
        user = new User();
        user.setId(userId);
    }

    ParserHarness with(String field, Object service) {
        ReflectionTestUtils.setField(parser, field, service);
        return this;
    }

    EmailLLMParserService.Result run(String from, String subject, String source, String txnJson) throws Exception {
        when(llm.complete(any(), any(), anyString())).thenReturn(LlmCompletion.builder()
            .text("{\"transactions\":[" + txnJson + "],\"confidence\":0.95}").provider("t").model("m").build());
        return parser.process(user.getId(), user, from, subject, source, "msg-" + (++n), null);
    }

    /** What reached the importer on the most recent run, or null when nothing did. */
    ParsedEmail booked() throws Exception {
        ArgumentCaptor<ParsedEmail> pe = ArgumentCaptor.forClass(ParsedEmail.class);
        try {
            verify(importer, org.mockito.Mockito.atLeastOnce()).importParsedEmail(any(), any(), pe.capture(), any(), any());
        } catch (AssertionError none) {
            return null;
        }
        return pe.getValue();
    }

    PromptTemplate lastPrompt() throws Exception {
        ArgumentCaptor<PromptTemplate> t = ArgumentCaptor.forClass(PromptTemplate.class);
        verify(llm, org.mockito.Mockito.atLeastOnce()).complete(any(), t.capture(), anyString());
        return t.getValue();
    }
}
