package com.marketai.card.rewards.service;

import com.marketai.card.rewards.domain.*;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import static com.marketai.card.rewards.domain.RewardDataStatus.*;

/**
 * Reward-programme facts read from issuer pages on {@link #READ_ON}. Each row names the page it came
 * from and how well that page backs it:
 *
 * <ul>
 *   <li>{@code VERIFIED}: stated on an official issuer page or PDF.</li>
 *   <li>{@code PARTIAL}: official sources disagree or state only part of it; the note says which.</li>
 *   <li>{@code UNVERIFIED}: carried from a secondary source or assumed; never presented as fact.</li>
 *   <li>{@code NOT_FOUND_ON_OFFICIAL_SOURCE}: looked for and absent; stored with no value.</li>
 * </ul>
 *
 * Nothing is invented to fill a gap. Where the issuer does not publish a rupee value (ICICI) or an
 * earn rate (IndusInd Pinnacle) the value is left out and the ranking falls back to the catalog rate,
 * saying so.
 */
public final class RewardSeedData {

    /** Bump when the seed content changes so already-seeded rows are refreshed. */
    public static final int REVISION = 3;
    public static final LocalDate READ_ON = LocalDate.of(2026, 12, 8);

    public record Bundle(List<RewardProgram> programs, List<RewardRedemptionOption> options,
                         List<RewardEarnRule> rules, List<RewardTransferPartner> partners,
                         List<RewardMilestone> milestones) {}

    private static final String HDFC_RG_PAGE = "https://www.hdfc.bank.in/credit-cards/regalia-gold-credit-card";
    private static final String HDFC_RG_TNC = "https://www.hdfc.bank.in/content/dam/hdfcbankpws/in/en/personal-banking/discover-products/cards/credit-cards/regalia-gold-credit-card/pdfs/regalia-gold-credit-card-reward-points-t-and-cs.pdf";
    private static final String HDFC_RG_BLOG = "https://www.hdfc.bank.in/blogs/regalia-gold-credit-card/redeem-regalia-gold-credit-card-reward-points";
    private static final String HDFC_SMS_2024 = "https://v.hdfcbank.com/htdocs/common/sms-communication-sept.html";
    private static final String HDFC_MB_PAGE = "https://www.hdfc.bank.in/credit-cards/moneyback-plus-credit-card";
    private static final String HDFC_MB_TNC = "https://www.hdfc.bank.in/content/dam/hdfcbankpws/in/en/personal-banking/discover-products/cards/credit-cards/moneyback-plus-credit-card/pdf/MBPlus-TnCs.pdf";
    private static final String IND_CHANGES = "https://www.indusind.bank.in/content/dam/indusind-corporate/Other/Changes-in-Reward-Points-Redemption-Program.pdf";
    private static final String IND_MITC = "https://bank.indusind.bank.in/content/dam/indusind-corporate/credit-cards/MITC_Premium.pdf";
    private static final String IND_LEGEND_PAGE = "https://www.indusind.bank.in/in/en/personal/cards/credit-card/legend-credit-card.html";
    private static final String IND_LEGEND_CASH = "https://www.indusind.bank.in/in/en/personal/cash-credit-legend.html";
    private static final String IND_LEGEND_TNC = "https://www.indusind.bank.in/in/en/personal/tnc-legend-red-rewards-program.html";
    private static final String IND_TIGER_PAGE = "https://www.indusind.bank.in/in/en/personal/cards/credit-card/tiger-credit-card.html";
    private static final String IND_TIGER_CASH = "https://www.indusind.bank.in/in/en/personal/cash-credit-tiger.html";
    private static final String IND_PINNACLE_CASH = "https://www.indusind.bank.in/in/en/personal/cash-credit-pinnacle-world-cc.html";
    private static final String IND_PINNACLE_TNC = "https://www.indusind.bank.in/in/en/personal/tnc-pinnacle-rewards-program.html";
    private static final String IND_KRISFLYER = "https://www.indusind.bank.in/in/en/personal/krisflyer-redemption-on-airlines-200x100.html";
    private static final String IND_MAHARAJA = "https://www.indusind.bank.in/in/en/personal/redemption-on-airlines-maharaja-points200x100.html";
    private static final String AI_INDUSIND = "https://www.airindia.com/in/en/maharaja-club/partner-offers/indusind-bank-credit-cards.html";
    private static final String IDFC_REWARDS = "https://www.idfcfirst.bank.in/credit-card/benefits/rewards-points";
    private static final String IDFC_WEALTH_TNC = "https://www.idfcfirst.bank.in/content/dam/idfcfirstbank/pdf/Wealth-CC-Rewards-Structure-TnC-28-05-25-copy.pdf";
    private static final String FED_MITC = "https://www.federal.bank.in/credit-cards-mitc";
    private static final String ICICI_RUBYX = "https://www.icici.bank.in/personal-banking/cards/credit-card/rubyx-credit-card";
    private static final String ICICI_MITC = "https://www.icicibank.com/content/dam/managed-assets/docs/personal/cards/MITC_cc.pdf";

    private static final LocalDate HDFC_REWARD_CHANGE = LocalDate.of(2026, 5, 15);
    private static final BigDecimal GST = new BigDecimal("0.18");

    private RewardSeedData() {}

    public static Bundle build() {
        List<RewardProgram> programs = new ArrayList<>();
        List<RewardRedemptionOption> options = new ArrayList<>();
        List<RewardEarnRule> rules = new ArrayList<>();

        hdfcRegaliaGold(programs, options, rules);
        hdfcMoneyBackPlus(programs, options, rules);
        indusIndLegend(programs, options, rules);
        indusIndTiger(programs, options, rules);
        indusIndPinnacle(programs, options, rules);
        idfcFirst(programs, options, rules);
        federal(programs, options, rules);
        icici(programs, options, rules);

        return new Bundle(programs, options, rules, partners(), RewardMilestoneSeedData.milestones());
    }

    /* ── HDFC Regalia Gold ───────────────────────────────────────────────────────────────── */

