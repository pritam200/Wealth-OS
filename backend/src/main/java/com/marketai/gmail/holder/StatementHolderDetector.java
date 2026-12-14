package com.marketai.gmail.holder;

import com.marketai.identity.service.StatementPasswordRule;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Works out whose statement a locked document is from what its email shows, strongest evidence first:
 * <ol>
 *   <li>the person the email is addressed to ("Dear RUPESH KUMAR SINGH", "Thank you Uma Singh for ..."),</li>
 *   <li>the masked PAN some registrars put in the file name ("MQXXXXXX7N_..."), compared with the user's,</li>
 *   <li>the user's own full name written in the subject or body (a payment advice "... TO PRITAM KUMAR SINGH"),</li>
 *   <li>the account or folio ending the email names, against accounts the user excluded as someone else's,</li>
 *   <li>a sending address the user excluded,</li>
 *   <li>the account or folio ending, against the user's own accounts and confirmed folios.</li>
 * </ol>
 * The first that decides wins; a later one that disagrees is kept as evidence, never silently dropped.
 * Pure: everything about the user arrives in a {@link Profile}.
 */
public final class StatementHolderDetector {

    /**
     * @param userName        the name on the user's profile, or null
     * @param panMatches      compares a masked PAN with the user's own: empty when it cannot tell
     * @param ownTails        last digits of the user's own accounts and confirmed folios
     * @param familyTails     last digits of accounts the user's exclusions name as someone else's
     * @param excludedSenders excluded sending addresses (lower case) to the label the user gave them
     */
    public record Profile(String userName, Function<String, Optional<Boolean>> panMatches, Set<String> ownTails,
                          Set<String> familyTails, Map<String, String> excludedSenders) {
        public static Profile of(String userName) {
            return new Profile(userName, m -> Optional.empty(), Set.of(), Set.of(), Map.of());
        }
    }

    public record Input(String sender, String subject, String filename, String body) {}

    /**
     * @param addressee   the addressee's name, normalised (upper case, titles removed), or null
     * @param firstName   the holder's first name for display when not the user, or null
     * @param tailKind    "folio" or "acct" when the email names one
     * @param accountTail the visible last digits (up to 4) of that account or folio
     * @param panMask     the masked PAN from the file name, or null
     * @param evidence    why, in plain words, without any identifier beyond a last-4
     */
    public record Detection(HolderRole role, String addressee, String firstName, String tailKind, String accountTail,
                            String panMask, List<String> evidence) {}

    private static final Pattern SALUTATION = Pattern.compile("(?im)^[\\s|]*(?:dear|hello|hi)\\s+([^,\\n]{2,60}?)\\s*,");
    private static final Pattern THANKS = Pattern.compile(
        "(?i)thank\\s+you\\s+((?:mr|mrs|ms|dr)?\\.?\\s*[a-z][a-z.]*(?:\\s+[a-z][a-z.]*){1,4})\\s+for\\b");
    private static final Pattern FOLIO = Pattern.compile("(?i)folio\\s*(?:no\\.?|number)?\\s*[:\\-]?\\s*[x*\\u2022]*\\s*(\\d{3,})");
    private static final Pattern ACCOUNT = Pattern.compile(
        "(?i)(?:a/c|acct|account)\\s*(?:no\\.?|number)?\\s*(?:ending\\s*(?:with|in)?)?\\s*[:\\-]?\\s*[x*\\u2022]+\\s*(\\d{4})\\b");
    private static final Pattern FILE_ACCOUNT = Pattern.compile("(?i)^[x*]{4,}(\\d{4})[-_ .]");
    private static final Pattern FILE_PAN = Pattern.compile("^([A-Z]{2}[A-Z0-9]{6}[0-9][A-Z])_");

    private static final Set<String> TITLES = Set.of("MR", "MRS", "MS", "MISS", "DR", "SHRI", "SMT", "SRI", "MASTER", "M/S", "MX");
    private static final Set<String> GENERIC = Set.of("INVESTOR", "CUSTOMER", "SIR", "MADAM", "VALUED", "CLIENT", "MEMBER",
        "USER", "CARDHOLDER", "CARD", "UNITHOLDER", "UNIT", "HOLDER", "ACCOUNT", "TEAM", "APPLICANT", "SUBSCRIBER",
        "VALUABLE", "PATRON", "ALL", "FRIEND", "SHAREHOLDER", "VERY", "MUCH", "SO", "AGAIN", "KINDLY", "PARTNER");
    /** Words that never occur in a name: a phrase containing one ("for opting", "your request") is not an addressee. */
    private static final Set<String> NOT_A_NAME = Set.of("FOR", "YOUR", "THE", "US", "OUR", "AND", "WITH", "TO", "OF", "IN",
        "ON", "BY", "IS", "ARE", "THIS", "THAT", "WE", "YOU", "AN", "A");

