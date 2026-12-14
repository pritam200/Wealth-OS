package com.marketai.scheduled.repository;

import com.marketai.scheduled.entity.SipMandate;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface SipMandateRepository extends JpaRepository<SipMandate, Long> {
    List<SipMandate> findByUserIdOrderByCreatedAtDesc(Long userId);
    Optional<SipMandate> findByUserIdAndUmrn(Long userId, String umrn);
}