    private static void hdfcRegaliaGold(List<RewardProgram> programs, List<RewardRedemptionOption> options,
                                        List<RewardEarnRule> rules) {
        String p = "HDFC_REGALIA_GOLD";
        programs.add(program(p, "HDFC Regalia Gold Reward Points", "Reward Points", "HDFC", "hdfc", "regalia gold", null,
            null, false, false, 24, PARTIAL, HDFC_RG_PAGE,
            "Earn and statement-credit figures conflict across HDFC's own pages (see the individual rows). "
                + "Max 50,000 points can be earned per statement cycle (official page). Points expire 24 months after "
                + "accumulation (official T&C)."));

        // Earn
        rules.add(rule(p, "base_2026", "5 RP per ₹200 on retail spends", RuleKind.BASE).ppb("5", "200").prio(1)
            .from(HDFC_REWARD_CHANGE).status(PARTIAL).src(HDFC_RG_PAGE)
            .notes("Official product page, Reward Benefits: 5 RP per ₹200 (changes effective 15 May 2026). A calculator "
                + "blurb on the same page still says 4 RP per ₹150, hence PARTIAL.").build());
        rules.add(rule(p, "base_pre2026", "4 RP per ₹150 on retail spends (before 15 May 2026)", RuleKind.BASE).ppb("4", "150")
            .prio(1).to(HDFC_REWARD_CHANGE.minusDays(1)).status(PARTIAL).src(HDFC_RG_BLOG)
            .notes("HDFC blog dated 29 Jan 2026. Kept only so past-dated spends value correctly.").build());
        String fiveXMerchants = "myntra,nykaa,reliance digital,marks & spencer,marks and spencer,marks&spencer";
        rules.add(rule(p, "merchant_5x_2026", "5X on Myntra, Nykaa, Reliance Digital, Marks & Spencer", RuleKind.ACCELERATED)
            .merchants(fiveXMerchants).ppb("25", "200").min("200").cap(5000L, "HDFC_RG_5X", CapMode.BONUS_ONLY).prio(50)
            .from(HDFC_REWARD_CHANGE).status(PARTIAL).src(HDFC_RG_TNC)
            .notes("T&C: 5X at these four merchants, capped at 5,000 RP a month across all of them; base points continue "
                + "uncapped; minimum transaction ₹200; direct card payment only (not via wallets). The RP-per-₹ figure is "
                + "derived as 5 × the base rate; the page gives the multiplier, not the figure.").build());
        rules.add(rule(p, "merchant_5x_pre2026", "5X on select merchants (before 15 May 2026)", RuleKind.ACCELERATED)
            .merchants(fiveXMerchants).ppb("20", "150").min("200").cap(5000L, "HDFC_RG_5X", CapMode.BONUS_ONLY).prio(50)
            .to(HDFC_REWARD_CHANGE.minusDays(1)).status(PARTIAL).src(HDFC_RG_BLOG)
            .notes("20 RP per ₹150 per the January 2026 HDFC blog.").build());
        rules.add(rule(p, "grocery_cap", "Groceries: capped at 2,000 RP a month", RuleKind.ACCELERATED)
            .category("Groceries").ppb("5", "200").cap(2000L, "HDFC_RG_GROCERY", CapMode.TOTAL).prio(30)
            .from(HDFC_REWARD_CHANGE).status(VERIFIED).src(HDFC_RG_TNC)
            .notes("T&C item 10: grocery points capped at 2,000 RP per calendar month.").build());
        rules.add(rule(p, "utilities_cap", "Utilities: capped at 2,000 RP a month", RuleKind.ACCELERATED)
            .category("Utilities").mcc("4900").ppb("5", "200").cap(2000L, "HDFC_RG_UTILITY", CapMode.TOTAL).prio(30)
            .from(HDFC_REWARD_CHANGE).status(VERIFIED).src(HDFC_SMS_2024)
            .notes("HDFC notice effective 1 Sep 2024: utility (MCC 4900) points capped at 2,000 RP per calendar month. "
                + "The notice names some cards; Regalia Gold's own T&C does not repeat it, so confirm on your statement.").build());
        rules.add(rule(p, "telecom_cap", "Telecom & cable: capped at 2,000 RP a month", RuleKind.ACCELERATED)
            .mcc("4812,4814,4899").ppb("5", "200").cap(2000L, "HDFC_RG_TELECOM", CapMode.TOTAL).prio(30)
            .from(HDFC_REWARD_CHANGE).status(VERIFIED).src(HDFC_SMS_2024)
            .notes("HDFC notice effective 1 Sep 2024: telecom & cable (MCC 4812, 4814, 4899) capped at 2,000 RP a month.").build());
        rules.add(rule(p, "insurance_cap", "Insurance: capped at 2,000 RP a month", RuleKind.ACCELERATED)
            .category("Insurance").ppb("5", "200").cap(2000L, "HDFC_RG_INSURANCE", CapMode.TOTAL).prio(30)
            .from(HDFC_REWARD_CHANGE).status(VERIFIED).src(HDFC_RG_TNC)
            .notes("T&C item 7: insurance points capped at 2,000 per month.").build());
        rules.add(rule(p, "excl_fuel", "No points on fuel", RuleKind.EXCLUDED).category("Fuel").prio(100)
            .status(VERIFIED).src(HDFC_RG_TNC).notes("T&C item 2.").build());
        rules.add(rule(p, "excl_rent", "No points on rent / property management (1% fee applies)", RuleKind.EXCLUDED)
            .category("Rent").surcharge("1").prio(100).status(VERIFIED).src(HDFC_RG_TNC)
            .notes("T&C items 9 and 12: no points on rent; a 1% fee on third-party rent payments from the second rent "
                + "transaction in a calendar month. The fee is applied to every rent payment here, which is the cautious reading.").build());
        rules.add(rule(p, "excl_wallet", "No points on e-wallet loads", RuleKind.EXCLUDED).mcc("6540")
            .merchants("wallet load,wallet top").prio(100).status(VERIFIED).src(HDFC_RG_TNC)
            .notes("T&C item 4. MCC 6540 is the network code HDFC's own notice uses for wallet loads.").build());
        rules.add(rule(p, "excl_govt", "No points on government transactions", RuleKind.EXCLUDED)
            .merchants("government,govt,income tax,challan,municipal,passport").prio(100).status(PARTIAL).src(HDFC_RG_TNC)
            .notes("T&C item 9 excludes government transactions; HDFC publishes no MCC list, so this matches by merchant words only.").build());

        // Redemption
        options.add(option(p, "statement_credit", "Statement credit", RedemptionType.STATEMENT_CREDIT).value("0.15")
            .max(50000L).fee("50", GST).status(VERIFIED).src(CardTermsSeedData.HDFC_RG_REDEMPTION)
            .notes("HDFC's Regalia Gold redemption PDF and the MITC give ₹0.15 a point (since 1 Nov 2025); one block of the "
                + "product page still says up to ₹0.20, and the terms outrank it. Cap 50,000 points a month is official. "
                + "Fee ₹50 + GST per cashback redemption request (MITC v4.25 item g).").build());
        options.add(option(p, "vouchers", "Products & vouchers (SmartBuy / NetBanking)", RedemptionType.VOUCHER).value("0.35")
            .fee("99", GST).status(VERIFIED).src(HDFC_RG_PAGE)
            .notes("Up to ₹0.35 a point; up to 70% of a product's value can be paid with points. Catalogue-request fee "
                + "(₹99 + GST) is from secondary reports of the MITC.").build());
        options.add(option(p, "gold_catalogue", "Exclusive Gold Catalogue (SmartBuy)", RedemptionType.CATALOGUE).value("0.65")
            .fee("99", GST).status(VERIFIED).src(HDFC_RG_PAGE)
            .notes("₹0.65 a point, but only on the items in the Gold Catalogue: the value is real only if you would buy one of them.").build());
        options.add(option(p, "smartbuy_travel", "SmartBuy flights & hotels", RedemptionType.TRAVEL_PORTAL).value("0.50")
            .max(50000L).status(VERIFIED).src(HDFC_RG_PAGE)
            .notes("₹0.50 a point on flights, hotels and experiences; up to 70% of the booking can be paid with points; "
                + "capped at 50,000 points a month. Needs a booking.").build());
        options.add(option(p, "transfer_krisflyer", "Transfer to Singapore Airlines KrisFlyer", RedemptionType.TRANSFER_AIRLINE)
            .partner("KRISFLYER", "2", "1").max(50000L).status(PARTIAL).src(HDFC_RG_PAGE)
            .notes("Official page: airmiles conversion is 'up to 0.5 airmiles' a point and the partner list sits on SmartBuy. "
                + "The 2:1 KrisFlyer ratio and the 50,000-point monthly transfer cap come from secondary sources. "
                + "Transfer fee: not found on an official source.").build());
        options.add(option(p, "transfer_flyingblue", "Transfer to Air France-KLM Flying Blue", RedemptionType.TRANSFER_AIRLINE)
            .partner("FLYING_BLUE", "2", "1").max(50000L).status(UNVERIFIED).src(HDFC_RG_PAGE)
            .notes("Ratio from secondary sources only; not confirmed on HDFC's official pages.").build());
        options.add(option(p, "transfer_maharaja", "Transfer to Air India Maharaja Club", RedemptionType.TRANSFER_AIRLINE)
            .partner("AIR_INDIA_MAHARAJA", "3", "1").max(50000L).status(UNVERIFIED).src(HDFC_RG_PAGE)
            .notes("3:1 reported by secondary sources (said to match Air India's own page); not confirmed on HDFC's official pages.").build());
    }

