package com.marketai.decision.history;

import org.springframework.data.repository.Repository;

import java.util.List;
import java.util.Optional;

/** Deliberately not a CrudRepository: there is no update or delete to call. */
public interface RecommendationRecordRepository extends Repository<RecommendationRecord, Long> {

    RecommendationRecord save(RecommendationRecord record);

    Optional<RecommendationRecord> findFirstByUserIdAndSymbolAndHorizonOrderByCreatedAtDesc(Long userId, String symbol, String horizon);

    List<RecommendationRecord> findByUserIdOrderByCreatedAtDesc(Long userId);

    List<RecommendationRecord> findByUserIdAndSymbolOrderByCreatedAtDesc(Long userId, String symbol);
}
