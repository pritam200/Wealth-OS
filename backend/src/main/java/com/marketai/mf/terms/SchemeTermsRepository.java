package com.marketai.mf.terms;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface SchemeTermsRepository extends JpaRepository<SchemeTerms, Long> {
    Optional<SchemeTerms> findByUserIdAndSchemeCode(Long userId, String schemeCode);
    List<SchemeTerms> findByUserId(Long userId);
}
