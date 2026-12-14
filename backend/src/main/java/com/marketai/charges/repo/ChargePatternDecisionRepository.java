package com.marketai.charges.repo;

import com.marketai.charges.domain.ChargePatternDecision;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface ChargePatternDecisionRepository extends JpaRepository<ChargePatternDecision, Long> {
    List<ChargePatternDecision> findByUserId(Long userId);
    Optional<ChargePatternDecision> findByUserIdAndPatternKey(Long userId, String patternKey);
}
