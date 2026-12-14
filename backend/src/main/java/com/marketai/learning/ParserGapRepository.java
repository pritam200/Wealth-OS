package com.marketai.learning;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface ParserGapRepository extends JpaRepository<ParserGap, Long> {
    Optional<ParserGap> findByUserIdAndGapKey(Long userId, String gapKey);
    List<ParserGap> findByUserIdAndRepresentativeItemId(Long userId, Long representativeItemId);
    List<ParserGap> findByUserIdOrderByLastSeenDesc(Long userId);
    List<ParserGap> findByUserIdAndSenderDomainAndSubjectShapeAndStatus(Long userId, String senderDomain, String subjectShape, ParserGap.Status status);
}
