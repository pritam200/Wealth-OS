package com.marketai.card.rewards.repo;

import com.marketai.card.rewards.domain.RewardMilestone;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface RewardMilestoneRepository extends JpaRepository<RewardMilestone, Long> {
    List<RewardMilestone> findByActiveTrue();
    Optional<RewardMilestone> findByProgramKeyAndMilestoneKey(String programKey, String milestoneKey);
}
