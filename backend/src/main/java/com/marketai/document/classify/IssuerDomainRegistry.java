package com.marketai.document.classify;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/**
 * Known issuer domains.
 *
 * <p>Matching is on the <em>registrable domain of the envelope address</em>, not a substring of
 * the From header. That distinction is the security value of this stage. The legacy parser
 * routing asks {@code containsIgnoreCase(from, "zerodha")} against the raw header, so a message
 * whose display name is {@code "Zerodha Alerts"} but whose address is attacker-controlled is
 * handed to the Zerodha parser and whatever it extracts flows toward the ledger.
 *
 * <p>An exact-or-subdomain match also refuses lookalikes: {@code notzerodha.com} and
 * {@code zerodha.com.evil.example} both fail against {@code zerodha.com}, where a substring
 * check passes both.
 *
 * <p>This registry is intentionally conservative — unknown domains abstain rather than guess,
 * and the later cascade stages still get their turn.
 */
public final class IssuerDomainRegistry {

    /** Registrable domain → canonical issuer name. Insertion order is not significant. */
    private static final Map<String, String> DOMAINS = new LinkedHashMap<>();

    private static void put(String issuer, String... domains) {
        for (String d : domains) DOMAINS.put(d, issuer);
    }

    static {
        // Brokers
        put("Zerodha",       "zerodha.com", "zerodha.net", "kite.trade");
        put("Groww",         "groww.in");
        put("Upstox",        "upstox.com");
        // Angel One trades under both its current brand domain and its legacy
        // Angel Broking domains (.com AND .in — a real 2026 sender audit found live mail
        // from angelbroking.in misclassified as impersonation because only .com was listed).
        put("Angel One",     "angelone.in", "angelbroking.com", "angelbroking.in");
        put("ICICI Direct",  "icicidirect.com");
        put("m.Stock",       "mstock.com");
        put("Dhan",          "dhan.co");

        // Registrars / MF infrastructure
        // camsonline.co.in is CAMS's own .co.in mail domain, distinct from camsonline.com —
        // both are genuine, and only listing one caused real CAMS mail to be flagged.
        put("CAMS",          "camsonline.com", "cams.com", "camsonline.co.in");
        put("KFintech",      "kfintech.com", "karvy.com");
        put("MF Central",    "mfcentral.com");

        // Depositories
        // cdslindia.co.in is the sender of the "Transactions In Your Demat Account" alerts.
        put("CDSL",          "cdslindia.com", "cdslindia.co.in");
        put("NSDL",          "nsdl.co.in", "nsdl.com");

        // Banks
        // hdfcbank.bank.in is HDFC's domain under RBI's .bank.in TLD — a genuine issuer domain,
        // not a lookalike; it was previously missing and caused real HDFC mail to be blocked.
        put("HDFC Bank",     "hdfcbank.com", "hdfcbank.net", "hdfcbank.bank.in", "hdfc.bank.in");
        // RBI's .bank.in TLD: banks now send alerts from <bank>.bank.in (e.g. alerts.sbi.bank.in).
        put("ICICI Bank",    "icicibank.com", "icici.bank.in", "icicibank.bank.in");
        put("Axis Bank",     "axisbank.com", "axis.bank.in");
        put("SBI",           "sbi.co.in", "onlinesbi.com", "sbicard.com", "sbi.bank.in");
        // kotaksecurities.com is Kotak's brokerage arm — already trusted by
        // ProviderPasswordRules for password derivation, but previously absent here, so the
        // system would derive a password for a domain it simultaneously flagged as an attacker.
        put("Kotak",         "kotak.com", "kotaksecurities.com");
        put("IDFC First",    "idfcfirstbank.com", "idfcfirst.bank.in", "idfcfirstbank.bank.in");
        put("Yes Bank",      "yesbank.in", "yes.bank.in");
        put("IndusInd Bank", "indusind.com", "indusind.bank.in");
        put("Kotak",         "kotak.bank.in");
        put("Federal Bank",  "federalbank.co.in", "federal.bank.in");
        put("Punjab National Bank", "pnb.bank.in", "pnbindia.in");
        put("Bank of Baroda", "bankofbaroda.in", "bankofbaroda.co.in", "bankofbaroda.bank.in", "bob.bank.in");
        put("Canara Bank",   "canarabank.com", "canarabank.bank.in", "canara.bank.in");
        put("Union Bank",    "unionbankofindia.co.in", "unionbank.bank.in");
        put("IDBI Bank",     "idbibank.in", "idbi.bank.in");
        put("AU Small Finance Bank", "aubank.in", "au.bank.in");
        put("RBL Bank",      "rblbank.com", "rbl.bank.in");
        put("Bandhan Bank",  "bandhanbank.com", "bandhan.bank.in");

        // Exchanges
        put("NSE",           "nse.co.in", "nseindia.com");
        put("BSE",           "bseindia.com");

        // Fund houses that write to investors directly (most mail comes through CAMS/KFintech)
        put("SBI Mutual Fund",       "sbimf.com");
        put("HDFC Mutual Fund",      "hdfcfund.com");
        put("ICICI Prudential AMC",  "icicipruamc.com", "icicipru.com");
        put("Axis Mutual Fund",      "axismf.com");
        put("Nippon India MF",       "nipponindiaim.com");
    }

