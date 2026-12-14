package com.marketai.charges.repo;

import com.marketai.charges.domain.DetectedCharge;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface DetectedChargeRepository extends JpaRepository<DetectedCharge, Long> {
    List<DetectedCharge> findByUserIdOrderByChargeDateDescIdDesc(Long userId);
    List<DetectedCharge> findByUserId(Long userId);
    Optional<DetectedCharge> findByIdAndUserId(Long id, Long userId);
    long countByUserId(Long userId);
}