    /* ── HDFC MoneyBack+ ─────────────────────────────────────────────────────────────────── */

    private static void hdfcMoneyBackPlus(List<RewardProgram> programs, List<RewardRedemptionOption> options,
                                          List<RewardEarnRule> rules) {
        String p = "HDFC_MONEYBACK_PLUS";
        programs.add(program(p, "HDFC MoneyBack+ CashPoints", "CashPoints", "HDFC", "hdfc", "moneyback", null,
            null, false, true, 24, PARTIAL, HDFC_MB_PAGE,
            "At most 15,000 points per statement cycle (T&C). CashPoints lapse after 2 years (official page). "
                + "The official page and the T&C PDF disagree on the statement-credit rate (₹0.20 vs ₹0.25)."));

        rules.add(rule(p, "base_2026", "2 CashPoints per ₹200", RuleKind.BASE).ppb("2", "200").prio(1)
            .from(HDFC_REWARD_CHANGE).status(VERIFIED).src(HDFC_MB_PAGE)
            .notes("Official page: 2 CashPoints on every ₹200 on other spends (changes effective 15 May 2026).").build());
        rules.add(rule(p, "base_pre2026", "2 CashPoints per ₹150 (before 15 May 2026)", RuleKind.BASE).ppb("2", "150").prio(1)
            .to(HDFC_REWARD_CHANGE.minusDays(1)).status(PARTIAL).src(HDFC_MB_TNC)
            .notes("Earlier T&C PDF versions.").build());
        String tenX = "amazon,flipkart,swiggy,bigbasket,reliance smart";
        rules.add(rule(p, "merchant_10x_2026", "10X at Amazon, Flipkart, Swiggy, BigBasket, Reliance Smart SuperStore", RuleKind.ACCELERATED)
            .merchants(tenX).ppb("20", "200").cap(2500L, "HDFC_MB_10X", CapMode.BONUS_ONLY).prio(50)
            .from(HDFC_REWARD_CHANGE).status(PARTIAL).src(HDFC_MB_TNC)
            .notes("20 CashPoints per ₹200 on non-EMI spends at the five merchants; at most 2,500 CashPoints a month under "
                + "10X. The T&C do not say whether the base rate keeps earning past the cap; it is assumed to. "
                + "Spends routed through SmartBuy/PayZapp earn only the base rate. Matched by merchant terminal ID, "
                + "so a store HDFC cannot match earns the base rate.").build());
        rules.add(rule(p, "merchant_10x_pre2026", "10X at five merchants (before 15 May 2026)", RuleKind.ACCELERATED)
            .merchants(tenX).ppb("20", "150").cap(2500L, "HDFC_MB_10X", CapMode.BONUS_ONLY).prio(50)
            .to(HDFC_REWARD_CHANGE.minusDays(1)).status(PARTIAL).src(HDFC_MB_TNC).notes("Earlier T&C PDF versions.").build());
        rules.add(rule(p, "excl_fuel", "No points on fuel", RuleKind.EXCLUDED).category("Fuel").prio(100)
            .status(VERIFIED).src(HDFC_MB_TNC).build());
        rules.add(rule(p, "excl_rent", "No points on rent", RuleKind.EXCLUDED).category("Rent").prio(100)
            .status(VERIFIED).src(HDFC_MB_TNC).build());
        rules.add(rule(p, "excl_wallet_gift", "No points on wallet / gift / prepaid card loads or voucher purchases", RuleKind.EXCLUDED)
            .mcc("6540").merchants("wallet load,gift card,giftcard,prepaid card").prio(100).status(VERIFIED).src(HDFC_MB_TNC)
            .notes("MCC 6540 earns nothing even at the 10X merchants.").build());
        rules.add(rule(p, "excl_govt", "No points on government transactions", RuleKind.EXCLUDED)
            .merchants("government,govt,income tax,challan,municipal,passport").prio(100).status(PARTIAL).src(HDFC_MB_TNC)
            .notes("Excluded by the T&C; HDFC publishes no MCC list, so this matches by merchant words only.").build());

        options.add(option(p, "statement_credit", "Cashback against the statement", RedemptionType.STATEMENT_CREDIT).value("0.20")
            .min(2500L).max(3000L).status(PARTIAL).src(HDFC_MB_PAGE)
            .notes("Official page table: ₹0.20 a CashPoint; the T&C PDF says ₹0.25. ₹0.20 used. Minimum ₹500 of credit "
                + "(2,500 points). The page lists a 3,000-point monthly cap on redemptions without naming the route; it is "
                + "applied here. Redemption fee: not found on an official source.").build());
        options.add(option(p, "catalogue", "Product catalogue", RedemptionType.CATALOGUE).value("0.25")
            .status(VERIFIED).src(HDFC_MB_PAGE).notes("Up to ₹0.25 a CashPoint. Fee: not found on an official source.").build());
        options.add(option(p, "smartbuy_travel", "SmartBuy flights & hotels", RedemptionType.TRAVEL_PORTAL).value("0.25")
            .max(50000L).status(VERIFIED).src(HDFC_MB_PAGE)
            .notes("Up to ₹0.25 a CashPoint, up to 50% of the booking value, 50,000 CashPoints a month.").build());
        options.add(option(p, "airmiles", "Airmiles conversion (partner not named)", RedemptionType.TRANSFER_AIRLINE)
            .status(NOT_FOUND_ON_OFFICIAL_SOURCE).src(HDFC_MB_PAGE)
            .notes("The page lists 0.25 airmile per CashPoint but does not name the partner programmes, so it cannot be valued.").build());
    }

