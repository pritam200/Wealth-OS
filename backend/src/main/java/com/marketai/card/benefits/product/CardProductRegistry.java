package com.marketai.card.benefits.product;

import com.marketai.card.benefits.domain.DocumentKind;
import com.marketai.card.benefits.domain.SourceFormat;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

import static com.marketai.card.benefits.domain.DocumentKind.*;
import static com.marketai.card.benefits.domain.SourceFormat.*;

/**
 * The products and official sources the refresh starts with. Products are code; sources are only
 * seeds — once in the database they are edited through the API, and the seeder never overwrites an
 * edited row.
 *
 * <p>Only URLs on each issuer's own domain appear here. A seed is {@code verified} only when the URL
 * was read from the bank's own site by an earlier research pass (IndusInd, HDFC MoneyBack+, IDFC
 * FIRST, ICICI). A source that is not verified is a placeholder: the refresh never requests it, so
 * a guessed address is never fetched. Federal Bank and HDFC Regalia Gold have no researched URLs
 * yet and stay placeholders until an admin verifies a real one through the sources API.
 */
public final class CardProductRegistry {

    private CardProductRegistry() {}

    public static final String HDFC = "HDFC";
    public static final String INDUSIND = "INDUSIND";
    public static final String IDFC_FIRST = "IDFC_FIRST";
    public static final String FEDERAL = "FEDERAL";
    public static final String ICICI = "ICICI";

    /** Issuer key to the words that identify it in a saved card's name or issuer. */
    public static final Map<String, List<String>> ISSUER_WORDS = Map.of(
        HDFC, List.of("hdfc"),
        INDUSIND, List.of("indusind", "indus ind"),
        IDFC_FIRST, List.of("idfc"),
        FEDERAL, List.of("federal"),
        ICICI, List.of("icici"));

    public static final Map<String, String> ISSUER_DOMAINS = Map.of(
        HDFC, "hdfc.bank.in",
        INDUSIND, "indusind.bank.in",
        IDFC_FIRST, "idfcfirst.bank.in",
        FEDERAL, "federalbank.co.in",
        ICICI, "icici.bank.in");

    public static final List<CardProduct> PRODUCTS = List.of(
        new CardProduct("HDFC_REGALIA_GOLD", HDFC, "HDFC Regalia Gold", "Regalia Gold", List.of("regalia", "gold")),
        new CardProduct("HDFC_MONEYBACK_PLUS", HDFC, "HDFC MoneyBack+", "MoneyBack+", List.of("moneyback")),

        new CardProduct("INDUSIND_LEGEND", INDUSIND, "IndusInd Legend", "Legend", List.of("legend")),
        new CardProduct("INDUSIND_TIGER", INDUSIND, "IndusInd Tiger", "Tiger", List.of("tiger")),
        new CardProduct("INDUSIND_PINNACLE", INDUSIND, "IndusInd Pinnacle", "Pinnacle", List.of("pinnacle")),

        new CardProduct("IDFC_FIRST_WEALTH", IDFC_FIRST, "IDFC FIRST Wealth", "Wealth", List.of("wealth")),
        new CardProduct("IDFC_FIRST_SELECT", IDFC_FIRST, "IDFC FIRST Select", "Select", List.of("select")),
        new CardProduct("IDFC_FIRST_CLASSIC", IDFC_FIRST, "IDFC FIRST Classic", "Classic", List.of("classic")),
        new CardProduct("IDFC_FIRST_MILLENNIA", IDFC_FIRST, "IDFC FIRST Millennia", "Millennia", List.of("millennia")),

        new CardProduct("FEDERAL_SIGNET", FEDERAL, "Federal Bank Signet", "Signet", List.of("signet")),
        new CardProduct("FEDERAL_CELESTA", FEDERAL, "Federal Bank Celesta", "Celesta", List.of("celesta")),
        new CardProduct("FEDERAL_IMPERIO", FEDERAL, "Federal Bank Imperio", "Imperio", List.of("imperio")),

        new CardProduct("ICICI_CORAL", ICICI, "ICICI Coral", "Coral", List.of("coral")),
        new CardProduct("ICICI_SAPPHIRO", ICICI, "ICICI Sapphiro", "Sapphiro", List.of("sapphiro")),
        new CardProduct("ICICI_RUBYX", ICICI, "ICICI Rubyx", "Rubyx", List.of("rubyx")),
        new CardProduct("ICICI_AMAZON_PAY", ICICI, "ICICI Amazon Pay", "Amazon Pay", List.of("amazon")));

