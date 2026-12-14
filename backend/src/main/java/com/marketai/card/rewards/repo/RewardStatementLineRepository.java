package com.marketai.card.rewards.repo;

import com.marketai.card.entity.CardStatementLine;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDate;
import java.util.List;

/** Read-only access to statement lines for the milestone ledger, kept apart from the card module's own repository. */
public interface RewardStatementLineRepository extends JpaRepository<CardStatementLine, Long> {

    @Query("SELECT l FROM CardStatementLine l WHERE l.userId = :userId AND l.cardId = :cardId "
        + "AND l.txnDate >= :from AND l.txnDate <= :to ORDER BY l.txnDate, l.id")
    List<CardStatementLine> inRange(@Param("userId") Long userId, @Param("cardId") Long cardId,
                                    @Param("from") LocalDate from, @Param("to") LocalDate to);
}