    private StatementHolderDetector() {}

    public static Detection detect(Input in, Profile p) {
        List<String> evidence = new ArrayList<>();
        String body = in.body() == null ? "" : in.body();
        String subject = in.subject() == null ? "" : in.subject();
        String filename = in.filename() == null ? "" : in.filename();

        String addressee = addressee(body);
        String[] tail = tail(filename, subject, body);
        String tailKind = tail == null ? null : tail[0];
        String accountTail = tail == null ? null : tail[1];
        String panMask = panMask(filename);
        List<String> user = tokens(normalizeName(p.userName()));

        HolderRole role = null;
        String firstName = null;

        if (addressee != null) {
            firstName = display(addressee.split(" ")[0]);
            if (user.isEmpty()) {
                evidence.add("Addressed to " + firstName + "; the profile has no name to compare with");
            } else if (sameperson(tokens(addressee), user)) {
                role = HolderRole.SELF;
                firstName = null;
                evidence.add("Addressed to you by name");
            } else {
                role = HolderRole.FAMILY;
                evidence.add("Addressed to " + firstName + ", not to you");
            }
        }
        if (panMask != null) {
            Optional<Boolean> match = p.panMatches().apply(panMask);
            if (match.isPresent()) {
                HolderRole byPan = match.get() ? HolderRole.SELF : HolderRole.FAMILY;
                evidence.add(match.get() ? "The masked PAN in the file name matches yours" : "The masked PAN in the file name is not yours");
                if (role == null) role = byPan;
                else if (role != byPan) evidence.add("The file name's PAN disagrees with the addressee; the addressee is used");
            }
        }
        if (role == null && user.size() >= 2 && containsName(subject + " " + body, user)) {
            role = HolderRole.SELF;
            evidence.add("Your full name appears in the email");
        }
        boolean familyTail = accountTail != null && tailIn(accountTail, p.familyTails());
        boolean ownTail = accountTail != null && tailIn(accountTail, p.ownTails());
        String where = tailKind == null ? null : ("folio".equals(tailKind) ? "Folio" : "Account") + " ending " + accountTail;
        if (familyTail) {
            if (role == null) role = HolderRole.FAMILY;
            evidence.add(where + " is an account you excluded as someone else's");
        }
        String excludedLabel = excludedLabel(in.sender(), p.excludedSenders());
        if (excludedLabel != null) {
            if (role == null) role = HolderRole.FAMILY;
            evidence.add("Sent from an address you excluded" + (excludedLabel.isBlank() ? "" : " (" + excludedLabel + ")"));
        }
        if (ownTail) {
            if (role == null) role = HolderRole.SELF;
            evidence.add(where + " matches one of your own accounts or confirmed folios"
                + (role == HolderRole.FAMILY ? " — but the email's other evidence says it is not yours" : ""));
        }
        if (role == null) {
            role = HolderRole.UNKNOWN;
            evidence.add("Nothing in the email names the holder");
        }
        return new Detection(role, addressee, role == HolderRole.SELF ? null : firstName, tailKind, accountTail, panMask, List.copyOf(evidence));
    }

    /**
     * The key a saved password is stored under together with the sender: the same person's statements
     * from one sender share it, another holder's never do. Account-specific rules key on the account.
     * Null when nothing identifies the holder (the legacy, sender-only bucket).
     */
    public static String holderKey(Long userId, Detection d, StatementPasswordRule rule) {
        if (d == null) return null;
        boolean accountRule = rule == StatementPasswordRule.ACCOUNT_FIRST6 || rule == StatementPasswordRule.FOLIO_NUMBER;
        if (accountRule && d.accountTail() != null) return d.tailKind() + ":" + d.accountTail();
        if (d.addressee() != null) return "name:" + hash(userId, "name:" + d.addressee()).substring(0, 16);
        if (d.panMask() != null) return "pan:" + hash(userId, "pan:" + d.panMask()).substring(0, 16);
        if (d.accountTail() != null) return d.tailKind() + ":" + d.accountTail();
        return null;
    }

