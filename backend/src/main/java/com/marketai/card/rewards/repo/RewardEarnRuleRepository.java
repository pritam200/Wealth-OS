package com.marketai.card.rewards.repo;

import com.marketai.card.rewards.domain.RewardEarnRule;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface RewardEarnRuleRepository extends JpaRepository<RewardEarnRule, Long> {
    List<RewardEarnRule> findByActiveTrue();
    Optional<RewardEarnRule> findByProgramKeyAndRuleKey(String programKey, String ruleKey);
}
