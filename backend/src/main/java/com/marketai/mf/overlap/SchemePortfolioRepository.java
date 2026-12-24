package com.marketai.mf.overlap;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

public interface SchemePortfolioRepository extends JpaRepository<SchemePortfolioRow, Long> {

    @Query("select max(r.asOf) from SchemePortfolioRow r where r.schemeCode = :code")
    Optional<LocalDate> latestAsOf(String code);

    List<SchemePortfolioRow> findBySchemeCodeAndAsOf(String schemeCode, LocalDate asOf);

    @Modifying
    @Query("delete from SchemePortfolioRow r where r.schemeCode = :code and r.asOf = :asOf")
    int deleteMonth(String code, LocalDate asOf);
}
