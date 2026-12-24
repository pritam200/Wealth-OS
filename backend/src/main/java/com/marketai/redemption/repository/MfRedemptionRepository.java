package com.marketai.redemption.repository;

import com.marketai.redemption.entity.MfRedemption;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

public interface MfRedemptionRepository extends JpaRepository<MfRedemption, Long> {

    List<MfRedemption> findByUserIdAndStatus(Long userId, String status);
    List<MfRedemption> findByUserIdOrderByRedemptionDateDesc(Long userId);
    java.util.Optional<MfRedemption> findBySaleTransactionId(Long saleTransactionId);
    java.util.Optional<MfRedemption> findByRequestEventId(Long requestEventId);
    List<MfRedemption> findByUserIdAndProceedsStatus(Long userId, String proceedsStatus);
    List<MfRedemption> findByUserIdAndStatusAndRedemptionType(Long userId, String status, String redemptionType);

    @Query("""
        SELECT COALESCE(SUM(COALESCE(r.estimatedProceeds, r.redeemedAmount, 0)), 0)
        FROM MfRedemption r
        WHERE r.userId = :userId AND r.proceedsStatus = 'IN_PROGRESS'
        """)
    BigDecimal sumPendingProceedsByUser(@Param("userId") Long userId);

    /**
     * Long-term gains already realised in a financial year — the running figure the ₹1,25,000
     * exemption is consumed from. Includes MIXED redemptions' longTermGain parcel. Funds known not
     * to be equity-oriented are left out: the exemption is for 112A gains only.
     * Null when there are none.
     */
    @Query("""
        SELECT SUM(CASE
            WHEN r.longTermGain IS NOT NULL THEN CASE WHEN r.longTermGain > 0 THEN r.longTermGain ELSE 0 END
            WHEN r.gainType = 'LTCG' AND r.capitalGain > 0 THEN r.capitalGain
            ELSE 0
        END) FROM MfRedemption r
        WHERE r.userId = :userId
          AND r.redemptionDate >= :fyStart AND r.redemptionDate <= :fyEnd
          AND (r.taxTreatment IS NULL OR r.taxTreatment NOT IN ('SPECIFIED', 'OTHER'))
        """)
    BigDecimal sumLongTermGainsInFy(@Param("userId") Long userId,
                                    @Param("fyStart") LocalDate fyStart,
                                    @Param("fyEnd") LocalDate fyEnd);
}