    private static final String IIB = "https://www.indusind.bank.in";
    private static final String HDFC_SITE = "https://www.hdfc.bank.in";
    private static final String HDFC_DAM = HDFC_SITE + "/content/dam/hdfcbankpws/in/en/personal-banking/discover-products/cards/credit-cards/";
    private static final String IDFC_SITE = "https://www.idfcfirst.bank.in";
    private static final String IDFC_PDF = IDFC_SITE + "/content/dam/idfcfirstbank/pdf/";
    private static final String ICICI_SITE = "https://www.icici.bank.in";
    private static final String ICICI_CC = ICICI_SITE + "/personal-banking/cards/credit-card/";
    private static final String ICICI_PDF = ICICI_SITE + "/content/dam/icicibank/india/managed-assets/revamp-page-images/docs/pdf/";

    private static final String FED = "https://www.federalbank.co.in/";

    public static final List<SourceSeed> SOURCE_SEEDS = List.of(
        // IndusInd: URLs supplied as known good.
        seed(INDUSIND, "INDUSIND_LEGEND", PRODUCT_PAGE, HTML, "IndusInd Legend product page",
            IIB + "/in/en/personal/cards/credit-card/legend-credit-card.html", true),
        seed(INDUSIND, "INDUSIND_TIGER", PRODUCT_PAGE, HTML, "IndusInd Tiger product page",
            IIB + "/in/en/personal/cards/credit-card/tiger-credit-card.html", true),
        seed(INDUSIND, "INDUSIND_PINNACLE", PRODUCT_PAGE, HTML, "IndusInd Pinnacle product page",
            IIB + "/in/en/personal/cards/credit-card/pinnacle-world-credit-card.html", true),
        seed(INDUSIND, null, IMPORTANT_UPDATES, HTML, "IndusInd credit card important updates",
            IIB + "/in/en/personal/credit-card-related/important-updates.html", true),
        seed(INDUSIND, null, MITC, PDF, "IndusInd premium cards MITC",
            IIB + "/content/dam/indusind-corporate/credit-cards/MITC_Premium.pdf", true),
        seed(INDUSIND, null, TERMS, PDF, "IndusInd lounge terms and conditions",
            IIB + "/content/dam/indusind-corporate/Other/Lounge-Terms-and-Conditions.pdf", true),
        seed(INDUSIND, null, TERMS, PDF, "IndusInd golf terms and conditions",
            IIB + "/content/dam/indusind-corporate/Other/Golf-T-C-doc.pdf", true),

        // HDFC MoneyBack+: read from hdfc.bank.in by an earlier research pass.
        seed(HDFC, "HDFC_MONEYBACK_PLUS", PRODUCT_PAGE, HTML, "HDFC MoneyBack+ product page",
            HDFC_SITE + "/credit-cards/moneyback-plus-credit-card", true),
        seed(HDFC, "HDFC_MONEYBACK_PLUS", TERMS, PDF, "HDFC MoneyBack+ T&C (15 May 2026)",
            HDFC_DAM + "moneyback-plus-credit-card/pdf/MBPlus-TnCs.pdf", true),
        seed(HDFC, "HDFC_MONEYBACK_PLUS", TERMS, PDF, "HDFC MoneyBack+ quarterly spends milestone programme (06 Feb 2026)",
            HDFC_DAM + "millennia-credit-card/pdf/quarterly-spends-milestone-program-mb.pdf", true),
        seed(HDFC, null, MITC, PDF, "HDFC credit cards MITC v4.25 (21 Dec 2026)",
            HDFC_DAM + "personal-mitc/mitc-in-english.pdf", true),
        // Named as official but not found in the research output, so not verified yet.
        seed(HDFC, "HDFC_MONEYBACK_PLUS", TERMS, HTML, "HDFC MoneyBack+ fees and charges page",
            HDFC_SITE + "/credit-cards/moneyback-plus-credit-card/fees-and-charges", false),
        // HDFC Regalia Gold: read from hdfc.bank.in on 24 Dec 2026.
        seed(HDFC, "HDFC_REGALIA_GOLD", PRODUCT_PAGE, HTML, "HDFC Regalia Gold product page",
            HDFC_SITE + "/credit-cards/regalia-gold-credit-card", true),
        seed(HDFC, "HDFC_REGALIA_GOLD", TERMS, PDF, "HDFC Regalia Gold milestone and welcome benefit T&C",
            HDFC_DAM + "regalia-gold-credit-card/terms-and-conditions.pdf", true),
        seed(HDFC, "HDFC_REGALIA_GOLD", TERMS, PDF, "HDFC Regalia Gold Boarding Edge and lounge T&C",
            HDFC_DAM + "regalia-gold-credit-card/pdfs/regalia-gold-travel-edge-tnc.pdf", true),
        seed(HDFC, "HDFC_REGALIA_GOLD", TERMS, PDF, "HDFC Regalia Gold reward points redemption through SmartBuy",
            HDFC_DAM + "regalia-gold-credit-card/reward-points-redemption-through-smartbuy.pdf", true),

        // IDFC FIRST: read from idfcfirst.bank.in by an earlier research pass.
        seed(IDFC_FIRST, "IDFC_FIRST_WEALTH", PRODUCT_PAGE, HTML, "IDFC FIRST Wealth product page",
            IDFC_SITE + "/credit-card/wealth", true),
        seed(IDFC_FIRST, "IDFC_FIRST_SELECT", PRODUCT_PAGE, HTML, "IDFC FIRST Select product page",
            IDFC_SITE + "/credit-card/select", true),
        seed(IDFC_FIRST, "IDFC_FIRST_CLASSIC", PRODUCT_PAGE, HTML, "IDFC FIRST Classic product page",
            IDFC_SITE + "/credit-card/classic", true),
        seed(IDFC_FIRST, "IDFC_FIRST_MILLENNIA", PRODUCT_PAGE, HTML, "IDFC FIRST Millennia product page",
            IDFC_SITE + "/credit-card/millennia", true),
        seed(IDFC_FIRST, null, OTHER, HTML, "IDFC FIRST credit cards overview page",
            IDFC_SITE + "/credit-card", true),
        seed(IDFC_FIRST, null, OTHER, HTML, "IDFC FIRST rewards points page",
            IDFC_SITE + "/credit-card/benefits/rewards-points", true),
        seed(IDFC_FIRST, null, MITC, PDF, "IDFC FIRST credit cards MITC (MITC-Document-Customer.pdf)",
            IDFC_PDF + "credit-card/MITC-Document-Customer.pdf", true),
        seed(IDFC_FIRST, "IDFC_FIRST_WEALTH", TERMS, PDF, "IDFC FIRST Wealth privileges (FIRST-Wealth-Privileges.pdf)",
            IDFC_PDF + "credit-card/FIRST-Wealth-Privileges.pdf", true),
        seed(IDFC_FIRST, null, TERMS, PDF, "IDFC FIRST insurance privileges (24-06-24 V2)",
            IDFC_PDF + "Insurance-Privileges-Documents-24-06-24-V2.pdf", true),
        seed(IDFC_FIRST, null, IMPORTANT_UPDATES, PDF, "IDFC FIRST credit card communication (13 Sep 2026)",
            IDFC_PDF + "credit-card/Credit-Card-Communication-13-Sep-26.pdf", true),

        // Federal Bank: no researched URLs (the only capture was a bot-check page). Placeholders, never requested.
        seed(FEDERAL, "FEDERAL_SIGNET", PRODUCT_PAGE, HTML, "Federal Bank Signet product page (unverified placeholder)",
            FED + "signet-credit-card", false),
        seed(FEDERAL, "FEDERAL_CELESTA", PRODUCT_PAGE, HTML, "Federal Bank Celesta product page (unverified placeholder)",
            FED + "celesta-credit-card", false),
        seed(FEDERAL, "FEDERAL_IMPERIO", PRODUCT_PAGE, HTML, "Federal Bank Imperio product page (unverified placeholder)",
            FED + "imperio-credit-card", false),

        // ICICI: product pages and the MITC / lounge-list PDFs read from icici.bank.in by an earlier research pass.
        seed(ICICI, "ICICI_CORAL", PRODUCT_PAGE, HTML, "ICICI Coral product page",
            ICICI_CC + "coral-credit-card", true),
        seed(ICICI, "ICICI_SAPPHIRO", PRODUCT_PAGE, HTML, "ICICI Sapphiro product page",
            ICICI_CC + "sapphiro-card", true),
        seed(ICICI, "ICICI_RUBYX", PRODUCT_PAGE, HTML, "ICICI Rubyx product page",
            ICICI_CC + "rubyx-credit-card", true),
        seed(ICICI, "ICICI_AMAZON_PAY", PRODUCT_PAGE, HTML, "ICICI Amazon Pay product page",
            ICICI_CC + "amazon-pay-credit-card", true),
        seed(ICICI, null, OTHER, HTML, "ICICI credit cards listing page",
            ICICI_SITE + "/personal-banking/cards/credit-card", true),
        seed(ICICI, null, MITC, PDF, "ICICI credit cards MITC (mitc_cc.pdf, updated 4 Dec 2026)",
            ICICI_PDF + "mitc_cc.pdf", true),
        seed(ICICI, "ICICI_AMAZON_PAY", MITC, PDF, "ICICI Amazon Pay MITC (mitc-cc-gk-t.pdf, 10 Jul 2026)",
            ICICI_PDF + "mitc-cc-gk-t.pdf", true),
        seed(ICICI, null, TERMS, PDF, "ICICI domestic airport lounge list (domestic_consolidated_lounge_list-1.pdf)",
            ICICI_PDF + "domestic_consolidated_lounge_list-1.pdf", true));

