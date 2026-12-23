package com.reservation.storage.rdb.user.point

import com.reservation.domain.user.PointTransaction
import com.reservation.domain.user.UserPoint
import com.reservation.domain.user.UserPointRepository
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Repository

@Repository
class UserPointCoreRepository(
    private val jpaRepository: UserPointJpaRepository,
    private val jdbc: JdbcTemplate,
) : UserPointRepository {
    override fun recordDeduction(transaction: PointTransaction) {
        jdbc.update(
            "INSERT INTO point_transactions (transaction_id, user_id, amount) VALUES (?, ?, ?)",
            transaction.transactionId,
            transaction.userId,
            transaction.amount,
        )
    }

    override fun findTransaction(transactionId: String): PointTransaction? =
        jdbc
            .query(
                "SELECT transaction_id, user_id, amount FROM point_transactions WHERE transaction_id = ?",
                { row, _ -> PointTransaction(row.getString("transaction_id"), row.getLong("user_id"), row.getLong("amount")) },
                transactionId,
            ).singleOrNull()

    override fun markRefunded(transactionId: String): Boolean =
        jdbc.update(
            """
            UPDATE point_transactions SET status = 'REFUNDED', refunded_at = CURRENT_TIMESTAMP
            WHERE transaction_id = ? AND status = 'DEDUCTED'
            """,
            transactionId,
        ) == 1

    override fun findByUserId(userId: Long): UserPoint? = jpaRepository.findById(userId).orElse(null)?.toDomain()

    override fun save(userPoint: UserPoint): UserPoint {
        val entity =
            jpaRepository
                .findById(userPoint.userId)
                .orElse(null)
                ?.also { it.pointBalance = userPoint.pointBalance }
                ?: UserPointEntity(userId = userPoint.userId, pointBalance = userPoint.pointBalance)
        return jpaRepository.save(entity).toDomain()
    }

    override fun deductIfEnough(
        userId: Long,
        amount: Long,
    ): Boolean = jpaRepository.deductIfEnough(userId = userId, amount = amount) > 0

    override fun increase(
        userId: Long,
        amount: Long,
    ): Boolean = jpaRepository.increase(userId = userId, amount = amount) > 0
}
