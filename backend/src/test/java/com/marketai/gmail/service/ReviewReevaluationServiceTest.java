package com.marketai.gmail.service;

import com.marketai.ai.review.entity.EmailReviewItem;
import com.marketai.ai.review.entity.ReviewStatus;
import com.marketai.ai.review.repository.EmailReviewItemRepository;
import com.marketai.ai.review.service.EmailReviewService;
import com.marketai.auth.entity.User;
import com.marketai.document.classify.IssuerDomainRegistry;
import com.marketai.gmail.entity.PendingPdf;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

class ReviewReevaluationServiceTest {

    private EmailReviewItemRepository repo;
    private EmailReviewService reviews;
    private ReviewReevaluationService service;
    private User user;

    @BeforeEach
    void setUp() {
        repo = mock(EmailReviewItemRepository.class);
        reviews = mock(EmailReviewService.class);
        service = new ReviewReevaluationService(repo, reviews, mock(StoredEmailRereader.class));
        user = new User();
        user.setId(3L);
    }

    private EmailReviewItem item(long id, String msg, String subject, String reason, String evidence) {
        return EmailReviewItem.builder().id(id).userId(3L).gmailMessageId(msg).itemIndex(0).sender("x@example.com")
            .subject(subject).reviewReason(reason).evidence(evidence).status(ReviewStatus.PENDING).build();
    }

    private void pending(EmailReviewItem... items) {
        when(repo.findByUserIdAndStatusOrderByCreatedAtDesc(3L, ReviewStatus.PENDING)).thenReturn(List.of(items));
    }

    @Test
    void notATransactionItemsAreClosedAndRecordedWithAReason() {
        EmailReviewItem promo = item(1, "m1", "Only ₹49 for sweets!", "No transaction date could be read for this transaction.", "Only ₹49 for sweets");
        EmailReviewItem job = item(2, "m2", "New SAP Jobs Posted", "The kind of transaction (null) could not be determined.", "");
        pending(promo, job);
        when(reviews.autoIgnore(any(), anyString())).thenReturn(true);

        var result = service.run(user);

        assertThat(result.ignored()).isEqualTo(2);
        verify(reviews).autoIgnore(eq(promo), contains("promotional"));
        verify(reviews).autoIgnore(eq(job), contains("job alert"));
    }

    @Test
    void duplicateSuspectsAndPayloadlessMissingHistoryAreRealDecisionsAndNeverTouched() {
        pending(
            item(1, "m1", "Only ₹49 for sweets!", "This looks like a duplicate of a transaction already recorded.", "x"),
            item(2, "m2", "RE: Formal Escalation", "Cannot sell 25 units of ATHERENERG.NS: only 17 are held.", "x"));

        service.run(user);

        verify(reviews, never()).autoIgnore(any(), anyString());
        verify(reviews, never()).retryBooking(any(), any());
        assertThat(service.pendingRereadIds(3L)).isEmpty();
    }

    @Test
    void anInventedAmountWithNoFiguresInTheLineIsDismissedButARealLineIsKept() {
        EmailReviewItem invented = item(1, "m1", "Alert", "The amount ₹123456.78 does not appear in the line it was read from, so it was not trusted.", "Your statement is ready");
        EmailReviewItem wrongFigure = item(2, "m2", "Alert", "The amount ₹5000 does not appear in the line it was read from, so it was not trusted.", "Debited Rs 4,000.00 on 12-11-2026");
        pending(invented, wrongFigure);
        when(reviews.autoIgnore(any(), anyString())).thenReturn(true);

        service.run(user);

        verify(reviews).autoIgnore(eq(invented), contains("amount"));
        verify(reviews, never()).autoIgnore(eq(wrongFigure), anyString());
    }

    @Test
    void aCardBillPaymentCreditIsClosedOnlyWhenTheLineIsAboutACard() {
        String reason = "A credit card bill payment received on the card — a transfer, not income. (₹100.0)";
        EmailReviewItem card = item(1, "m1", "Statement", reason, "12-11-2026 PAYMENT RECEIVED - THANK YOU Rs 100.00 CR");
        EmailReviewItem client = item(2, "m2", "Statement", reason, "12-11-2026 payment received from ACME Rs 50000.00 CR");
        pending(card, client);
        when(reviews.autoIgnore(any(), anyString())).thenReturn(true);

        service.run(user);

        verify(reviews).autoIgnore(eq(card), contains("credit card bill payment"));
        verify(reviews, never()).autoIgnore(eq(client), anyString());
    }

