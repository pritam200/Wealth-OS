package com.marketai.card.rewards.repo;

import com.marketai.card.rewards.domain.FrictionCharge;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface FrictionChargeRepository extends JpaRepository<FrictionCharge, Long> {
    Optional<FrictionCharge> findByProgramKeyAndChargeKey(String programKey, String chargeKey);
    List<FrictionCharge> findByProgramKeyAndActiveTrue(String programKey);
}
