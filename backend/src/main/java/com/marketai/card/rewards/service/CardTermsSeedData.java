package com.marketai.card.rewards.service;

import com.marketai.card.rewards.domain.*;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import static com.marketai.card.rewards.domain.RewardDataStatus.*;

/**
 * Action-triggered perks and friction charges read from issuer documents on {@link #READ_ON}. Only
 * what those documents state is here: a figure they leave out (MoneyBack+'s forex markup, the cash
 * value of a spa or buffet voucher) is left null and shown as not stated.
 */
final class CardTermsSeedData {

    static final LocalDate READ_ON = LocalDate.of(2026, 12, 24);
    private static final int REV = RewardSeedData.REVISION;

    static final String HDFC_MITC = "https://www.hdfc.bank.in/content/dam/hdfcbankpws/in/en/personal-banking/discover-products/cards/credit-cards/personal-mitc/mitc-in-english.pdf";
    static final String HDFC_RG_PAGE = "https://www.hdfc.bank.in/credit-cards/regalia-gold-credit-card";
    static final String HDFC_RG_BOARDING_EDGE = "https://www.hdfc.bank.in/content/dam/hdfcbankpws/in/en/personal-banking/discover-products/cards/credit-cards/regalia-gold-credit-card/pdfs/regalia-gold-travel-edge-tnc.pdf";
    static final String HDFC_RG_MILESTONE_TNC = "https://www.hdfc.bank.in/content/dam/hdfcbankpws/in/en/personal-banking/discover-products/cards/credit-cards/regalia-gold-credit-card/terms-and-conditions.pdf";
    static final String HDFC_RG_REDEMPTION = "https://www.hdfc.bank.in/content/dam/hdfcbankpws/in/en/personal-banking/discover-products/cards/credit-cards/regalia-gold-credit-card/reward-points-redemption-through-smartbuy.pdf";

    private static final LocalDate HDFC_MAY_2026 = LocalDate.of(2026, 5, 15);

    private CardTermsSeedData() {}

    /**
     * A dated change to a card's terms, or a conflict between its documents, as found on {@link #READ_ON}.
     *
     * @param kind ISSUER_CHANGE or SOURCE_CONFLICT
     */
    record IssuerChange(String programKey, LocalDate effective, String kind, String title, String detail,
                        RewardDataStatus status, String sourceUrl) {}

    static List<IssuerChange> issuerChanges() {
        String rg = "HDFC_REGALIA_GOLD";
        return List.of(
            new IssuerChange(rg, LocalDate.of(2026, 7, 1), "ISSUER_CHANGE", "Domestic lounge access now spend-based",
                "3 domestic lounge visits per calendar quarter need ₹60,000 of spend in the previous quarter.",
                VERIFIED, HDFC_RG_BOARDING_EDGE),
            new IssuerChange(rg, HDFC_MAY_2026, "ISSUER_CHANGE", "DCC markup 1.75%",
                "Rupee transactions at foreign merchants carry a 1.75% markup + GST. News reports (ET, HT, April 2026) "
                    + "put the earlier rate at 1%.", VERIFIED, HDFC_MITC),
            new IssuerChange(rg, HDFC_MAY_2026, "ISSUER_CHANGE", "Earn rate and Boarding Edge",
                "Earn stated as 5 reward points per ₹200, 5X at listed partner brands, capped at 50,000 points a "
                    + "statement cycle; Boarding Edge travel services start the same day.", VERIFIED, HDFC_RG_PAGE),
            new IssuerChange(rg, LocalDate.of(2025, 11, 1), "ISSUER_CHANGE", "Statement credit ₹0.15 a point",
                "Redeeming points against the card bill is worth ₹0.15 a point; a secondary report puts the earlier rate at ₹0.20.", VERIFIED, HDFC_RG_REDEMPTION),
            new IssuerChange(rg, READ_ON, "SOURCE_CONFLICT", "₹5 lakh flight voucher not in the terms",
                "The product page lists a ₹5,000 flight voucher at ₹5,00,000 as well as at ₹7,50,000; the milestone terms "
                    + "list only the ₹7,50,000 one. Shown, not counted, until HDFC's terms confirm it.",
                PARTIAL, HDFC_RG_MILESTONE_TNC),
            new IssuerChange(rg, READ_ON, "SOURCE_CONFLICT", "Statement credit rate stated twice",
                "One block of the product page still says up to ₹0.20 a point; the redemption PDF and the MITC say "
                    + "₹0.15. ₹0.15 is used.", VERIFIED, HDFC_RG_REDEMPTION));
    }

