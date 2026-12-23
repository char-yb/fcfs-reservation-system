package com.reservation.application.user

import com.reservation.domain.user.PointTransaction
import com.reservation.domain.user.UserPoint
import com.reservation.domain.user.UserPointRepository
import com.reservation.support.error.ErrorException
import com.reservation.support.error.ErrorType
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.util.UUID

@Service
class UserPointService(
    private val userPointRepository: UserPointRepository,
) {
    @Transactional(readOnly = true)
    fun getPoint(userId: Long): UserPoint =
        userPointRepository.findByUserId(userId)
            ?: throw ErrorException(ErrorType.USER_NOT_FOUND)

    @Transactional
    fun charge(
        userId: Long,
        amount: Long,
    ): UserPoint {
        if (amount <= 0) throw ErrorException(ErrorType.INVALID_REQUEST)
        val userPoint =
            userPointRepository.findByUserId(userId)
                ?: return userPointRepository.save(UserPoint(userId = userId, pointBalance = amount))
        userPointRepository.increase(userId = userPoint.userId, amount = amount)
        return getPoint(userId)
    }

    @Transactional
    fun deduct(
        userId: Long,
        amount: Long,
    ): String {
        if (amount <= 0) throw ErrorException(ErrorType.INVALID_REQUEST)
        if (!userPointRepository.deductIfEnough(userId, amount)) {
            userPointRepository.findByUserId(userId)
                ?: throw ErrorException(ErrorType.USER_NOT_FOUND)
            throw ErrorException(ErrorType.INSUFFICIENT_POINT)
        }
        val transactionId = "pt_${UUID.randomUUID()}"
        userPointRepository.recordDeduction(PointTransaction(transactionId, userId, amount))
        return transactionId
    }

    @Transactional
    fun refund(transactionId: String) {
        val transaction =
            userPointRepository.findTransaction(transactionId)
                ?: throw ErrorException(ErrorType.INVALID_REQUEST)
        if (!userPointRepository.markRefunded(transactionId)) return
        if (!userPointRepository.increase(transaction.userId, transaction.amount)) {
            throw ErrorException(ErrorType.USER_NOT_FOUND)
        }
    }
}
