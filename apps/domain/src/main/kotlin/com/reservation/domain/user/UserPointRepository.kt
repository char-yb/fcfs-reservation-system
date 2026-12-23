package com.reservation.domain.user

data class PointTransaction(
    val transactionId: String,
    val userId: Long,
    val amount: Long,
    val refunded: Boolean = false,
)

interface UserPointRepository {
    fun recordDeduction(transaction: PointTransaction)

    fun findTransaction(transactionId: String): PointTransaction?

    fun markRefunded(transactionId: String): Boolean

    fun findByUserId(userId: Long): UserPoint?

    fun save(userPoint: UserPoint): UserPoint

    fun deductIfEnough(
        userId: Long,
        amount: Long,
    ): Boolean

    fun increase(
        userId: Long,
        amount: Long,
    ): Boolean
}
