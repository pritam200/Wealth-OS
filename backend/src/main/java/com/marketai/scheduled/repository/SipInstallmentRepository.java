package com.marketai.scheduled.repository;

import com.marketai.scheduled.entity.SipInstallment;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface SipInstallmentRepository extends JpaRepository<SipInstallment, Long> {
    List<SipInstallment> findByScheduleIdOrderByDueDateAsc(Long scheduleId);
    List<SipInstallment> findByUserIdAndStatusOrderByDueDateAsc(Long userId, SipInstallment.Status status);
    void deleteByScheduleId(Long scheduleId);
}
