package com.marketai.ports;

import java.util.Optional;

/** The ISIN of a listed stock, from the instrument records, for matching it inside fund disclosures. */
public interface IsinDirectory {

    /** @param canonicalSymbol the NSE symbol without suffix, e.g. "HDFCBANK" */
    Optional<String> stockIsin(String canonicalSymbol);
}
