package com.marketai.rebalancing.repository;

import com.marketai.rebalancing.entity.AllocationTarget;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface AllocationTargetRepository extends JpaRepository<AllocationTarget, Long> {
    List<AllocationTarget> findByUserId(Long userId);
    void deleteByUserId(Long userId);
}
