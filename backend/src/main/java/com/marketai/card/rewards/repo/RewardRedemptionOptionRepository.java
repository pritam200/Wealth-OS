package com.marketai.card.rewards.repo;

import com.marketai.card.rewards.domain.RewardRedemptionOption;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface RewardRedemptionOptionRepository extends JpaRepository<RewardRedemptionOption, Long> {
    List<RewardRedemptionOption> findByProgramKeyAndActiveTrue(String programKey);
    List<RewardRedemptionOption> findByActiveTrue();
    Optional<RewardRedemptionOption> findByProgramKeyAndOptionKey(String programKey, String optionKey);
}
