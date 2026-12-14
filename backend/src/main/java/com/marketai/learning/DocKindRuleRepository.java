package com.marketai.learning;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface DocKindRuleRepository extends JpaRepository<DocKindRule, Long> {
    Optional<DocKindRule> findByUserIdAndSenderDomainAndSubjectShape(Long userId, String senderDomain, String subjectShape);
    List<DocKindRule> findByUserIdOrderByUpdatedAtDesc(Long userId);
    List<DocKindRule> findByUserIdAndStatus(Long userId, LearningStatus status);
    Optional<DocKindRule> findByIdAndUserId(Long id, Long userId);
}
