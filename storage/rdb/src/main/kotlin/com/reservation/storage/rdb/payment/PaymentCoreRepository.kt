package com.reservation.storage.rdb.payment

import com.reservation.domain.payment.Payment
import com.reservation.domain.payment.PaymentRepository
import com.reservation.domain.payment.PaymentStatus
import com.reservation.storage.rdb.order.OrderJpaRepository
import org.springframework.stereotype.Repository
import org.springframework.transaction.annotation.Transactional

@Repository
class PaymentCoreRepository(
    private val jpaRepository: PaymentJpaRepository,
    private val orders: OrderJpaRepository,
) : PaymentRepository {
    @Transactional
    override fun saveAll(payments: List<Payment>): List<Payment> {
        // 복구가 이미 실패 처리한 주문에는 뒤늦게 PG 시도를 만들지 않는다.
        payments
            .map { it.orderId }
            .distinct()
            .sorted()
            .forEach { check(orders.lockPending(it)?.compensationStarted == false) }
        val entities =
            payments.map { payment ->
                PaymentEntity
                    .create(
                        orderId = payment.orderId,
                        method = payment.method,
                        amount = payment.amount.amount,
                        externalRequestId = payment.externalRequestId,
                    ).also {
                        it.status = payment.status
                        it.pgTransactionId = payment.pgTransactionId
                    }
            }
        return jpaRepository.saveAll(entities).map { it.toDomain() }
    }

    @Transactional
    override fun finishAttempt(
        externalRequestId: String,
        status: PaymentStatus,
        transactionId: String?,
    ): Boolean = jpaRepository.finishAttempt(externalRequestId, status, transactionId) == 1

    override fun findByOrderId(orderId: Long): List<Payment> = jpaRepository.findAllByOrderId(orderId).map { it.toDomain() }

    @Transactional
    override fun updateStatusByOrderIdAndTransactionIds(
        orderId: Long,
        transactionIds: List<String>,
        status: PaymentStatus,
    ): Int {
        if (transactionIds.isEmpty()) return 0
        return jpaRepository.updateStatusByOrderIdAndTransactionIds(orderId, transactionIds, status)
    }
}
