package com.marketai.card.rewards.repo;

import com.marketai.card.rewards.domain.ActionPerk;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface ActionPerkRepository extends JpaRepository<ActionPerk, Long> {
    Optional<ActionPerk> findByProgramKeyAndPerkKey(String programKey, String perkKey);
    List<ActionPerk> findByProgramKeyAndActiveTrue(String programKey);
}