    private IssuerDomainRegistry() {}

    /**
     * Resolves an issuer for a sender domain by exact or subdomain match.
     *
     * @param senderDomain lower-cased domain from {@link ClassificationCandidate#senderDomain()}
     */
    public static Optional<String> issuerFor(String senderDomain) {
        if (senderDomain == null || senderDomain.isBlank()) return Optional.empty();
        String d = senderDomain.toLowerCase();

        String exact = DOMAINS.get(d);
        if (exact != null) return Optional.of(exact);

        // Subdomain: mail.zerodha.com matches zerodha.com. The leading dot is what stops
        // notzerodha.com from matching.
        for (Map.Entry<String, String> e : DOMAINS.entrySet()) {
            if (d.endsWith("." + e.getKey())) return Optional.of(e.getValue());
        }
        return bankInDomain(d);
    }

    /**
     * RBI's {@code .bank.in} domain is open only to banks, so a mail from {@code <name>.bank.in}
     * (or a subdomain of it) is from a bank even when that bank is not listed above. It is named
     * after its label; a listed bank keeps the name it has in the table.
     */
    private static Optional<String> bankInDomain(String d) {
        if (!d.endsWith(".bank.in")) return Optional.empty();
        String[] labels = d.substring(0, d.length() - ".bank.in".length()).split("\\.");
        String name = labels[labels.length - 1];
        if (name.isBlank() || !name.matches("[a-z0-9-]+")) return Optional.empty();
        return Optional.of(Character.toUpperCase(name.charAt(0)) + name.substring(1) + " Bank");
    }

    public static boolean isKnown(String senderDomain) {
        return issuerFor(senderDomain).isPresent();
    }

    /** Every listed domain — the senders a sync fetches mail from. */
    public static java.util.Set<String> domains() {
        return java.util.Collections.unmodifiableSet(DOMAINS.keySet());
    }

    // The broker name a trade from each brokerage's mail is held under. m.Stock is Mirae Asset's
    // brokerage; "Kotak" covers the bank too, so only its securities domain names the broker.
    private static final Map<String, String> BROKERS = Map.of(
        "Zerodha", "Zerodha", "Groww", "Groww", "Upstox", "Upstox", "Angel One", "Angel One",
        "ICICI Direct", "ICICI Direct", "m.Stock", "Mirae Asset", "Dhan", "Dhan");

    /** The broker a sender's trades belong to, or empty for banks, depositories and fund houses. */
    public static Optional<String> brokerFor(String senderDomain) {
        if (senderDomain == null) return Optional.empty();
        String d = senderDomain.toLowerCase();
        if (d.equals("kotaksecurities.com") || d.endsWith(".kotaksecurities.com")) return Optional.of("Kotak Securities");
        return issuerFor(d).map(BROKERS::get);
    }

    static int size() { return DOMAINS.size(); }
}
