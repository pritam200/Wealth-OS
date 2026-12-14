package com.marketai.card.benefits.repo;

import com.marketai.card.benefits.domain.CardBenefitRefreshRun;
import com.marketai.card.benefits.domain.RefreshStatus;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

public interface CardBenefitRefreshRunRepository extends JpaRepository<CardBenefitRefreshRun, Long> {
    List<CardBenefitRefreshRun> findAllByOrderByStartedAtDesc(Pageable page);
    Optional<CardBenefitRefreshRun> findFirstByStatusAndStartedAtAfter(RefreshStatus status, Instant after);
    List<CardBenefitRefreshRun> findByStatus(RefreshStatus status);
    Optional<CardBenefitRefreshRun> findFirstByStatusInOrderByFinishedAtDesc(List<RefreshStatus> statuses);
}
