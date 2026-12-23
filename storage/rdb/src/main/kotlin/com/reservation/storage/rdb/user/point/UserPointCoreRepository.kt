package com.reservation.storage.rdb.user.point

import com.reservation.domain.user.PointTransaction
import com.reservation.domain.user.UserPoint
import com.reservation.domain.user.UserPointRepository
import org.springframework.stereotype.Repository

@Repository
class UserPointCoreRepository(
    private val jpaRepository: UserPointJpaRepository,
    private val transactionRepository: PointTransactionJpaRepository,
) : UserPointRepository {
    override fun recordDeduction(transaction: PointTransaction) {
        transactionRepository.save(
            PointTransactionEntity(
                transactionId = transaction.transactionId,
                userId = transaction.userId,
                amount = transaction.amount,
            ),
        )
    }

    override fun findTransaction(transactionId: String): PointTransaction? =
        transactionRepository.findById(transactionId).orElse(null)?.toDomain()

    override fun markRefunded(transactionId: String): Boolean = transactionRepository.markRefunded(transactionId) == 1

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
