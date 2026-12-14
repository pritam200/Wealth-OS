package com.marketai.mf.service;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Folios the user has confirmed are theirs although no statement for them was imported. A redemption
 * from such a folio is real: it is booked against an assumed opening position instead of being closed
 * as "not your holding". Matched by the folio's trailing digits, so the masked form an email prints
 * ("XXXXX4720") and the full number agree. Nothing else about the sender checks is relaxed.
 *
 * <p>An entry may name the fund house it belongs to ({@code 4720:SBI}): four trailing digits repeat across
 * fund houses, and a family member's folio at another house must never be read as the user's. An entry
 * without a house matches any scheme.
 */
@Component
public class ConfirmedFolios {

    private record Entry(String suffix, String house) { }

    private final List<Entry> entries;

    public ConfirmedFolios(@Value("${app.mf.own-folio-suffixes:}") String configured) {
        List<Entry> parsed = new ArrayList<>();
        if (configured != null) {
            for (String token : configured.split("[,\\s]+")) {
                String[] parts = token.split(":", 2);
                String suffix = parts[0].replaceAll("[^0-9A-Za-z]", "");
                if (suffix.length() < 4) continue;
                String house = parts.length > 1 ? parts[1].trim().toLowerCase(Locale.ROOT) : "";
                parsed.add(new Entry(suffix, house));
            }
        }
        this.entries = List.copyOf(parsed);
    }

    /** Whether the folio is confirmed for some fund house. Use {@link #matches(String, String)} wherever the scheme is known. */
    public boolean matches(String folio) {
        String f = bare(folio);
        if (f == null) return false;
        for (Entry e : entries) if (f.endsWith(e.suffix())) return true;
        return false;
    }

    /** Whether the folio is confirmed as the user's at the house the scheme belongs to. */
    public boolean matches(String folio, String fundName) {
        String f = bare(folio);
        if (f == null) return false;
        String firstWord = fundName == null ? "" : fundName.trim().split("\\s+")[0].toLowerCase(Locale.ROOT);
        for (Entry e : entries) {
            if (!f.endsWith(e.suffix())) continue;
            if (e.house().isEmpty() || e.house().equals(firstWord)) return true;
        }
        return false;
    }

    public boolean any() { return !entries.isEmpty(); }

    /** The confirmed trailing digits, without their fund houses. */
    public List<String> suffixes() { return entries.stream().map(Entry::suffix).toList(); }

    private String bare(String folio) {
        if (folio == null || entries.isEmpty()) return null;
        int slash = folio.indexOf('/');
        return (slash > 0 ? folio.substring(0, slash) : folio).replaceAll("[^0-9A-Za-z]", "");
    }
}
