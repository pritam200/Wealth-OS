package com.marketai.learning;

import org.springframework.data.jpa.repository.JpaRepository;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;

public interface SipMandateRuleRepository extends JpaRepository<SipMandateRule, Long> {

    List<SipMandateRule> findByUserIdOrderByUpdatedAtDesc(Long userId);

    List<SipMandateRule> findByUserIdAndStatus(Long userId, LearningStatus status);

    Optional<SipMandateRule> findByUserIdAndBankLast4AndMandateKeyAndPayeeKeyAndAmount(
        Long userId, String bankLast4, String mandateKey, String payeeKey, BigDecimal amount);
}
