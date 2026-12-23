package com.reservation.application.fixture

import com.reservation.domain.user.PointTransaction
import com.reservation.domain.user.UserPoint
import com.reservation.domain.user.UserPointRepository

class FakeUserPointRepository(
    initialPoints: List<UserPoint> = emptyList(),
) : UserPointRepository {
    val points: MutableMap<Long, UserPoint> = initialPoints.associateBy { it.userId }.toMutableMap()

    val transactions = mutableMapOf<String, PointTransaction>()
    private val refunded = mutableSetOf<String>()

    override fun recordDeduction(transaction: PointTransaction) {
        transactions[transaction.transactionId] = transaction
    }

    override fun findTransaction(transactionId: String): PointTransaction? = transactions[transactionId]

    override fun markRefunded(transactionId: String): Boolean = transactionId in transactions && refunded.add(transactionId)

    override fun findByUserId(userId: Long): UserPoint? = points[userId]

    override fun save(userPoint: UserPoint): UserPoint {
        points[userPoint.userId] = userPoint
        return userPoint
    }

    override fun deductIfEnough(
        userId: Long,
        amount: Long,
    ): Boolean {
        val userPoint = points[userId] ?: return false
        if (userPoint.pointBalance < amount) return false
        points[userId] = userPoint.copy(pointBalance = userPoint.pointBalance - amount)
        return true
    }

    override fun increase(
        userId: Long,
        amount: Long,
    ): Boolean {
        val userPoint = points[userId] ?: return false
        points[userId] = userPoint.copy(pointBalance = userPoint.pointBalance + amount)
        return true
    }
}
