package com.marketai.learning;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface ExtractionExampleRepository extends JpaRepository<ExtractionExample, Long> {
    boolean existsByUserIdAndExampleKey(Long userId, String exampleKey);
    List<ExtractionExample> findByUserIdAndSenderDomainAndSubjectShapeAndStatusOrderByCreatedAtDescIdDesc(Long userId, String senderDomain, String subjectShape, LearningStatus status);
    List<ExtractionExample> findByUserIdOrderByCreatedAtDescIdDesc(Long userId);
    Optional<ExtractionExample> findByIdAndUserId(Long id, Long userId);
}