    /**
     * Addresses an earlier version of this registry guessed and never confirmed. The seeder removes
     * (or, if somehow used, disables) such a row so no guessed address stays in the sources table.
     */
    public static final List<String> RETIRED_GUESSED_URLS = List.of(
        "https://www.hdfcbank.com/personal/pay/cards/credit-cards/moneyback-plus",
        "https://www.hdfcbank.com/personal/pay/cards/credit-cards/regalia-gold-credit-card",
        "https://www.idfcfirstbank.com/credit-card/wealth-credit-card",
        "https://www.idfcfirstbank.com/credit-card/select-credit-card",
        "https://www.idfcfirstbank.com/credit-card/classic-credit-card",
        "https://www.idfcfirstbank.com/credit-card/millennia-credit-card",
        "https://www.icicibank.com/personal-banking/cards/credit-card/coral-credit-card",
        "https://www.icicibank.com/personal-banking/cards/credit-card/sapphiro-credit-card",
        "https://www.icicibank.com/personal-banking/cards/credit-card/rubyx-credit-card",
        "https://www.icicibank.com/personal-banking/cards/credit-card/amazon-pay-credit-card");

    private static SourceSeed seed(String issuer, String productKey, DocumentKind kind, SourceFormat format,
                                   String label, String url, boolean verified) {
        return new SourceSeed(issuer, productKey, kind, format, label, url, ISSUER_DOMAINS.get(issuer), verified);
    }



    private static final Map<String, CardProduct> BY_KEY =
        PRODUCTS.stream().collect(Collectors.toUnmodifiableMap(CardProduct::key, p -> p));

    public static Optional<CardProduct> byKey(String key) {
        return Optional.ofNullable(key == null ? null : BY_KEY.get(key.toUpperCase(Locale.ROOT)));
    }

    public static List<CardProduct> forIssuer(String issuer) {
        return PRODUCTS.stream().filter(p -> p.issuer().equals(issuer)).toList();
    }
}
