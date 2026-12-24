package com.marketai.card.rewards.service;

import com.marketai.card.rewards.domain.*;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

import static com.marketai.card.rewards.domain.RewardDataStatus.*;

/**
 * Milestone and welcome-benefit thresholds read from issuer documents on {@link RewardSeedData#READ_ON}.
 * Each row names the document it came from and how well that document backs it. Where a document
 * does not say what counts toward a threshold (EMI, cash, fees), the row takes the cautious reading
 * (not counted) so progress is never overstated, and the note says so.
 *
 * <p>Not sourced, so absent on purpose: milestones for IndusInd Tiger, Federal
 * and ICICI Amazon Pay; ICICI's annual-fee reversal and milestone points (variant-specific, and the
 * ICICI card's variant is unconfirmed); HDFC's international-spend voucher (needs the currency of
 * each transaction, which expenses do not carry).
 */
final class RewardMilestoneSeedData {

    private static final int REV = RewardSeedData.REVISION;

    private static final String HDFC_MB_MILESTONE = "https://www.hdfc.bank.in/content/dam/hdfcbankpws/in/en/personal-banking/discover-products/cards/credit-cards/millennia-credit-card/pdf/quarterly-spends-milestone-program-mb.pdf";
    private static final String HDFC_MITC = "https://www.hdfc.bank.in/content/dam/hdfcbankpws/in/en/personal-banking/discover-products/cards/credit-cards/personal-mitc/mitc-in-english.pdf";
    private static final String IDFC_WEALTH = "https://www.idfcfirst.bank.in/credit-card/wealth";
    private static final String IDFC_SELECT = "https://www.idfcfirst.bank.in/credit-card/select";
    private static final String IDFC_WEALTH_PRIV = "https://www.idfcfirst.bank.in/content/dam/idfcfirstbank/pdf/credit-card/FIRST-Wealth-Privileges.pdf";
    private static final String ICICI_LOUNGE = "https://www.icici.bank.in/content/dam/icicibank/india/managed-assets/revamp-page-images/docs/pdf/domestic_consolidated_lounge_list-1.pdf";
    private static final String ICICI_MITC = "https://www.icici.bank.in/content/dam/icicibank/india/managed-assets/revamp-page-images/docs/pdf/mitc_cc.pdf";
    private static final String IND_LEGEND = "https://www.indusind.bank.in/in/en/personal/cards/credit-card/legend-credit-card.html";
    private static final String IND_LOUNGE_TNC = "https://www.indusind.bank.in/content/dam/indusind-corporate/Other/n-and-Conditions.pdf";
    private static final String IND_GOLF_TNC = "https://www.indusind.bank.in/content/dam/indusind-corporate/Other/Golf-T-C-doc.pdf";

    private RewardMilestoneSeedData() {}