    @Test
    void failedAutoSavesWithAStoredRecordAreBookedAgain() {
        EmailReviewItem failed = item(1, "m1", "Purchase", "Could not be saved automatically (x) — accept to retry.", "Rs 5000 invested");
        failed.setParsedPayload("{\"type\":\"MF_SIP\"}");
        EmailReviewItem noRecord = item(2, "m2", "Purchase", "The extractor was unavailable — it will be retried on the next sync.", "x");
        pending(failed, noRecord);
        when(reviews.retryBooking(user, failed)).thenReturn(EmailReviewService.RetryResult.BOOKED);

        var result = service.run(user);

        assertThat(result.booked()).isEqualTo(1);
        verify(reviews, never()).retryBooking(user, noRecord);
    }

    @Test
    void anInvestmentLineIsNeverClosedBySubjectWording() {
        EmailReviewItem trade = item(1, "m1", "Notice of AGM and contract note", "The stock symbol, quantity or price could not be confirmed.", "BUY 10 INFY");
        trade.setParsedPayload("{\"type\":\"TRADE_BUY\"}");
        pending(trade);

        service.run(user);

        verify(reviews, never()).autoIgnore(any(), anyString());
    }

    @Test
    void remainingQuestionsAreReadAgainOncePerRun() {
        pending(
            item(1, "m1", "Purchase", "No transaction date could be read for this transaction.", "x"),
            item(2, "m2", "Alert", "The sender could not be verified — the model named another issuer.", "x"));

        assertThat(service.pendingRereadIds(3L)).containsExactly("m1", "m2");
        service.markReread(3L, "m1");
        assertThat(service.pendingRereadIds(3L)).containsExactly("m2");
    }

    @Test
    void aLockedStatementThatFailedOnTheKeyCarriesADistinctCode() throws Exception {
        PendingPdf pdf = PendingPdf.builder().status("PASSWORD_FAILED").resultSummary(PdfLockFailure.KEY_CHANGED_MESSAGE).build();
        com.fasterxml.jackson.databind.JsonNode n = new com.fasterxml.jackson.databind.ObjectMapper().findAndRegisterModules().valueToTree(pdf);
        assertThat(n.get("failureCode").asText()).isEqualTo("ENCRYPTION_KEY_CHANGED");
        pdf.setResultSummary(PdfLockFailure.WRONG_PASSWORD_MESSAGE);
        assertThat(new com.fasterxml.jackson.databind.ObjectMapper().findAndRegisterModules().valueToTree(pdf).get("failureCode").asText()).isEqualTo("WRONG_PASSWORD");
    }

    @Test
    void bankInDomainsAreTrustedIssuers() {
        for (String d : new String[] {"axis.bank.in", "icici.bank.in", "hdfcbank.bank.in", "hdfc.bank.in",
            "alerts.sbi.bank.in", "federal.bank.in", "idfcfirst.bank.in", "somenewbank.bank.in"}) {
            assertThat(IssuerDomainRegistry.issuerFor(d)).as(d).isPresent();
        }
        assertThat(IssuerDomainRegistry.issuerFor("attacker.example")).isEmpty();
        assertThat(IssuerDomainRegistry.issuerFor("fakebank.in")).isEmpty();
    }

    @Test
    void amountsHelper() {
        assertThat(EmailLLMParserService.statesAnyAmount("Your statement is ready")).isFalse();
        assertThat(EmailLLMParserService.statesAnyAmount("Rs 100")).isTrue();
        assertThat(EmailLLMParserService.statesAnyAmount("total 1,200.50")).isTrue();
        assertThat(new BigDecimal("1")).isNotNull();
    }

    private EmailReviewItem held(long id, String reason, java.time.LocalDate date) {
        EmailReviewItem i = item(id, "m" + id, "Contract Note", reason, "x");
        i.setParsedPayload("{}");
        i.setTransactionDate(date);
        return i;
    }

    @Test
    void salesHeldForAPurchaseAreRetriedOldestFirstAndBookedWhenTheUnitsAreThere() {
        EmailReviewItem later = held(2, "Cannot sell 25 units of ATHERENERG.NS: only 17 are held.", java.time.LocalDate.of(2026, 12, 7));
        EmailReviewItem earlier = held(1, "Cannot sell 27 units of BSE: only 22 are held.", java.time.LocalDate.of(2026, 11, 5));
        pending(later, earlier);
        when(reviews.retryBooking(eq(user), any())).thenReturn(EmailReviewService.RetryResult.BOOKED);

        var result = service.retryHeld(user);

        var order = inOrder(reviews);
        order.verify(reviews).retryBooking(user, earlier);
        order.verify(reviews).retryBooking(user, later);
        assertThat(result.booked()).isEqualTo(2);
        verify(reviews, never()).autoIgnore(any(), anyString());
    }

