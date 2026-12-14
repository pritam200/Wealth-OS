package com.marketai.learning;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface LearnedFieldRuleRepository extends JpaRepository<LearnedFieldRule, Long> {
    Optional<LearnedFieldRule> findByUserIdAndRuleKey(Long userId, String ruleKey);
    List<LearnedFieldRule> findByUserIdAndSenderDomainAndSubjectShapeAndStatus(Long userId, String senderDomain, String subjectShape, LearningStatus status);
    List<LearnedFieldRule> findByUserIdOrderByUpdatedAtDesc(Long userId);
    Optional<LearnedFieldRule> findByIdAndUserId(Long id, Long userId);
}
