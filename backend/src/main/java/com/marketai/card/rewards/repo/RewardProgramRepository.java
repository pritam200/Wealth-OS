package com.marketai.card.rewards.repo;

import com.marketai.card.rewards.domain.RewardProgram;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface RewardProgramRepository extends JpaRepository<RewardProgram, Long> {
    Optional<RewardProgram> findByProgramKey(String programKey);
    List<RewardProgram> findByActiveTrueOrderByProgramKey();
}