    static List<ActionPerk> perks() {
        List<ActionPerk> out = new ArrayList<>();
        String rg = "HDFC_REGALIA_GOLD";
        out.add(perk(rg, "boarding_edge", "Boarding Edge",
            "Upload the flight boarding pass on SmartBuy: Regalia Gold Benefits → Boarding Edge → Add Boarding Pass. "
                + "E-tickets, itineraries and booking confirmations are not accepted.")
            .windowDaysBefore(3).windowDaysAfter(6).quota(2).quotaWindow(WindowKind.CALENDAR_QUARTER)
            .choices("Spa at a participating wellness centre; buffet at a participating hotel or restaurant; "
                + "room upgrade at a participating hotel; Uber airport ride")
            .valuePerUseInr(null)
            .valueNote("Only the Uber ride has a stated value (a ₹750 code for one ride to or from an airport). "
                + "Spa, buffet and upgrade values are not stated, so none is counted.")
            .eligibleLocations("The destination city on the boarding pass, at participating properties (largely ITC and "
                + "Welcomhotel for buffets and upgrades); Uber rides in participating Indian cities.")
            .exclusions("Primary cardholder only. One active voucher at a time. Room upgrade needs a confirmed base-category "
                + "booking and covers one night. A ₹2 non-refundable card-validation charge applies when booking.")
            .triggerCategories("Travel").primaryOnly(true).effectiveFrom(HDFC_MAY_2026)
            .verificationStatus(VERIFIED).sourceUrl(HDFC_RG_BOARDING_EDGE)
            .notes("Any 2 services per calendar quarter. Booking the flight through SmartBuy is not required. "
                + "The boarding pass name must match the SmartBuy account name (secondary report; not in the PDF).")
            .build());
        out.add(perk(rg, "global_value_program", "Global Value Program",
            "Enrol in the Global Value Program on SmartBuy before travelling; it is opt-in and costs ₹199 + GST a year, "
                + "auto-renewing.")
            .quota(null).choices(null)
            .valuePerUseInr(null)
            .valueNote("1% cashback on international transactions, up to ₹1,000 per statement cycle; 500 bonus points on "
                + "the first international transaction (first year only); a ₹2,000 travel voucher on ₹1,50,000 of "
                + "international spend within a year of enrolling.")
            .triggerCategories("Travel").primaryOnly(false)
            .verificationStatus(PARTIAL).sourceUrl(HDFC_RG_PAGE)
            .notes("Benefits and fee are on the product page; the fee is also in the MITC (item u). The programme's own "
                + "terms page (offers.smartbuy.hdfc.bank.in) was not read, so what counts as an international transaction "
                + "is not confirmed. Worth it only above ₹19,900 + GST a year of foreign-currency spend on this card.")
            .build());
        out.add(perk(rg, "priority_pass", "Priority Pass for international lounges",
            "Apply for the Priority Pass card by calling HDFC PhoneBanking (1800 1600 or 1800 2600); lounges outside India "
                + "need the pass, not the credit card.")
            .quota(6).quotaWindow(WindowKind.CARD_YEAR)
            .choices("Lounges outside India in the Priority Pass network")
            .valueNote("No rupee value is stated. Visits beyond 6, guests, and any visit inside India on Priority Pass cost "
                + "$27 + taxes each.")
            .exclusions("Lounges inside India must be entered with the credit card (spend-gated), not Priority Pass.")
            .triggerCategories("Travel").primaryOnly(false)
            .verificationStatus(PARTIAL).sourceUrl(HDFC_RG_BOARDING_EDGE)
            .notes("6 visits a year outside India with no spend condition (Boarding Edge PDF and product page). The "
                + "documents say 'per calendar year' on one page and 'per year' on another, so the year is taken as the "
                + "card year until confirmed; hence PARTIAL.")
            .build());
        return out;
    }

