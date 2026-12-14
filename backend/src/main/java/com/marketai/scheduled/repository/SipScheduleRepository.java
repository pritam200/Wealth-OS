package com.marketai.scheduled.repository;

import com.marketai.scheduled.entity.SipSchedule;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface SipScheduleRepository extends JpaRepository<SipSchedule, Long> {
    List<SipSchedule> findByUserIdOrderByCreatedAtDesc(Long userId);
    Optional<SipSchedule> findByRecurringInvestmentId(Long recurringInvestmentId);
    void deleteByRecurringInvestmentId(Long recurringInvestmentId);
}
