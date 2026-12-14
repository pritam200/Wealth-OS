package com.marketai.card.benefits.repo;

import com.marketai.card.benefits.domain.CardBenefitSource;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface CardBenefitSourceRepository extends JpaRepository<CardBenefitSource, Long> {
    Optional<CardBenefitSource> findByUrl(String url);
    List<CardBenefitSource> findByIssuerIgnoreCaseAndEnabledTrue(String issuer);
    List<CardBenefitSource> findAllByOrderByIssuerAscProductKeyAscIdAsc();
}