    /* ── IndusInd ────────────────────────────────────────────────────────────────────────── */

    private static final String IND_EXCLUDE = "nexxt,platinum,celesta,crest,indulge,eazydiner,jio,cred,avios,intermiles,duo,iconia,signature,pioneer,sovereign,epay,odyssey,voyage";

    private static void indusIndLegend(List<RewardProgram> programs, List<RewardRedemptionOption> options,
                                       List<RewardEarnRule> rules) {
        String p = "INDUSIND_LEGEND";
        programs.add(program(p, "IndusInd Legend Reward Points", "Reward Points", "IndusInd", "indusind", "legend", IND_EXCLUDE,
            "INDUSIND", false, false, null, PARTIAL, IND_LEGEND_PAGE,
            "Points do not expire while the account is live (official FAQ). 3,000 bonus points on ₹5 lakh spent in a year "
                + "(official page) is tracked as a milestone, not as part of the earn rate. Points on unpaid spends are reversed if the minimum due is missed (official notice)."));
        rules.add(rule(p, "base_weekday", "1 RP per ₹100 on weekdays", RuleKind.BASE).day("WEEKDAY").ppb("1", "100").prio(1)
            .status(VERIFIED).src(IND_LEGEND_PAGE)
            .notes("Whole ₹100 blocks only: ₹499 earns 4 points (official notice, 1 Apr 2025).").build());
        rules.add(rule(p, "base_weekend", "2 RP per ₹100 on weekends", RuleKind.BASE).day("WEEKEND").ppb("2", "100").prio(1)
            .status(VERIFIED).src(IND_LEGEND_PAGE).notes("Saturday and Sunday by swipe date.").build());
        rules.add(rule(p, "excl_fuel", "No points on fuel", RuleKind.EXCLUDED).category("Fuel").prio(100)
            .status(UNVERIFIED).src(IND_LEGEND_PAGE)
            .notes("Not stated on Legend's official page; IndusInd's Tiger page states fuel earns nothing, so it is assumed here. "
                + "Other exclusions (utilities, insurance, rent, government) are not found on Legend's official page.").build());

        options.add(cash(p, "cash_credit", "Cash credit against the bill (IndusMoments)", "0.50", 5000L, IND_LEGEND_CASH, VERIFIED,
            "1 RP = ₹0.50 from 1 Mar 2024; at most 5,000 RP a month; also at most 50% of the balance per redemption; ₹149 + GST per cash redemption from 1 Apr 2025."));
        options.add(option(p, "transfer_krisflyer", "Transfer to Singapore Airlines KrisFlyer", RedemptionType.TRANSFER_AIRLINE)
            .partner("KRISFLYER", "4", "1").min(500L).max(10000L).fee("100", GST).status(PARTIAL).src(IND_KRISFLYER)
            .notes("IndusInd's page gives 200 RP = 100 miles (2:1) for 'IndusInd Bank Credit Card' generally; the Legend-specific 4:1 "
                + "comes from secondary sources. Min 500, multiples of 100, 10,000 RP a month. ₹100 fee for non-cash redemptions "
                + "(MITC); whether GST applies is not stated.").build());
        options.add(option(p, "transfer_maharaja", "Transfer to Air India Maharaja Club", RedemptionType.TRANSFER_AIRLINE)
            .partner("AIR_INDIA_MAHARAJA", "4", "1").min(500L).max(25000L).fee("100", GST).status(PARTIAL).src(AI_INDUSIND)
            .notes("Air India's partner page lists Legend at 4:1; IndusInd's own page says 200 RP = 100 Maharaja Points. Monthly cap 25,000 RP.").build());
        options.add(option(p, "vouchers", "Vouchers (IndusMoments)", RedemptionType.VOUCHER)
            .status(NOT_FOUND_ON_OFFICIAL_SOURCE).src(IND_LEGEND_PAGE)
            .notes("Legend's official pages do not state a rupee value for voucher redemption.").build());
    }

