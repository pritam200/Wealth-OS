package com.marketai.redemption.repository;

import com.marketai.redemption.entity.ReinvestmentFundingLink;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface ReinvestmentFundingLinkRepository extends JpaRepository<ReinvestmentFundingLink, Long> {
    List<ReinvestmentFundingLink> findByUserIdAndTransactionId(Long userId, Long transactionId);
    Optional<ReinvestmentFundingLink> findByRedemptionIdAndTransactionId(Long redemptionId, Long transactionId);
}