    /** A per-user hash of the addressee's normalised name, so two statements to the same person can be matched without storing the name. */
    public static String nameHash(Long userId, String normalizedName) {
        return normalizedName == null ? null : hash(userId, "name:" + normalizedName);
    }

    static String addressee(String body) {
        for (Pattern p : List.of(SALUTATION, THANKS)) {
            Matcher m = p.matcher(body);
            while (m.find()) {
                String name = normalizeName(m.group(1));
                if (name != null) return name;
            }
        }
        return null;
    }

    /** Upper case letters and single spaces, titles removed; null when nothing but generic words ("Investor", "Sir/ Madam") is left. */
    static String normalizeName(String raw) {
        if (raw == null) return null;
        String up = raw.toUpperCase(Locale.ROOT).replaceAll("[^A-Z/ ]", " ").replace("/", " ");
        List<String> kept = new ArrayList<>();
        boolean anySpecific = false;
        for (String t : up.trim().split("\\s+")) {
            if (t.isEmpty() || TITLES.contains(t)) continue;
            if (NOT_A_NAME.contains(t)) return null;
            kept.add(t);
            if (!GENERIC.contains(t)) anySpecific = true;
        }
        if (!anySpecific || kept.size() > 6) return null;
        return String.join(" ", kept);
    }

    private static List<String> tokens(String normalized) {
        return normalized == null ? List.of() : Arrays.asList(normalized.split(" "));
    }

    private static boolean sameperson(List<String> addressee, List<String> user) {
        if (addressee.equals(user)) return true;
        if (addressee.isEmpty() || user.isEmpty() || !addressee.get(0).equals(user.get(0))) return false;
        return addressee.size() == 1 || user.size() == 1 || addressee.get(addressee.size() - 1).equals(user.get(user.size() - 1));
    }

    private static boolean containsName(String text, List<String> user) {
        String norm = " " + text.toUpperCase(Locale.ROOT).replaceAll("[^A-Z]+", " ").trim() + " ";
        return norm.contains(" " + String.join(" ", user) + " ");
    }

    private static String[] tail(String filename, String subject, String body) {
        Matcher f = FILE_ACCOUNT.matcher(filename);
        if (f.find()) return new String[]{"acct", f.group(1)};
        for (String text : List.of(subject, body)) {
            Matcher folio = FOLIO.matcher(text);
            if (folio.find()) return new String[]{"folio", last4(folio.group(1))};
            Matcher acct = ACCOUNT.matcher(text);
            if (acct.find()) return new String[]{"acct", acct.group(1)};
        }
        return null;
    }

    private static String panMask(String filename) {
        Matcher m = FILE_PAN.matcher(filename);
        if (!m.find()) return null;
        String mask = m.group(1);
        return mask.chars().filter(c -> c == 'X').count() >= 4 ? mask : null;
    }

    private static boolean tailIn(String tail, Set<String> tails) {
        if (tails == null) return false;
        for (String t : tails) {
            if (t == null || t.isBlank()) continue;
            if (t.endsWith(tail) || tail.endsWith(t)) return true;
        }
        return false;
    }

    private static String excludedLabel(String sender, Map<String, String> excluded) {
        if (sender == null || excluded == null || excluded.isEmpty()) return null;
        String s = sender.toLowerCase(Locale.ROOT);
        for (Map.Entry<String, String> e : excluded.entrySet()) {
            if (e.getKey() != null && e.getKey().contains("@") && s.contains(e.getKey())) return e.getValue() == null ? "" : e.getValue();
        }
        return null;
    }

    private static String last4(String digits) {
        return digits.length() > 4 ? digits.substring(digits.length() - 4) : digits;
    }

    private static String display(String token) {
        if (token == null || token.isEmpty()) return null;
        return token.charAt(0) + token.substring(1).toLowerCase(Locale.ROOT);
    }

    private static String hash(Long userId, String value) {
        try {
            byte[] d = MessageDigest.getInstance("SHA-256").digest(("holder:" + userId + ":" + value).getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(64);
            for (byte b : d) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