    private static void indusIndTiger(List<RewardProgram> programs, List<RewardRedemptionOption> options,
                                      List<RewardEarnRule> rules) {
        String p = "INDUSIND_TIGER";
        programs.add(program(p, "IndusInd Tiger Reward Points", "Reward Points", "IndusInd", "indusind", "tiger", IND_EXCLUDE,
            "INDUSIND", true, false, 24, PARTIAL, IND_TIGER_PAGE,
            "Assumed when an IndusInd card's variant is unknown: it has the lowest cash value of the variants stored. "
                + "Points expire 24 months after accrual (Tiger MITC, 2023 version)."));
        String[][] slabs = {{"0", "100000", "1"}, {"100000", "250000", "2"}, {"250000", "500000", "4"}, {"500000", null, "6"}};
        for (int i = 0; i < slabs.length; i++) {
            RuleBuilder b = rule(p, "slab_" + (i + 1) + "x", slabs[i][2] + "X: " + slabs[i][2] + " RP per ₹100 (annual spend slab)", RuleKind.BASE)
                .ppb(slabs[i][2], "100").prio(1).slab(slabs[i][0], slabs[i][1]).status(VERIFIED).src(IND_TIGER_PAGE);
            if (i == 0) b.notes("Slabs by anniversary-year spend: up to ₹1 lakh 1X, ₹1-2.5 lakh 2X, ₹2.5-5 lakh 4X, above ₹5 lakh 6X; incremental spend in each slab.");
            rules.add(b.build());
        }
        rules.add(rule(p, "excl_fuel", "No points on fuel", RuleKind.EXCLUDED).category("Fuel").prio(100)
            .status(VERIFIED).src(IND_TIGER_PAGE).notes("Official page: fuel transactions do not accrue any reward points.").build());
        for (String cat : new String[]{"Utilities", "Insurance"}) {
            rules.add(rule(p, "flat_" + cat.toLowerCase(), cat + ": no slab multiplier (1 RP per ₹100)", RuleKind.ACCELERATED)
                .category(cat).ppb("1", "100").prio(60).status(PARTIAL).src(IND_TIGER_PAGE)
                .notes("Official page: accelerated points are not accrued on utility bills, insurance premiums, government, education, real estate and rent. It does not state the rate they do earn; the base 1 RP per ₹100 is assumed.").build());
        }
        rules.add(rule(p, "flat_rent", "Rent: no slab multiplier (1 RP per ₹100), 1% + GST fee", RuleKind.ACCELERATED)
            .category("Rent").ppb("1", "100").surcharge("1").prio(60).status(PARTIAL).src(IND_TIGER_PAGE)
            .notes("Rent payments carry a 1% + GST fee per transaction (Tiger MITC).").build());

        options.add(cash(p, "cash_credit", "Cash credit against the bill (IndusMoments)", "0.40", 5000L, IND_TIGER_CASH, VERIFIED,
            "1 RP = ₹0.40; at most 5,000 RP a month; at most 50% of the balance per redemption; ₹149 + GST per cash redemption from 1 Apr 2025."));
        options.add(option(p, "vouchers", "Vouchers (IndusMoments)", RedemptionType.VOUCHER).value("0.40")
            .min(500L).fee("100", GST).status(VERIFIED).src(IND_TIGER_PAGE)
            .notes("Official page: redeemable through IndusMoments at 1 RP = ₹0.40. ₹100 fee for non-cash redemptions (MITC); GST not stated.").build());
        options.add(option(p, "transfer_krisflyer", "Transfer to Singapore Airlines KrisFlyer", RedemptionType.TRANSFER_AIRLINE)
            .partner("KRISFLYER", "4", "1").min(500L).max(10000L).fee("100", GST).status(VERIFIED).src(IND_TIGER_PAGE)
            .notes("Official Tiger page: 4 Reward Points = 1 KrisFlyer mile.").build());
        options.add(option(p, "transfer_maharaja", "Transfer to Air India Maharaja Club", RedemptionType.TRANSFER_AIRLINE)
            .partner("AIR_INDIA_MAHARAJA", "1", "1").min(500L).max(25000L).fee("100", GST).status(PARTIAL).src(AI_INDUSIND)
            .notes("Air India's partner page lists Tiger at 1:1; IndusInd's own page says 200 RP = 100 Maharaja Points. A Maharaja Point has no assumed value, so this route is left out until you set one.").build());
    }

    private static void indusIndPinnacle(List<RewardProgram> programs, List<RewardRedemptionOption> options,
                                         List<RewardEarnRule> rules) {
        String p = "INDUSIND_PINNACLE";
        programs.add(program(p, "IndusInd Pinnacle Reward Points", "Reward Points", "IndusInd", "indusind", "pinnacle", IND_EXCLUDE,
            "INDUSIND", false, false, null, PARTIAL, IND_PINNACLE_TNC,
            "Earn rates and exclusions: not found on an official source, so no earn rules are stored and the ranking uses the catalog rate."));
        options.add(cash(p, "cash_credit", "Cash credit against the bill (IndusMoments)", "0.75", 7500L, IND_PINNACLE_CASH, VERIFIED,
            "1 RP = ₹0.75; at most 7,500 RP a month; at most 50% of the balance per redemption; minimum 500 RP; ₹149 + GST per cash redemption from 1 Apr 2025."));
        options.add(option(p, "transfer_krisflyer", "Transfer to Singapore Airlines KrisFlyer", RedemptionType.TRANSFER_AIRLINE)
            .partner("KRISFLYER", "2", "1").min(500L).max(10000L).fee("100", GST).status(PARTIAL).src(IND_KRISFLYER)
            .notes("2:1 matches IndusInd's generic 200 RP = 100 miles; the Pinnacle-specific ratio is from secondary sources.").build());
        options.add(option(p, "transfer_maharaja", "Transfer to Air India Maharaja Club", RedemptionType.TRANSFER_AIRLINE)
            .partner("AIR_INDIA_MAHARAJA", "2", "1").min(500L).max(25000L).fee("100", GST).status(VERIFIED).src(AI_INDUSIND)
            .notes("Air India's partner page lists Pinnacle at 2:1.").build());
    }

