package com.marketai.learning;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.marketai.ai.review.dto.ReviewDecisionRequest;
import com.marketai.ai.review.entity.EmailReviewItem;
import com.marketai.auth.entity.User;
import com.marketai.auth.repository.UserRepository;
import com.marketai.gmail.parser.ParsedEmail;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/** A spelling the importer could not place is placed once by a person, then never asked about again. */
@SpringBootTest
@ActiveProfiles("test")
@Transactional
class InstrumentAliasLearningTest {

    static final String BANK_SPELLING = "HDFC Flexi Cap Fund DP Growth";
    static final String AMFI_NAME = "HDFC Flexi Cap Fund - Direct Plan - Growth";
    static final String FROM = "noreply@hdfcfund.com";

    @Autowired private UserRepository users;
    @Autowired private InstrumentAliasService aliases;
    @Autowired private ReviewLearningService learning;

    private User user;

    @BeforeEach
    void fixture() {
        user = users.save(User.builder().email("alias-" + System.nanoTime() + "@test.local").password("h").name("T").build());
    }

    private static String purchase(String scheme) {
        return "{\"instrument_type\":\"MF\",\"transaction_type\":\"PURCHASE\",\"scheme_name\":\"" + scheme
            + "\",\"folio_number\":\"XXXX6883\",\"transaction_date\":\"2026-01-15\",\"amount_inr\":5000,\"nav\":100.50,"
            + "\"units\":49.75,\"evidence\":\"Amount Rs 5000 invested in " + scheme + "\"}";
    }

    private static String source(String scheme) {
        return "Dear investor, Amount Rs 5000 invested in " + scheme + " on 15-Jan-2026.";
    }

    /** The queue item a person confirmed: booked as the AMFI name, read from the spelling the bank used. */
    private EmailReviewItem confirmedItem() throws Exception {
        ParsedEmail booked = ParsedEmail.builder().type(ParsedEmail.Type.MF_SIP).fundName(AMFI_NAME).folio("XXXX6883")
            .isin("INF179K01UT0").amount(new BigDecimal("5000")).tradeDate(LocalDate.of(2026, 1, 15)).build();
        return EmailReviewItem.builder().id(501L).userId(user.getId()).sender(FROM).subject("Purchase confirmation")
            .proposedType("MF_SIP").reviewReason("Already recorded")
            .parsedPayload(new ObjectMapper().findAndRegisterModules().writeValueAsString(booked))
            .extractedFields(purchase(BANK_SPELLING)).build();
    }

    private static ReviewDecisionRequest accept() {
        ReviewDecisionRequest r = new ReviewDecisionRequest();
        r.setDecision("ACCEPT");
        return r;
    }

    @Test
    @DisplayName("a spelling no one could place is read as the fund a person confirmed it to be, on the next email")
    void aliasLearnedThenApplied() throws Exception {
        ParserHarness h = new ParserHarness(user.getId()).with("aliasService", aliases);

        var first = h.run(FROM, "Purchase confirmation", source(BANK_SPELLING), purchase(BANK_SPELLING));
        assertThat(h.booked()).as("nothing to match the spelling against: held for review").isNull();
        assertThat(first.getQueuedForReview()).isEqualTo(1);

        learning.afterDecision(user.getId(), confirmedItem(), "ACCEPT", accept(), null);
        assertThat(aliases.lookup(user.getId(), InstrumentAlias.Kind.SCHEME, BANK_SPELLING, "XXXX6883")).isPresent();

        Mockito.clearInvocations(h.importer, h.review);
        var second = h.run(FROM, "Purchase confirmation", source(BANK_SPELLING), purchase(BANK_SPELLING));
        ParsedEmail pe = h.booked();
        assertThat(second.getQueuedForReview()).isZero();
        assertThat(pe).isNotNull();
        assertThat(pe.getFundName()).isEqualTo(AMFI_NAME);
        assertThat(pe.getIsin()).isEqualTo("INF179K01UT0");
        verify(h.review, never()).enqueue(any(), any(), anyInt(), any(), any(), any());
    }

    @Test
    @DisplayName("an alias is per user and per folio, and an ISIN the document states wins over it")
    void aliasIsScoped() throws Exception {
        learning.afterDecision(user.getId(), confirmedItem(), "ACCEPT", accept(), null);

        assertThat(aliases.lookup(user.getId() + 1, InstrumentAlias.Kind.SCHEME, BANK_SPELLING, "XXXX6883"))
            .as("another user's answer is not mine").isEmpty();
        assertThat(aliases.lookup(user.getId(), InstrumentAlias.Kind.SCHEME, BANK_SPELLING, "XXXX9999"))
            .as("a different folio is a different question").isEmpty();
        assertThat(aliases.lookup(user.getId(), InstrumentAlias.Kind.SCHEME, "hdfc  flexi cap fund, dp growth", "6883"))
            .as("case, spacing and punctuation do not matter").isPresent();

        ParserHarness h = new ParserHarness(user.getId()).with("aliasService", aliases);
        String statesOtherIsin = purchase(BANK_SPELLING).replace("\"units\":49.75,", "\"units\":49.75,\"isin\":\"INF000000000\",");
        h.run(FROM, "Purchase confirmation", source(BANK_SPELLING), statesOtherIsin);
        assertThat(h.booked()).as("the document names another fund than the alias does").isNull();
    }