    static List<RewardMilestone> milestones() {
        List<RewardMilestone> out = new ArrayList<>();

        // ── HDFC MoneyBack+ ──
        out.add(base("HDFC_MONEYBACK_PLUS", "quarterly_voucher", "Quarterly spends voucher", MilestoneKind.SPEND_REWARD,
            WindowKind.CALENDAR_QUARTER, "50000")
            .rewardBasis("FIXED_INR").rewardInr(new BigDecimal("500")).rewardIsCash(false)
            .rewardLabel("₹500 gift voucher, one brand of your choice")
            .verificationStatus(VERIFIED).sourceUrl(HDFC_MB_MILESTONE)
            .notes("₹50,000 of net spends (spends minus reversals) in the calendar quarter, by posting date. Fees and charges "
                + "and SmartEMI / Dial-an-EMI do not count. The programme document also says EMI principal paid in the "
                + "quarter counts; that reading is not used here, so EMI is left out. Up to 4 vouchers a year.").build());
        out.add(base("HDFC_MONEYBACK_PLUS", "renewal_fee_waiver", "Renewal fee waiver", MilestoneKind.FEE_WAIVER,
            WindowKind.CARD_YEAR, "50000")
            .rewardBasis("FIXED_INR").rewardInr(new BigDecimal("590")).rewardIsCash(true)
            .rewardLabel("Renewal fee waived (₹500 + 18% GST)")
            .verificationStatus(VERIFIED).sourceUrl(HDFC_MITC)
            .notes("₹50,000 of spends in the card year before the renewal date (MITC v4.21). Cash on Call, Balance Transfer "
                + "and Cash Withdrawal are excluded. The card year is taken to start on the card's issue anniversary; HDFC counts "
                + "to the renewal date, which can differ. EMI treatment is not stated, so EMI is left out.").build());

        // ── HDFC Regalia Gold (read 24 Dec 2026) ──
        String rg = "HDFC_REGALIA_GOLD";
        String rgCounting = "Net retail spends by posting/settlement date, so a purchase near the window's end can count in the "
            + "next one. EMI transactions do not count; refunds and reversals are taken back. Card closure, network change, "
            + "upgrade or reissue resets progress.";
        out.add(base(rg, "quarterly_voucher", "Quarterly spends voucher", MilestoneKind.SPEND_REWARD,
            WindowKind.CALENDAR_QUARTER, "150000")
            .rewardBasis("FIXED_INR").rewardInr(new BigDecimal("1500")).rewardIsCash(false)
            .rewardLabel("₹1,500 voucher: Myntra, Nykaa, Reliance Digital or Marriott")
            .verifiedOn(CardTermsSeedData.READ_ON).verificationStatus(VERIFIED).sourceUrl(CardTermsSeedData.HDFC_RG_MILESTONE_TNC)
            .notes("₹1,50,000 in a calendar quarter (Jan–Mar, Apr–Jun, Jul–Sep, Oct–Dec). Unlocks within 48 hours; download "
                + "it on SmartBuy within 60 days of the quarter's end or it is lost. " + rgCounting).build());
        out.add(base(rg, "annual_flight_voucher_750k", "Annual flight voucher (₹7.5 lakh)", MilestoneKind.SPEND_REWARD,
            WindowKind.CARD_YEAR, "750000")
            .rewardBasis("FIXED_INR").rewardInr(new BigDecimal("5000")).rewardIsCash(false)
            .rewardLabel("₹5,000 flight voucher via SmartBuy")
            .verifiedOn(CardTermsSeedData.READ_ON).verificationStatus(VERIFIED).sourceUrl(CardTermsSeedData.HDFC_RG_MILESTONE_TNC)
            .notes("₹7,50,000 in a card anniversary year (365 days from card set-up or the last upgrade/downgrade). Download "
                + "within 60 days of the anniversary year's end. " + rgCounting).build());
        out.add(base(rg, "annual_flight_voucher_500k", "Annual flight voucher (₹5 lakh)", MilestoneKind.SPEND_REWARD,
            WindowKind.CARD_YEAR, "500000")
            .rewardBasis("FIXED_INR").rewardInr(new BigDecimal("5000")).rewardIsCash(false)
            .rewardLabel("₹5,000 flight voucher via SmartBuy")
            .verifiedOn(CardTermsSeedData.READ_ON).verificationStatus(PARTIAL).sourceUrl(CardTermsSeedData.HDFC_RG_PAGE)
            .notes("The product page and HDFC's SmartBuy partner page give a ₹5,000 flight voucher at ₹5,00,000 and another at "
                + "₹7,50,000; HDFC's milestone terms PDF names only the ₹7,50,000 one. The terms outrank the page, so this "
                + "one is shown but not counted until the terms confirm it.").build());
        out.add(base(rg, "renewal_fee_waiver", "Renewal fee waiver", MilestoneKind.FEE_WAIVER,
            WindowKind.CARD_YEAR, "400000")
            .rewardBasis("FIXED_INR").rewardInr(new BigDecimal("2950")).rewardIsCash(true)
            .rewardLabel("Renewal fee waived (₹2,500 + 18% GST)")
            .verifiedOn(CardTermsSeedData.READ_ON).verificationStatus(VERIFIED).sourceUrl(CardTermsSeedData.HDFC_MITC)
            .notes("₹4,00,000 a year (MITC v4.25, December 2026). The card year is taken to start on the card's issue "
                + "anniversary; HDFC counts to the renewal date, which can differ. EMI treatment is not stated, so EMI is left out.").build());
        out.add(base(rg, "welcome_memberships", "Welcome memberships", MilestoneKind.WELCOME,
            WindowKind.DAYS_FROM_ISSUE, "100000")
            .windowDays(90).rewardBasis("NONE")
            .rewardLabel("Swiggy One and MMT Black Gold annual memberships")
            .verifiedOn(CardTermsSeedData.READ_ON).verificationStatus(VERIFIED).sourceUrl(CardTermsSeedData.HDFC_RG_MILESTONE_TNC)
            .notes("₹1,00,000 of net retail spends within 90 days of card set-up or the last upgrade/downgrade; download "
                + "within 60 days of the period's end. No rupee value is stated, so none is counted. " + rgCounting).build());
        out.add(base(rg, "lounge_domestic_gate", "Domestic airport lounge access", MilestoneKind.ACCESS_GATE,
            WindowKind.CALENDAR_QUARTER, "60000")
            .rewardBasis("NONE").rewardLabel("3 domestic lounge visits in the next calendar quarter")
            .effectiveFrom(java.time.LocalDate.of(2026, 4, 1))
            .verifiedOn(CardTermsSeedData.READ_ON).verificationStatus(VERIFIED).sourceUrl(CardTermsSeedData.HDFC_RG_BOARDING_EDGE)
            .notes("₹60,000 in a calendar quarter unlocks 3 visits in the next one, from the July 2026 quarter (April–June "
                + "spend). Entry is by swiping the credit card; there is no voucher. Priority Pass visits inside India are "
                + "charged $27 + taxes. What counts toward the ₹60,000 is not stated, so EMI, fees and cash are left out.").build());

        // ── IDFC FIRST ──
        out.add(base("IDFC_FIRST_REWARDS", "welcome_voucher", "Welcome voucher", MilestoneKind.WELCOME,
            WindowKind.DAYS_FROM_ISSUE, "5000")
            .windowDays(30).rewardBasis("FIXED_INR").rewardInr(new BigDecimal("500")).rewardIsCash(false)
            .rewardLabel("₹500 gift voucher, one brand of your choice")
            .appliesKeywords("*").excludedKeywords("upi,wallet load,wallet top")
            .verificationStatus(VERIFIED).sourceUrl(IDFC_WEALTH)
            .notes("₹5,000 on the primary card within 30 days of card generation. UPI, add-on card, wallet load, EMI-converted "
                + "and ATM cash do not count. Once per card variant per customer; not on upgrades or re-issued cards. "
                + "Add-on spends cannot be told apart here and are counted if they sit on the same card.").build());
        out.add(base("IDFC_FIRST_REWARDS", "lounge_domestic_gate", "Domestic airport lounge access", MilestoneKind.ACCESS_GATE,
            WindowKind.CALENDAR_MONTH, "20000")
            .rewardBasis("NONE").rewardLabel("1 complimentary domestic lounge visit a quarter").countsCash(true)
            .appliesKeywords("wealth,select").appliesNote("FIRST Wealth and FIRST Select")
            .verificationStatus(VERIFIED).sourceUrl(IDFC_WEALTH)
            .notes("₹20,000 in a calendar month, cash withdrawals included, net of reversals, settled transactions only, "
                + "activates access the next month. EMI, fees, charges and GST do not count. Millennia and Classic "
                + "have no domestic lounge access in the pages read.").build());
        out.add(base("IDFC_FIRST_REWARDS", "railway_lounge_gate", "Railway lounge access", MilestoneKind.ACCESS_GATE,
            WindowKind.CALENDAR_MONTH, "20000")
            .rewardBasis("NONE").rewardLabel("Complimentary railway lounge visits").countsCash(true).appliesKeywords("*")
            .verificationStatus(PARTIAL).sourceUrl(IDFC_SELECT)
            .notes("₹20,000 in a calendar month for the next month, on every variant. Verified on the Select and Classic pages "
                + "(from 20 Feb 2025); the Wealth privileges PDF and the Millennia FAQ word it less clearly, so the row is "
                + "partial. EMI and fees are left out.").build());
        out.add(base("IDFC_FIRST_REWARDS", "movie_bogo_wealth", "Buy-1-Get-1 movie tickets", MilestoneKind.ACCESS_GATE,
            WindowKind.CALENDAR_MONTH, "20000")
            .rewardBasis("NONE").rewardLabel("₹250 off the second ticket, twice a month").countsCash(true)
            .appliesKeywords("wealth").appliesNote("FIRST Wealth").effectiveFrom(java.time.LocalDate.of(2026, 6, 18))
            .verificationStatus(VERIFIED).sourceUrl(IDFC_WEALTH_PRIV)
            .notes("₹20,000 in the previous calendar month, cash withdrawal included; EMI, fees and GST do not count; "
                + "settled transactions only. Effective 18 Jun 2026.").build());
        out.add(base("IDFC_FIRST_REWARDS", "movie_bogo_select", "Buy-1-Get-1 movie tickets", MilestoneKind.ACCESS_GATE,
            WindowKind.CALENDAR_MONTH, "20000")
            .rewardBasis("NONE").rewardLabel("Buy-1-Get-1 movie tickets").countsCash(true)
            .appliesKeywords("select").appliesNote("FIRST Select").effectiveFrom(java.time.LocalDate.of(2026, 6, 18))
            .verificationStatus(PARTIAL).sourceUrl(IDFC_SELECT)
            .notes("₹20,000 in the previous calendar month, effective 18 Jun 2026; the offer's value is stated inconsistently "
                + "(up to ₹250 per the page, ₹125 in an older guide), so the row is partial. EMI, fees and GST do not count.").build());

        // ── ICICI (card variant unconfirmed) ──
        String iciciFamily = "coral,expressions,rubyx,sapphiro";
        out.add(base("ICICI_REWARDS", "lounge_domestic_gate", "Domestic airport lounge access", MilestoneKind.ACCESS_GATE,
            WindowKind.OFFSET_QUARTER, "75000")
            .windowAnchorDay(26).rewardBasis("NONE").rewardLabel("1 to 4 complimentary domestic lounge visits a quarter, by variant")
            .excludedCategories("RENT").excludedKeywords("government,govt,education,school,college,tuition,university")
            .appliesKeywords(iciciFamily).appliesNote("Coral, Expressions, Rubyx and Sapphiro (Annexure 1); not Amazon Pay, Platinum Chip or Instant Platinum")
            .verificationStatus(VERIFIED).sourceUrl(ICICI_LOUNGE)
            .notes("₹75,000 in the preceding spends quarter (26th to 25th; spend 26 Sep to 25 Dec unlocks Jan to Mar). "
                + "Rent, government, education, EMI, fees, interest, refunds and reversals do not count; add-on cards do not "
                + "qualify. Visits per quarter: 1 on Coral and Expressions, 2 on Rubyx, 4 on Sapphiro. "
                + "The Emeralde family, Diamant and Times Black have no threshold. The card on file is not named by variant, "
                + "so this shows as conditional until it is.").build());
        out.add(base("ICICI_REWARDS", "bookmyshow_gate", "BookMyShow offer", MilestoneKind.ACCESS_GATE,
            WindowKind.OFFSET_QUARTER, "25000")
            .windowAnchorDay(26).rewardBasis("NONE").rewardLabel("BookMyShow / INOX card offer for the next quarter")
            .effectiveFrom(java.time.LocalDate.of(2026, 4, 1))
            .appliesKeywords(iciciFamily).appliesNote("Coral, Expressions, Rubyx and Sapphiro (MITC section 10); not Amazon Pay or Platinum Chip")
            .verificationStatus(PARTIAL).sourceUrl(ICICI_MITC)
            .notes("₹25,000 in the preceding spends quarter (26th to 25th; 26 Dec to 25 Mar unlocks Apr to Jun), from 1 Apr 2026 "
                + "(MITC section 10). An add-on card must reach it on its own. The MITC does not say what counts toward it, "
                + "so fees, EMI and cash are left out. The offer's value varies by card (for example 25% up to ₹150 on "
                + "BookMyShow / INOX, up to ₹500 on Sapphiro) and is not counted as money.").build());

        // ── IndusInd ──
        out.add(base("INDUSIND_LEGEND", "first_year_bonus", "First-year spend bonus", MilestoneKind.SPEND_REWARD,
            WindowKind.DAYS_FROM_ISSUE, "500000")
            .windowDays(365).rewardBasis("POINTS").rewardPoints(3000L).rewardIsCash(true)
            .rewardLabel("3,000 bonus reward points")
            .verificationStatus(PARTIAL).sourceUrl(IND_LEGEND)
            .notes("Legend page: 3,000 bonus points on spends of ₹5,00,000 or above within one year of the card's issue. "
                + "The terms the page points to were not read, so what counts toward the ₹5,00,000 is unknown; "
                + "EMI, cash and fees are left out. Which IndusInd variant the card is has not been confirmed, so this shows "
                + "as conditional. The points are valued at the programme's rate.").build());
        out.add(base("INDUSIND_PINNACLE", "lounge_domestic_gate", "Domestic airport lounge access", MilestoneKind.ACCESS_GATE,
            WindowKind.CALENDAR_QUARTER, "150000")
            .rewardBasis("NONE").rewardLabel("1 complimentary domestic lounge visit a quarter")
            .effectiveFrom(java.time.LocalDate.of(2026, 4, 1))
            .verificationStatus(VERIFIED).sourceUrl(IND_LOUNGE_TNC)
            .notes("₹1,50,000 in a calendar quarter unlocks the visit in the next quarter, tracked from 1 Apr 2026 (access from the "
                + "July quarter). Only settled transactions count, net of reversals. A new card's issue quarter counts. The document "
                + "does not list other exclusions, so fees, EMI and cash are left out.").build());
        out.add(base("INDUSIND_PINNACLE", "golf_gate", "Complimentary golf game and lesson", MilestoneKind.ACCESS_GATE,
            WindowKind.STATEMENT_CYCLE, "25000")
            .rewardBasis("NONE").rewardLabel("1 golf game and 1 lesson a month")
            .verificationStatus(VERIFIED).sourceUrl(IND_GOLF_TNC)
            .notes("Retail spends of at least ₹25,000 in the last statement cycle (not the calendar month). ATM cash, loans, EMI "
                + "conversion, fees and interest do not count; add-on card spends do. Cycle dates come from the card's saved billing day.").build());
        return out;
    }