    private static RewardRedemptionOption cash(String p, String key, String label, String perPoint, long monthlyCap,
                                               String src, RewardDataStatus st, String note) {
        return option(p, key, label, RedemptionType.CASH_CREDIT).value(perPoint).min(500L).max(monthlyCap)
            .fraction("0.5").fee("149", GST).status(st).src(src).notes(note).build();
    }

    /* ── IDFC FIRST ──────────────────────────────────────────────────────────────────────── */

    private static void idfcFirst(List<RewardProgram> programs, List<RewardRedemptionOption> options,
                                  List<RewardEarnRule> rules) {
        String p = "IDFC_FIRST_REWARDS";
        programs.add(program(p, "IDFC FIRST Reward Points (Millennia / Classic / Select / Wealth)", "Reward Points", "IDFC FIRST",
            "idfc", "millennia,classic,select,wealth",
            "wow,power,swyp,hpcl,indigo,mayura,ashva,gaj,lic,digital,diamond,private",
            "IDFC", true, false, 24, PARTIAL, IDFC_REWARDS,
            "Earn rates are from the FIRST Wealth T&C (₹200 per block) and the rewards page; the block for Millennia, Classic and "
                + "Select is not confirmed on an official page. 1 reward point = ₹0.25 on every route (official). Points are valid "
                + "24 months (Wealth T&C)."));
        rules.add(rule(p, "base", "3 RP per ₹200 on eligible spends", RuleKind.BASE).ppb("3", "200").min("200").prio(1)
            .status(PARTIAL).src(IDFC_WEALTH_TNC)
            .notes("Wealth T&C: 3 RP on all eligible online and offline spends, earned per ₹200; transactions below ₹200 earn nothing.").build());
        rules.add(rule(p, "dining_travel", "10X on dining and travel", RuleKind.ACCELERATED)
            .category("Dining").mcc("5812-5814").ppb("10", "200").min("200").prio(40).status(PARTIAL).src(IDFC_WEALTH_TNC)
            .notes("Dining MCCs 5812, 5813, 5814 (Wealth T&C). 'Up to 10X' on the rewards page; thresholds for the card family are not confirmed.").build());
        rules.add(rule(p, "travel", "10X on travel", RuleKind.ACCELERATED)
            .category("Travel").mcc("3000-3350,3501-3853,7011,4511,4722,4723").ppb("10", "200").min("200").prio(40)
            .status(PARTIAL).src(IDFC_WEALTH_TNC)
            .notes("Travel MCCs per the Wealth T&C. A cab or train booking may not carry one of these MCCs and would then earn the base rate.").build());
        for (String cat : new String[]{"Utilities", "Insurance"}) {
            rules.add(rule(p, "low_" + cat.toLowerCase(), cat + ": 1 RP per ₹200", RuleKind.ACCELERATED).category(cat)
                .ppb("1", "200").min("200").prio(60).status(VERIFIED).src(IDFC_WEALTH_TNC)
                .notes("1 reward point on insurance, utilities, railway and FASTag.").build());
        }
        rules.add(rule(p, "excl_fuel", "No points on fuel", RuleKind.EXCLUDED).category("Fuel").prio(100)
            .status(VERIFIED).src(IDFC_REWARDS).notes("No reward points on fuel spends, EMI transactions or cash withdrawals.").build());

        options.add(option(p, "pay_with_points", "Pay with Rewards at checkout", RedemptionType.PAY_WITH_POINTS).value("0.25")
            .fee("99", GST).status(VERIFIED).src(IDFC_REWARDS)
            .notes("1 reward point = ₹0.25; ₹99 + GST per redemption transaction; no minimum.").build());
        options.add(option(p, "rewards_gallery_travel", "FIRST Rewards Gallery flights & hotels", RedemptionType.TRAVEL_PORTAL).value("0.25")
            .max(100000L).fee("99", GST).status(VERIFIED).src(IDFC_WEALTH_TNC)
            .notes("1 point = ₹0.25 on flights and hotels, up to 70% of the booking, 1,00,000 points a month. Some premium variants "
                + "redeem up to ₹1 a point on travel (official blog); not applied here because the card variant is unconfirmed. "
                + "No airline or hotel transfer partners found on an official source.").build());
    }

    /* ── Federal Bank ────────────────────────────────────────────────────────────────────── */

