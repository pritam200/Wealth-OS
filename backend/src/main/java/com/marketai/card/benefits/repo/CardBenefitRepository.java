package com.marketai.card.benefits.repo;

import com.marketai.card.benefits.domain.CardBenefit;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Collection;
import java.util.List;

public interface CardBenefitRepository extends JpaRepository<CardBenefit, Long> {
    List<CardBenefit> findByProductKey(String productKey);
    List<CardBenefit> findByProductKeyInOrderByProductKeyAscBenefitCategoryAscBenefitNameAsc(Collection<String> productKeys);
    boolean existsByProductKeyAndRemovedAtIsNull(String productKey);
}
