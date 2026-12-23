package com.reservation.storage.rdb.user.point

import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query

interface PointTransactionJpaRepository : JpaRepository<PointTransactionEntity, String> {
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query(
        """
        UPDATE PointTransactionEntity t
        SET t.status = :nextStatus, t.refundedAt = CURRENT_TIMESTAMP
        WHERE t.transactionId = :transactionId AND t.status = :currentStatus
        """,
    )
    fun markRefunded(
        transactionId: String,
        currentStatus: PointTransactionStatus = PointTransactionStatus.DEDUCTED,
        nextStatus: PointTransactionStatus = PointTransactionStatus.REFUNDED,
    ): Int
}
