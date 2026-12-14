package com.marketai.mf.repository;

import com.marketai.mf.entity.MfNavHistory;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

public interface MfNavHistoryRepository extends JpaRepository<MfNavHistory, Long> {

    List<MfNavHistory> findBySchemeCodeOrderByDateAsc(String schemeCode);

    /** Most recent stored NAV for a scheme — the value that should back a holding's current price. */
    Optional<MfNavHistory> findTopBySchemeCodeOrderByDateDesc(String schemeCode);

    /** The two latest stored NAVs — what moved a fund's value since the previous one. */
    List<MfNavHistory> findTop2BySchemeCodeOrderByDateDesc(String schemeCode);

    List<MfNavHistory> findBySchemeCodeAndDateBetweenOrderByDateAsc(
            String schemeCode, LocalDate from, LocalDate to);

    /** The first NAV published on or after a date — a request made on a holiday is priced at the next published NAV. */
    Optional<MfNavHistory> findFirstBySchemeCodeAndDateGreaterThanEqualOrderByDateAsc(String schemeCode, LocalDate date);

    boolean existsBySchemeCodeAndDate(String schemeCode, LocalDate date);

    /**
     * Dates already stored for a scheme. A scheme's history is thousands of rows, so the
     * insert-only-what's-missing filter loads the date set once rather than issuing one
     * existsBy… query per candidate row.
     */
    @Query("SELECT h.date FROM MfNavHistory h WHERE h.schemeCode = :schemeCode")
    List<LocalDate> findDatesBySchemeCode(@Param("schemeCode") String schemeCode);

    long countBySchemeCode(String schemeCode);
}