    @Test
    @DisplayName("a revoked alias stops applying, and teaching it again brings it back")
    void revokeAndRelearn() throws Exception {
        learning.afterDecision(user.getId(), confirmedItem(), "ACCEPT", accept(), null);
        Long id = aliases.list(user.getId()).get(0).getId();

        assertThat(aliases.setStatus(user.getId(), id, LearningStatus.REVOKED)).isTrue();
        assertThat(aliases.lookup(user.getId(), InstrumentAlias.Kind.SCHEME, BANK_SPELLING, "XXXX6883")).isEmpty();
        assertThat(aliases.setStatus(user.getId() + 1, id, LearningStatus.ACTIVE)).as("not someone else's to restore").isFalse();

        learning.afterDecision(user.getId(), confirmedItem(), "ACCEPT", accept(), null);
        assertThat(aliases.lookup(user.getId(), InstrumentAlias.Kind.SCHEME, BANK_SPELLING, "XXXX6883")).isPresent();
        assertThat(aliases.list(user.getId())).hasSize(1);
        assertThat(aliases.list(user.getId()).get(0).getSourceReviewItemId()).isEqualTo(501L);
    }

    @Test
    @DisplayName("a different answer for the same spelling replaces the old one; the same answer is counted")
    void answerChangesOrConfirms() {
        aliases.learn(user.getId(), InstrumentAlias.Kind.SCHEME, BANK_SPELLING, null, "118955", "INF179K01UT0", AMFI_NAME, 1L);
        assertThat(aliases.learn(user.getId(), InstrumentAlias.Kind.SCHEME, BANK_SPELLING, null, "118955", "INF179K01UT0", AMFI_NAME, 2L)).isFalse();
        assertThat(aliases.lookup(user.getId(), InstrumentAlias.Kind.SCHEME, BANK_SPELLING, null).orElseThrow().getConfirmCount()).isEqualTo(2);

        assertThat(aliases.learn(user.getId(), InstrumentAlias.Kind.SCHEME, BANK_SPELLING, null, "999", "INF000000001", "Other Fund", 3L)).isTrue();
        var a = aliases.lookup(user.getId(), InstrumentAlias.Kind.SCHEME, BANK_SPELLING, null).orElseThrow();
        assertThat(a.getResolvedName()).isEqualTo("Other Fund");
        assertThat(a.getConfirmCount()).isEqualTo(1);
    }

    @Test
    @DisplayName("a company name written differently on a contract note resolves to the symbol a person confirmed")
    void equityAlias() throws Exception {
        ParsedEmail trade = ParsedEmail.builder().type(ParsedEmail.Type.TRADE_BUY).symbol("ATHERENERG").isin("INE866I01010")
            .quantity(2).price(new BigDecimal("650")).amount(new BigDecimal("1300"))
            .tradeDate(LocalDate.of(2026, 10, 13)).build();
        String fields = "{\"instrument_type\":\"EQUITY\",\"transaction_type\":\"BUY\",\"symbol\":\"ATHER ENERGY LIMITED\"}";
        EmailReviewItem item = EmailReviewItem.builder().id(77L).userId(user.getId()).sender("info@mstock.com")
            .subject("Contract Note").proposedType("STOCK_BUY").reviewReason("The stock symbol could not be confirmed")
            .parsedPayload(new ObjectMapper().findAndRegisterModules().writeValueAsString(trade)).extractedFields(fields).build();

        learning.afterDecision(user.getId(), item, "ACCEPT", accept(), null);

        var alias = aliases.lookup(user.getId(), InstrumentAlias.Kind.EQUITY, "Ather Energy Limited", null);
        assertThat(alias).isPresent();
        assertThat(alias.get().getResolvedCode()).isEqualTo("ATHERENERG");
        assertThat(aliases.lookup(user.getId(), InstrumentAlias.Kind.SCHEME, "Ather Energy Limited", null)).isEmpty();
    }

    @Test
    @DisplayName("an answer the remembered-decisions rule took by itself teaches nothing")
    void ruleDecisionsDoNotTeach() throws Exception {
        ReviewDecisionRequest byRule = accept();
        byRule.setNote("Decided like the earlier accept of the same kind from this sender.");
        learning.afterDecision(user.getId(), confirmedItem(), "ACCEPT", byRule, null);
        assertThat(aliases.list(user.getId())).isEmpty();
    }
}
