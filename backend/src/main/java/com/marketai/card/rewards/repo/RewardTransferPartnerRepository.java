package com.marketai.card.rewards.repo;

import com.marketai.card.rewards.domain.RewardTransferPartner;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface RewardTransferPartnerRepository extends JpaRepository<RewardTransferPartner, Long> {
    Optional<RewardTransferPartner> findByPartnerKey(String partnerKey);
}