    static List<FrictionCharge> charges() {
        List<FrictionCharge> out = new ArrayList<>();
        String rg = "HDFC_REGALIA_GOLD";
        out.add(charge(rg, "forex_markup", "Foreign currency markup", ChargeKind.FOREX_MARKUP).rate("2").gst(true)
            .status(VERIFIED).src(HDFC_RG_PAGE)
            .notes("Product page: '2% on all your foreign currency spends'. The MITC fee table groups several cards in one "
                + "cell, so the page is the source.").build());
        out.add(charge(rg, "priority_pass_domestic", "Priority Pass visit inside India, or a guest", ChargeKind.LOUNGE_VISIT)
            .usd("27").gst(true).status(VERIFIED).src(HDFC_MITC)
            .notes("MITC item m: every lounge visit inside India on Priority Pass, visits outside India beyond the free quota, "
                + "and every guest cost $27 (in rupees) + taxes per person per visit.").build());
        out.add(charge(rg, "global_value_program_fee", "Global Value Program fee (if enrolled)", ChargeKind.PROGRAM_FEE)
            .min("199").gst(true).status(VERIFIED).src(HDFC_MITC)
            .notes("MITC item u: ₹199 + GST a year, auto-renewed while enrolled.").build());
        out.add(charge(rg, "catalogue_redemption_fee", "Catalogue redemption fee", ChargeKind.REDEMPTION_FEE)
            .min("99").gst(true).status(VERIFIED).src(HDFC_MITC)
            .notes("MITC item f: ₹99 + GST per catalogue redemption.").build());

        for (String p : List.of(rg, "HDFC_MONEYBACK_PLUS")) {
            out.add(charge(p, "dcc_markup", "Dynamic currency conversion markup", ChargeKind.DCC_MARKUP).rate("1.75").gst(true)
                .from(HDFC_MAY_2026).status(VERIFIED).src(HDFC_MITC)
                .notes("MITC item p: 1.75% from 15 May 2026 on transactions in rupees at an international location, or with a "
                    + "merchant in India registered overseas. Choose the local currency at the terminal to avoid it.").build());
            out.add(charge(p, "cash_advance", "Cash advance fee", ChargeKind.CASH_ADVANCE).rate("2.5").min("500").gst(true)
                .status(VERIFIED).src(HDFC_MITC)
                .notes("MITC item ii: 2.5% or ₹500, whichever is higher, plus finance charges from the day of withdrawal.").build());
            out.add(charge(p, "rent_fee", "Rent payments", ChargeKind.CATEGORY_FEE).category("Rent").rate("1").cap("4999")
                .gst(true).status(VERIFIED).src(HDFC_MITC)
                .notes("MITC item k: 1% on rental transactions, capped at ₹4,999 per transaction.").build());
            out.add(charge(p, "fuel_fee", "Fuel transactions above ₹15,000", ChargeKind.CATEGORY_FEE).category("Fuel").rate("1")
                .cap("4999").threshold("15000", "TRANSACTION").gst(true).status(VERIFIED).src(HDFC_MITC)
                .notes("MITC item r: 1% on the whole amount of a fuel transaction above ₹15,000 (consumer cards), capped at ₹4,999.").build());
            out.add(charge(p, "utility_fee", "Utility spend above ₹50,000 a month", ChargeKind.CATEGORY_FEE).category("Utilities")
                .rate("1").cap("4999").threshold("50000", "CALENDAR_MONTH").gst(true).status(VERIFIED).src(HDFC_MITC)
                .notes("MITC item s: 1% on the total utility spend of a calendar month once it exceeds ₹50,000, capped at ₹4,999 a month.").build());
            out.add(charge(p, "wallet_fee", "Wallet loads above ₹10,000 a month", ChargeKind.CATEGORY_FEE)
                .rate("1").cap("4999").threshold("10000", "CALENDAR_MONTH").gst(true).from(LocalDate.of(2025, 7, 1))
                .status(VERIFIED).src(HDFC_MITC)
                .notes("MITC item w: 1% on the month's wallet loads (not PayZapp) once they exceed ₹10,000, capped at ₹4,999 a month.").build());
            out.add(charge(p, "gaming_fee", "Online skill gaming above ₹10,000 a month", ChargeKind.CATEGORY_FEE)
                .rate("1").cap("4999").threshold("10000", "CALENDAR_MONTH").gst(true).from(LocalDate.of(2025, 7, 1))
                .status(VERIFIED).src(HDFC_MITC)
                .notes("MITC item v: 1% on the month's online skill-based gaming spend once it exceeds ₹10,000, capped at ₹4,999.").build());
            out.add(charge(p, "education_app_fee", "Education fees paid through third-party apps", ChargeKind.CATEGORY_FEE)
                .rate("1").cap("4999").gst(true).status(VERIFIED).src(HDFC_MITC)
                .notes("MITC item t: 1% on education payments through apps like CRED or NoBroker; none when paid on the "
                    + "institution's own website or POS, or abroad.").build());
        }
        return out;
    }