    private static void federal(List<RewardProgram> programs, List<RewardRedemptionOption> options,
                                List<RewardEarnRule> rules) {
        String[][] variants = {{"SIGNET", "Signet", "200", "true"}, {"IMPERIO", "Imperio", "150", "false"}, {"CELESTA", "Celesta", "100", "false"}};
        for (String[] v : variants) {
            String p = "FEDERAL_" + v[0];
            boolean def = Boolean.parseBoolean(v[3]);
            programs.add(program(p, "Federal Bank " + v[1] + " Reward Points", "Reward Points", "Federal Bank", "federal",
                v[1].toLowerCase(), "fi federal,scapia,onecard,one card,fi money", "FEDERAL", def, false, 36, VERIFIED, FED_MITC,
                def ? "Assumed when a Federal Bank card's variant is unknown: it earns the least of the three. Federal co-brands (Fi, Scapia, OneCard) are separate programmes and are not covered."
                    : "Federal's MITC (version of 19 Aug 2024). Points valid 36 months."));
            rules.add(rule(p, "base", "1 point per ₹" + v[2], RuleKind.BASE).ppb("1", v[2]).prio(1).status(VERIFIED).src(FED_MITC)
                .notes("MITC reward structure: Signet ₹200, Imperio ₹150, Celesta ₹100 per point.").build());
            rules.add(rule(p, "excl_fuel", "No points on fuel", RuleKind.EXCLUDED).category("Fuel").mcc("5541,5542,5172,7983")
                .prio(100).status(VERIFIED).src(FED_MITC).notes("MITC: fuel MCCs 5541, 7983, 5172, 5542 earn nothing (from 1 Jan 2024).").build());
            rules.add(rule(p, "excl_govt", "No points on government services", RuleKind.EXCLUDED)
                .mcc("9399,4784,9311,9222,9402,4011,9405,9211").prio(100).status(VERIFIED).src(FED_MITC).build());
            rules.add(rule(p, "excl_fininst", "No points on financial institutions / quasi cash", RuleKind.EXCLUDED)
                .mcc("6012,6051,6050").prio(100).status(VERIFIED).src(FED_MITC).notes("From 15 Jul 2024.").build());
            rules.add(rule(p, "excl_rent", "No points on rent", RuleKind.EXCLUDED).category("Rent").prio(100)
                .status(VERIFIED).src(FED_MITC).notes("From 1 Apr 2023.").build());
            rules.add(rule(p, "excl_wallet", "No points on e-wallet loads", RuleKind.EXCLUDED).mcc("6540")
                .merchants("wallet load,wallet top").prio(100).status(VERIFIED).src(FED_MITC).build());
            rules.add(rule(p, "insurance_cap", "Insurance: capped at 250 points a month", RuleKind.ACCELERATED)
                .category("Insurance").mcc("6300,5960").ppb("1", v[2]).cap(250L, "FED_INSURANCE", CapMode.TOTAL).prio(30)
                .status(VERIFIED).src(FED_MITC).notes("From 15 Jul 2024: insurance MCC 6300 and 5960 points capped at 250 per card per month.").build());

            options.add(option(p, "catalogue", "Federal Rewards catalogue & vouchers", RedemptionType.CATALOGUE).value("0.25")
                .fee("99", GST).status(VERIFIED).src(FED_MITC)
                .notes("MITC: each Federal Reward Point is valued at ₹0.25. ₹99 per redemption request; whether GST is added is not stated (assumed).").build());
            options.add(option(p, "cash_to_card", "Cash to the card account", RedemptionType.STATEMENT_CREDIT).value("0.10")
                .fee("99", GST).status(VERIFIED).src(FED_MITC)
                .notes("MITC, from 15 Jul 2024: redemption towards cash to the card account is 10 paise a point.").build());
        }
    }

    /* ── ICICI Bank ──────────────────────────────────────────────────────────────────────── */

    private static void icici(List<RewardProgram> programs, List<RewardRedemptionOption> options,
                              List<RewardEarnRule> rules) {
        String p = "ICICI_REWARDS";
        programs.add(program(p, "ICICI Bank Reward Points (Coral / Rubyx / Sapphiro / Expressions)", "Reward Points", "ICICI",
            "icici", "coral,rubyx,sapphiro,expressions,platinum",
            "amazon,makemytrip,emeralde,emirates,hpcl,adani,times,mmt", "ICICI", true, false, 36, PARTIAL, ICICI_RUBYX,
            "ICICI's MITC does not state a rupee value per reward point. ₹0.25 is the figure secondary sources quote from the Rubyx membership kit; "
                + "it is kept as UNVERIFIED and should be treated as an estimate. Earn rates are from Rubyx's official page and are assumed for the family."));
        rules.add(rule(p, "base", "2 RP per ₹100 on domestic spends", RuleKind.BASE).ppb("2", "100").prio(1)
            .status(PARTIAL).src(ICICI_RUBYX).notes("Rubyx page: 2 points per ₹100 domestic, 4 international. International spend is not modelled.").build());
        for (String cat : new String[]{"Utilities", "Insurance"}) {
            rules.add(rule(p, "low_" + cat.toLowerCase(), cat + ": 1 RP per ₹100", RuleKind.ACCELERATED).category(cat)
                .ppb("1", "100").prio(60).status(PARTIAL).src(ICICI_RUBYX).notes("Rubyx page: 1 point per ₹100 on utility and insurance.").build());
        }
        rules.add(rule(p, "excl_fuel", "No points on fuel", RuleKind.EXCLUDED).category("Fuel").prio(100)
            .status(VERIFIED).src(ICICI_RUBYX).notes("Rubyx FAQ: no reward points on fuel transactions.").build());
        rules.add(rule(p, "excl_rent_wallet", "No points on rent or wallet loads", RuleKind.EXCLUDED).category("Rent")
            .mcc("6540").merchants("wallet load").prio(100).status(UNVERIFIED).src(ICICI_MITC)
            .notes("Reported by secondary sources; not confirmed on the official pages read.").build());

        options.add(option(p, "statement_credit", "Cash / statement credit", RedemptionType.STATEMENT_CREDIT).value("0.25")
            .fee("99", GST).status(UNVERIFIED).src(ICICI_MITC)
            .notes("The ₹99 + GST redemption fee is in ICICI's MITC (2023 version). The ₹0.25 value is not in the MITC; "
                + "it is quoted from the Rubyx membership kit by secondary sources.").build());
        options.add(option(p, "catalogue", "Rewards catalogue & vouchers", RedemptionType.CATALOGUE)
            .fee("25", GST).status(NOT_FOUND_ON_OFFICIAL_SOURCE).src(ICICI_MITC)
            .notes("ICICI publishes no rupee value per point for catalogue or voucher redemption. ₹25 fee for catalogue-based cash redemptions (MITC 2023).").build());

        String a = "ICICI_AMAZON_PAY";
        programs.add(program(a, "Amazon Pay ICICI Cashback", "Amazon Pay balance", "ICICI", "icici", "amazon pay", null,
            null, false, true, null, PARTIAL, ICICI_MITC,
            "Cashback is credited as Amazon Pay balance, which only spends on Amazon. Earn rates are not stored; the catalog rate is used."));
        options.add(option(a, "amazon_pay_balance", "Amazon Pay balance", RedemptionType.VOUCHER).value("1.00")
            .status(PARTIAL).src(ICICI_MITC).notes("1 point = ₹1 of Amazon Pay balance (from the card's T&C as reported by a secondary source).").build());
    }

    /* ── Transfer partners ───────────────────────────────────────────────────────────────── */