    private static Builder base(String program, String key, String name, MilestoneKind kind, WindowKind window,
                                String threshold) {
        return new Builder(RewardMilestone.builder().programKey(program).milestoneKey(key).name(name).kind(kind)
            .windowKind(window).thresholdInr(new BigDecimal(threshold)).rewardBasis("NONE").rewardIsCash(false)
            .lastVerifiedAt(RewardSeedData.READ_ON).dataSource("SEED").seedRevision(REV).active(true));
    }

    /** Thin wrapper so call sites read as a sentence and the generated builder stays private. */
    private static final class Builder {
        private final RewardMilestone.RewardMilestoneBuilder b;
        Builder(RewardMilestone.RewardMilestoneBuilder b) { this.b = b; }
        Builder windowDays(int d) { b.windowDays(d); return this; }
        Builder windowAnchorDay(int d) { b.windowAnchorDay(d); return this; }
        Builder rewardBasis(String s) { b.rewardBasis(s); return this; }
        Builder rewardInr(BigDecimal v) { b.rewardInr(v); return this; }
        Builder rewardPoints(Long v) { b.rewardPoints(v); return this; }
        Builder rewardIsCash(boolean v) { b.rewardIsCash(v); return this; }
        Builder rewardLabel(String s) { b.rewardLabel(s); return this; }
        Builder excludedCategories(String s) { b.excludedCategories(s); return this; }
        Builder excludedKeywords(String s) { b.excludedKeywords(s); return this; }
        Builder countsCash(boolean v) { b.countsCash(v); return this; }
        Builder appliesKeywords(String s) { b.appliesKeywords(s); return this; }
        Builder appliesNote(String s) { b.appliesNote(s); return this; }
        Builder effectiveFrom(java.time.LocalDate d) { b.effectiveFrom(d); return this; }
        Builder verificationStatus(RewardDataStatus s) { b.verificationStatus(s); return this; }
        Builder verifiedOn(java.time.LocalDate d) { b.lastVerifiedAt(d); return this; }
        Builder sourceUrl(String s) { b.sourceUrl(s); return this; }
        Builder notes(String s) { b.notes(s); return this; }
        RewardMilestone build() { return b.build(); }
    }
}
