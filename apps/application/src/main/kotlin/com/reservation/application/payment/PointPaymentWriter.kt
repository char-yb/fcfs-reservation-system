package com.reservation.application.payment

import com.reservation.application.payment.command.PaymentCommand
import com.reservation.domain.payment.Payment
import com.reservation.domain.payment.PaymentExecutionResult
import com.reservation.domain.payment.PaymentRepository
import com.reservation.domain.payment.PaymentStatus
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

@Service
class PointPaymentWriter(
    private val payments: PaymentRepository,
) {
    // 재시작 후 원거래를 찾을 수 있도록 차감과 주문별 결제 기록을 함께 커밋한다.
    @Transactional
    fun deduct(
        orderId: Long,
        command: PaymentCommand,
        strategy: PaymentStrategy,
    ): PaymentExecutionResult {
        val result = strategy.pay(command)
        payments.saveAll(listOf(Payment(0L, orderId, result.method, result.amount, PaymentStatus.APPROVED, result.transactionId, null)))
        return result
    }
}