    private static List<RewardTransferPartner> partners() {
        List<RewardTransferPartner> out = new ArrayList<>();
        out.add(partner("KRISFLYER", "Singapore Airlines KrisFlyer", "AIRLINE", "mile", "1.00",
            "Conservative planning assumption of about ₹1 per mile (Indian guides use roughly ₹0.8-1.2). Not issued by the airline or the bank; edit it to match the redemptions you would really make.",
            "https://cardadvisor.in/articles/singapore-airlines-krisflyer-india-guide"));
        out.add(partner("FLYING_BLUE", "Air France-KLM Flying Blue", "AIRLINE", "mile", "0.90",
            "Conservative planning assumption, slightly below KrisFlyer. Not a published figure.", null));
        out.add(partner("AIR_INDIA_MAHARAJA", "Air India Maharaja Club", "AIRLINE", "point", null,
            "PLACEHOLDER, no value: no defensible rupee value per Maharaja Point was found, so none is assumed. "
                + "Transfers to it are left out of every ranking until you set a value from the fares you would redeem against.", null));
        return out;
    }

    /* ── builders ────────────────────────────────────────────────────────────────────────── */

    private static RewardProgram program(String key, String name, String currency, String issuer, String issuerKw,
                                         String nameKw, String excludeKw, String group, boolean groupDefault,
                                         boolean cashbackLike, Integer expiry, RewardDataStatus status, String src,
                                         String notes) {
        return RewardProgram.builder().programKey(key).programName(name).currencyName(currency).issuer(issuer)
            .issuerKeywords(issuerKw).nameKeywords(nameKw).excludeKeywords(excludeKw).variantGroup(group)
            .groupDefault(groupDefault).cashbackLike(cashbackLike).expiryMonths(expiry).verificationStatus(status)
            .sourceUrl(src).lastVerifiedAt(READ_ON).notes(notes).dataSource("SEED").seedRevision(REVISION).active(true).build();
    }

    private static RewardTransferPartner partner(String key, String name, String kind, String unit, String inr,
                                                 String basis, String src) {
        return RewardTransferPartner.builder().partnerKey(key).partnerName(name).kind(kind).unitName(unit)
            .assumedInrPerUnit(inr == null ? null : new BigDecimal(inr)).placeholder(inr == null).estimate(true).valuationBasis(basis).sourceUrl(src)
            .lastReviewedAt(READ_ON).dataSource("SEED").seedRevision(REVISION).build();
    }

    private static RuleBuilder rule(String program, String key, String label, RuleKind kind) {
        return new RuleBuilder(program, key, label, kind);
    }

    private static OptionBuilder option(String program, String key, String label, RedemptionType type) {
        return new OptionBuilder(program, key, label, type);
    }

    private static final class RuleBuilder {
        private final RewardEarnRule.RewardEarnRuleBuilder b;

        RuleBuilder(String program, String key, String label, RuleKind kind) {
            b = RewardEarnRule.builder().programKey(program).ruleKey(key).label(label).ruleKind(kind)
                .channel("ANY").dayType("ANY").priority(10).lastVerifiedAt(READ_ON)
                .dataSource("SEED").seedRevision(REVISION).active(true);
        }
        RuleBuilder ppb(String points, String block) { b.pointsPerBlock(new BigDecimal(points)).blockAmount(new BigDecimal(block)); return this; }
        RuleBuilder prio(int p) { b.priority(p); return this; }
        RuleBuilder category(String c) { b.category(c); return this; }
        RuleBuilder merchants(String m) { b.merchantKeywords(m); return this; }
        RuleBuilder mcc(String m) { b.mccRanges(m); return this; }
        RuleBuilder min(String m) { b.minTxnAmount(new BigDecimal(m)); return this; }
        RuleBuilder day(String d) { b.dayType(d); return this; }
        RuleBuilder surcharge(String pct) { b.surchargePct(new BigDecimal(pct)); return this; }
        RuleBuilder slab(String from, String to) {
            b.annualSpendFrom(new BigDecimal(from)).annualSpendTo(to == null ? null : new BigDecimal(to)); return this;
        }
        RuleBuilder cap(Long points, String group, CapMode mode) { b.monthlyCapPoints(points).capGroup(group).capMode(mode); return this; }
        RuleBuilder from(LocalDate d) { b.effectiveFrom(d); return this; }
        RuleBuilder to(LocalDate d) { b.effectiveTo(d); return this; }
        RuleBuilder status(RewardDataStatus s) { b.verificationStatus(s); return this; }
        RuleBuilder src(String u) { b.sourceUrl(u); return this; }
        RuleBuilder notes(String n) { b.notes(n); return this; }
        RewardEarnRule build() { return b.build(); }
    }

    private static final class OptionBuilder {
        private final RewardRedemptionOption.RewardRedemptionOptionBuilder b;

        OptionBuilder(String program, String key, String label, RedemptionType type) {
            b = RewardRedemptionOption.builder().programKey(program).optionKey(key).label(label).optionType(type)
                .lastVerifiedAt(READ_ON).dataSource("SEED").seedRevision(REVISION).active(true);
        }
        OptionBuilder value(String v) { b.valuePerPoint(new BigDecimal(v)); return this; }
        OptionBuilder partner(String key, String pointsIn, String unitsOut) {
            b.partnerKey(key).pointsIn(new BigDecimal(pointsIn)).unitsOut(new BigDecimal(unitsOut)); return this;
        }
        OptionBuilder min(Long m) { b.minPoints(m); return this; }
        OptionBuilder max(Long m) { b.maxPointsPerMonth(m); return this; }
        OptionBuilder fraction(String f) { b.maxBalanceFraction(new BigDecimal(f)); return this; }
        OptionBuilder fee(String flat, BigDecimal gst) { b.feeFlat(new BigDecimal(flat)).feeGstRate(gst); return this; }
        OptionBuilder status(RewardDataStatus s) { b.verificationStatus(s); return this; }
        OptionBuilder src(String u) { b.sourceUrl(u); return this; }
        OptionBuilder notes(String n) { b.notes(n); return this; }
        RewardRedemptionOption build() { return b.build(); }
    }
}
