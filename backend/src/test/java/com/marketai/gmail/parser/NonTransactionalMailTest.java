package com.marketai.gmail.parser;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;

class NonTransactionalMailTest {

    @ParameterizedTest
    @ValueSource(strings = {
        "Only ₹49 for sweets!",
        "Only Rs 99 for your festive craving",
        "Flat 50% off on your next Instamart order",
        "New SAP Jobs Posted",
        "5 new jobs for you in Bengaluru",
        "New sign-in to your OpenAI account",
        "Your verification code",
        "Your order has been delivered",
        "Sharing of Financial Results for Q2 FY27",
        "Notice of 45th Annual General Meeting",
        "RE: Formal Escalation",
        "Dispute Regarding Membership Fee",
        "FW: Complaint regarding charges",
        "Re: Urgent: Amount Not Credited – UTR 6121",
    })
    void plainlyNotATransactionIsRecognised(String subject) {
        assertThat(NonTransactionalMail.reasonFor("someone@example.com", subject, null))
            .as(subject).isPresent();
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "Rs.13000.00 is debited from your account",
        "UPI txn alert",
        "Contract note for trade date 20-10-2026",
        "Confirmation of PURCHASE request received",
        "Dividend credited to your account",
        "Credit card statement for Oct 2026",
        "Allotment of shares: offer for sale",
        "INR 100.00 was debited from your A/c no. XX3054",
    })
    void realTransactionMailIsNotMatched(String subject) {
        assertThat(NonTransactionalMail.reasonFor("alerts@hdfcbank.net", subject, "Rs 100.00 debited")).as(subject).isEmpty();
    }

    @Test
    void aDeliveryNoticeThatStatesAnAmountIsNotDropped() {
        assertThat(NonTransactionalMail.reasonFor("orders@shop.example", "Your order has been delivered",
            "Order total Rs 1,299.00 paid via UPI")).isEmpty();
    }

    @Test
    void aPromotionFromABankIsStillRead() {
        assertThat(NonTransactionalMail.reasonFor("alerts@hdfcbank.net", "Only ₹49 for sweets!", null)).isEmpty();
    }

    @Test
    void aPromotionThatStatesAPaymentIsNotDropped() {
        assertThat(NonTransactionalMail.reasonFor("x@shop.example", "Flat 50% off — thank you",
            "Your payment of Rs 500 was successful")).isEmpty();
    }

    @Test
    void aDepositoryStatementOfHoldingsIsNotATransaction() {
        assertThat(NonTransactionalMail.reasonFor("noreply@upstox.com", "Quarterly Demat Account Statement for Sep 2026", null))
            .hasValueSatisfying(r -> assertThat(r).contains("statement of holdings"));
    }

    @Test
    void invoiceSubjectsAreRecognisedButPaymentAlertsAreNot() {
        assertThat(NonTransactionalMail.isInvoiceSubject("GST Tax Invoice for your payment")).isTrue();
        assertThat(NonTransactionalMail.isInvoiceSubject("Rs.500.00 debited from A/c XX1234")).isFalse();
        assertThat(NonTransactionalMail.isInvoiceSubject(null)).isFalse();
    }

    @Test
    void onlyAReplyOrForwardedDisputeIsADisputeThread() {
        assertThat(NonTransactionalMail.isDisputeThreadSubject("Re: Urgent: Amount Not Credited – UTR 6121")).isTrue();
        assertThat(NonTransactionalMail.isDisputeThreadSubject("Rs.500.00 debited from A/c XX1234")).isFalse();
    }

    @Test
    void paymentlessTicketCancellationAndTravelNoticesAreNonTransactional() {
        // IRCTC cancellation notice with no refund amount stated
        assertThat(NonTransactionalMail.reasonFor("ticketadmin@irctc.co.in", "Cancel Ticket",
            "PNR 4123456789 has been cancelled. Seat status: CAN.")).isPresent();
        // IRCTC cancellation with an actual refund amount is NOT dropped
        assertThat(NonTransactionalMail.reasonFor("ticketadmin@irctc.co.in", "Cancel Ticket",
            "PNR 4123456789 cancelled. Refund amount Rs. 640.00 will be credited.")).isEmpty();

        // Goibibo hotel check-in voucher without payment wording
        assertThat(NonTransactionalMail.reasonFor("noreply@goibibo.com",
            "Hotel Booking Voucher – The Little Heaven",
            "Check-in: 12 Nov 2026, Check-out: 14 Nov 2026. Present this voucher at reception.")).isPresent();
        // Hotel voucher that explicitly states a payment is NOT dropped
        assertThat(NonTransactionalMail.reasonFor("noreply@goibibo.com",
            "Hotel Booking Voucher – The Little Heaven",
            "Amount paid Rs. 4,500.00 via UPI Ref 123456.")).isEmpty();

        // Google hotel price-change alert (contains quoted ₹ price, no payment)
        assertThat(NonTransactionalMail.reasonFor("travel-noreply@google.com",
            "Price change alert: Prices for Hotel Alpha dropped",
            "Prices for your tracked hotel dropped from ₹5,200 to ₹4,100 per night.")).isPresent();
    }
}
