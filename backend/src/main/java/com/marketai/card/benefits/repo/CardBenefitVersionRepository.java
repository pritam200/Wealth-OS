package com.marketai.card.benefits.repo;

import com.marketai.card.benefits.domain.CardBenefitVersion;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Collection;
import java.util.List;

public interface CardBenefitVersionRepository extends JpaRepository<CardBenefitVersion, Long> {
    List<CardBenefitVersion> findByProductKeyInOrderByCreatedAtDesc(Collection<String> productKeys, Pageable page);
    List<CardBenefitVersion> findByBenefitIdOrderByCreatedAtDesc(Long benefitId);
    List<CardBenefitVersion> findByRunId(Long runId);
}