    @Test
    void aSaleStillShortOfUnitsStaysForThePersonAndIsNeverIgnored() {
        EmailReviewItem sale = held(1, "Cannot sell 25 units of ATHERENERG.NS: only 17 are held.", java.time.LocalDate.of(2026, 12, 7));
        pending(sale);
        when(reviews.retryBooking(eq(user), any())).thenReturn(EmailReviewService.RetryResult.STILL_HELD);

        var result = service.retryHeld(user);

        assertThat(result.booked() + result.ignored()).isZero();
        verify(reviews, never()).autoIgnore(any(), anyString());
    }

    @Test
    void anUnpairedOwnAccountCreditIsClosedOnlyAfterAWeek() {
        String reason = "The own-account transfer credit's matching outgoing transfer isn't recorded.";
        EmailReviewItem old = held(1, reason, java.time.LocalDate.now().minusDays(20));
        EmailReviewItem fresh = held(2, reason, java.time.LocalDate.now().minusDays(2));
        pending(old, fresh);
        when(reviews.retryBooking(eq(user), any())).thenReturn(EmailReviewService.RetryResult.STILL_HELD);
        when(reviews.autoIgnore(any(), anyString())).thenReturn(true);

        var result = service.retryHeld(user);

        verify(reviews).autoIgnore(eq(old), contains("own-account"));
        verify(reviews, never()).autoIgnore(eq(fresh), anyString());
        assertThat(result.ignored()).isEqualTo(1);
    }

    @Test
    void aComplaintThreadAndATaxInvoiceFlaggedAsDuplicatesAreClosedButARealDuplicateIsKept() {
        String dup = "This looks like a duplicate of a transaction already recorded.";
        EmailReviewItem dispute = item(1, "m1", "Re: Urgent: Amount Not Credited – UTR 6121", dup, "x");
        EmailReviewItem invoice = item(2, "m2", "GST Tax Invoice for your payment", dup, "x");
        EmailReviewItem real = item(3, "m3", "Rs.500.00 debited from A/c XX1234", dup, "x");
        pending(dispute, invoice, real);
        when(reviews.autoIgnore(any(), anyString())).thenReturn(true);

        service.run(user);

        verify(reviews).autoIgnore(eq(dispute), anyString());
        verify(reviews).autoIgnore(eq(invoice), anyString());
        verify(reviews, never()).autoIgnore(eq(real), anyString());
    }

    private EmailReviewItem aged(EmailReviewItem i, int days) {
        i.setCreatedAt(java.time.LocalDateTime.now().minusDays(days));
        return i;
    }

    @Test
    void aRedemptionOfAFolioNothingIsHeldInIsClosedAsNotYourHolding() {
        EmailReviewItem redeem = item(1, "m1", "SBI Mutual Fund Scheduled Redemption",
            "Redemption of 73.307 units of 'SBI Focused Fund - Direct Plan - Growth' has no matching holding — import the purchase history first.", "x");
        pending(redeem);
        when(reviews.autoIgnore(any(), anyString())).thenReturn(true);

        service.run(user);

        verify(reviews).autoIgnore(eq(redeem), contains("not your holding"));
    }

    @Test
    void aPendingPaymentAndARatelessDepositAreClosedAsInformational() {
        EmailReviewItem bill = item(1, "m1", "BESCOM bill", "The payment of ₹294.0 on 2026-10-26 is still pending — accept it once it has gone through, or reject it if it failed.", "x");
        EmailReviewItem fd = item(2, "m2", "HDFC statement", "A new deposit at HDFC Bank was found but its interest rate could not be read.", "x");
        pending(bill, fd);
        when(reviews.autoIgnore(any(), anyString())).thenReturn(true);

        service.run(user);

        verify(reviews).autoIgnore(eq(bill), contains("still pending"));
        verify(reviews).autoIgnore(eq(fd), contains("without its interest rate"));
    }

