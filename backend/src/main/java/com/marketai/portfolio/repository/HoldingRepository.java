package com.marketai.portfolio.repository;

import com.marketai.portfolio.entity.Holding;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface HoldingRepository extends JpaRepository<Holding, Long> {
    /** Every holding in the portfolio, including closed (fully sold, zero-unit) positions. */
    List<Holding> findByPortfolioId(Long portfolioId);

    List<Holding> findByPortfolioIdAndQuantityGreaterThan(Long portfolioId, java.math.BigDecimal quantity);

    /** Positions still held. A fully sold holding is kept at zero units so its trade history
     *  survives; anything that values, lists or advises on positions reads this instead. */
    default List<Holding> findOpenByPortfolioId(Long portfolioId) {
        return findByPortfolioIdAndQuantityGreaterThan(portfolioId, java.math.BigDecimal.ZERO);
    }
    Optional<Holding> findByPortfolioIdAndSymbol(Long portfolioId, String symbol);

    List<Holding> findByPortfolioIdAndIsinIgnoreCase(Long portfolioId, String isin);

    /**
     * Loads a holding only if it really sits in the given portfolio. Callers that have already
     * ownership-checked the portfolio must use this instead of {@code findById}: a raw id lookup
     * lets a request pair its own portfolio id with someone else's holding id, and the write then
     * lands on that other user's position.
     */
    Optional<Holding> findByIdAndPortfolioId(Long id, Long portfolioId);

    /** Every AMFI scheme code linked by any user — the work list for the nightly NAV refresh. */
    @Query("SELECT DISTINCT h.amfiSchemeCode FROM Holding h WHERE h.amfiSchemeCode IS NOT NULL")
    List<String> findDistinctAmfiSchemeCodes();

    /** MF holdings not yet linked to an AMFI scheme code. */
    @Query("SELECT h FROM Holding h WHERE h.amfiSchemeCode IS NULL AND h.symbol LIKE '%.MF'")
    List<Holding> findUnlinkedMfHoldings();

    /** MF holdings linked to a scheme code that also carry an ISIN, which can confirm or correct it. */
    @Query("SELECT h FROM Holding h WHERE h.amfiSchemeCode IS NOT NULL AND h.isin IS NOT NULL AND h.symbol LIKE '%.MF'")
    List<Holding> findLinkedMfHoldingsWithIsin();

    /** Every holding linked to a given AMFI scheme code, across all users — for NAV write-back. */
    List<Holding> findByAmfiSchemeCode(String amfiSchemeCode);

    /** The symbols any holding carries for an ISIN — an ISIN names one security, so this resolves a document's ISIN to its ticker. */
    @Query("SELECT DISTINCT h.symbol FROM Holding h WHERE h.isin IS NOT NULL AND UPPER(h.isin) = UPPER(:isin) AND h.symbol NOT LIKE '%.MF'")
    List<String> findEquitySymbolsByIsin(@Param("isin") String isin);

    /** A user's holdings for a given MF folio — used to match a CAS statement's closing balance
     *  back to the holding it's asserting a unit count for. */
    @Query("SELECT h FROM Holding h WHERE h.portfolio.user.id = :userId AND h.folio = :folio")
    List<Holding> findByUserIdAndFolio(@Param("userId") Long userId, @Param("folio") String folio);

    /** A user's holdings linked to a given AMFI scheme code — the fallback match when the CAS
     *  statement's folio isn't itself recorded on the holding. */
    @Query("SELECT h FROM Holding h WHERE h.portfolio.user.id = :userId AND h.amfiSchemeCode = :schemeCode")
    List<Holding> findByUserIdAndAmfiSchemeCode(@Param("userId") Long userId, @Param("schemeCode") String schemeCode);

    /** The user's open holdings with their portfolio loaded, for choosing what counts toward a goal. */
    @Query("SELECT h FROM Holding h JOIN FETCH h.portfolio p WHERE p.user.id = :userId AND h.quantity > 0 ORDER BY p.name, h.name")
    List<Holding> findOpenByUserIdWithPortfolio(@Param("userId") Long userId);
}