    private static PerkBuilder perk(String program, String key, String name, String trigger) {
        return new PerkBuilder(ActionPerk.builder().programKey(program).perkKey(key).name(name).triggerAction(trigger)
            .lastVerifiedAt(READ_ON).dataSource("SEED").seedRevision(REV).active(true));
    }

    private static ChargeBuilder charge(String program, String key, String label, ChargeKind kind) {
        return new ChargeBuilder(FrictionCharge.builder().programKey(program).chargeKey(key).label(label).kind(kind)
            .lastVerifiedAt(READ_ON).dataSource("SEED").seedRevision(REV).active(true));
    }

    private static final class PerkBuilder {
        private final ActionPerk.ActionPerkBuilder b;
        PerkBuilder(ActionPerk.ActionPerkBuilder b) { this.b = b; }
        PerkBuilder windowDaysBefore(int d) { b.windowDaysBefore(d); return this; }
        PerkBuilder windowDaysAfter(int d) { b.windowDaysAfter(d); return this; }
        PerkBuilder quota(Integer q) { b.quota(q); return this; }
        PerkBuilder quotaWindow(WindowKind w) { b.quotaWindow(w); return this; }
        PerkBuilder choices(String s) { b.choices(s); return this; }
        PerkBuilder valuePerUseInr(BigDecimal v) { b.valuePerUseInr(v); return this; }
        PerkBuilder valueNote(String s) { b.valueNote(s); return this; }
        PerkBuilder eligibleLocations(String s) { b.eligibleLocations(s); return this; }
        PerkBuilder exclusions(String s) { b.exclusions(s); return this; }
        PerkBuilder triggerCategories(String s) { b.triggerCategories(s); return this; }
        PerkBuilder primaryOnly(boolean v) { b.primaryOnly(v); return this; }
        PerkBuilder effectiveFrom(LocalDate d) { b.effectiveFrom(d); return this; }
        PerkBuilder verificationStatus(RewardDataStatus s) { b.verificationStatus(s); return this; }
        PerkBuilder sourceUrl(String s) { b.sourceUrl(s); return this; }
        PerkBuilder notes(String s) { b.notes(s); return this; }
        ActionPerk build() { return b.build(); }
    }

    private static final class ChargeBuilder {
        private final FrictionCharge.FrictionChargeBuilder b;
        ChargeBuilder(FrictionCharge.FrictionChargeBuilder b) { this.b = b; }
        ChargeBuilder category(String s) { b.category(s); return this; }
        ChargeBuilder rate(String s) { b.ratePct(new BigDecimal(s)); return this; }
        ChargeBuilder min(String s) { b.minInr(new BigDecimal(s)); return this; }
        ChargeBuilder cap(String s) { b.capInr(new BigDecimal(s)); return this; }
        ChargeBuilder usd(String s) { b.usdAmount(new BigDecimal(s)); return this; }
        ChargeBuilder threshold(String amount, String basis) { b.thresholdInr(new BigDecimal(amount)).thresholdBasis(basis); return this; }
        ChargeBuilder gst(boolean v) { b.gstApplies(v); return this; }
        ChargeBuilder from(LocalDate d) { b.effectiveFrom(d); return this; }
        ChargeBuilder status(RewardDataStatus s) { b.verificationStatus(s); return this; }
        ChargeBuilder src(String s) { b.sourceUrl(s); return this; }
        ChargeBuilder notes(String s) { b.notes(s); return this; }
        FrictionCharge build() { return b.build(); }
    }
}