    @Test
    void anUnreadableEmailIsRetriedForAWeekAndThenClosedWithAReason() {
        String reason = "The extractor was unavailable for the email, so it was left unprocessed — it will be retried on the next sync.";
        EmailReviewItem fresh = aged(item(1, "m1", "Refund", reason, ""), 2);
        EmailReviewItem old = aged(item(2, "m2", "Refund", reason, ""), 8);
        pending(fresh, old);
        when(reviews.autoIgnore(any(), anyString())).thenReturn(true);

        service.run(user);

        verify(reviews, never()).autoIgnore(eq(fresh), anyString());
        verify(reviews).autoIgnore(eq(old), contains("7 days of retries"));
    }

    @Test
    void anUnverifiedSenderIsClosedOnlyAfterTheEmailHasBeenReadAgainUnderTodaysList() {
        String reason = "Sender could not be verified — Display name claims Axis Bank but the sending domain evil.example is not one of its known domains";
        EmailReviewItem spoof = item(1, "m1", "Alert", reason, "x");
        pending(spoof);
        when(reviews.autoIgnore(any(), anyString())).thenReturn(true);

        service.run(user);
        verify(reviews, never()).autoIgnore(eq(spoof), anyString());

        service.markReread(3L, "m1");
        service.run(user);
        verify(reviews).autoIgnore(eq(spoof), contains("unverified sender, not imported"));
    }

    @Test
    void aStrongDuplicateIsClosedAsADuplicateOfTheRecordItNamesOnceAStatementHadItsChance() {
        String reason = "A ₹590 expense (ICICI) on 2026-11-01 is already recorded from another source (expense #812) — accept only if this is a separate payment.";
        EmailReviewItem young = aged(item(1, "m1", "Rs.590 debited", reason, "x"), 0);
        EmailReviewItem settled = aged(item(2, "m2", "Rs.590 debited", reason, "x"), 3);
        pending(young, settled);
        when(reviews.autoIgnore(any(), anyString())).thenReturn(true);

        service.run(user);

        verify(reviews, never()).autoIgnore(eq(young), anyString());
        verify(reviews).autoIgnore(eq(settled), contains("duplicate of expense #812"));
    }

    @Test
    void anIdenticalTransactionFromAnotherEmailIsClosedAsADuplicateOfIt() {
        EmailReviewItem dup = aged(item(1, "m1", "Rs.250 debited", "An identical transaction (Swiggy ₹250.00, 2026-09-10) was already recorded "
            + "from another email — accept only if this is a separate one.", "x"), 3);
        pending(dup);
        when(reviews.autoIgnore(any(), anyString())).thenReturn(true);

        service.run(user);

        verify(reviews).autoIgnore(eq(dup), contains("duplicate of an identical transaction (Swiggy ₹250.00, 2026-09-10)"));
    }

    @Test
    void aShortSaleIsBookedAgainstAnAssumedOpeningOnlyAfterItHasWaited() {
        String reason = "Cannot sell 27 units of BSE: only 22 are held. A purchase is probably missing from the history.";
        String payload = "{\"type\":\"TRADE_SELL\",\"symbol\":\"BSE\",\"quantity\":27}";
        EmailReviewItem young = aged(item(1, "m1", "Contract note", reason, "x"), 1);
        young.setParsedPayload(payload);
        EmailReviewItem waited = aged(item(2, "m2", "Contract note", reason, "x"), 4);
        waited.setParsedPayload(payload);
        when(reviews.retryBooking(any(), any())).thenReturn(EmailReviewService.RetryResult.STILL_HELD);
        when(reviews.retryBooking(any(), any(), eq(true))).thenReturn(EmailReviewService.RetryResult.BOOKED);
        pending(young, waited);

        var result = service.retryHeld(user);

        verify(reviews, never()).retryBooking(any(), eq(young), eq(true));
        verify(reviews).retryBooking(any(), eq(waited), eq(true));
        assertThat(result.booked()).isEqualTo(1);
    }

    @Test
    void anUntrackedFdPayoutIsBookedAfterTheWaitAsWell() {
        String reason = "FD payout of ₹150000.0 from SBI — no open fixed deposit at that bank matches it. Add the deposit.";
        EmailReviewItem fd = aged(item(1, "m1", "FD closure", reason, "x"), 5);
        fd.setParsedPayload("{\"type\":\"DEPOSIT_CLOSE\",\"bank\":\"SBI\"}");
        when(reviews.retryBooking(any(), any())).thenReturn(EmailReviewService.RetryResult.STILL_HELD);
        when(reviews.retryBooking(any(), any(), eq(true))).thenReturn(EmailReviewService.RetryResult.BOOKED);
        pending(fd);

        service.retryHeld(user);

        verify(reviews).retryBooking(any(), eq(fd), eq(true));
    }
}
