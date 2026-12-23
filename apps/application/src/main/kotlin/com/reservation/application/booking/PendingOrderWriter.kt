package com.reservation.application.booking

import com.reservation.application.user.UserPointService
import com.reservation.domain.order.OrderProductRepository
import com.reservation.domain.order.OrderRepository
import com.reservation.domain.order.OrderStatus
import com.reservation.domain.order.PendingOrderRepository
import com.reservation.domain.payment.Payment
import com.reservation.domain.payment.PaymentMethod
import com.reservation.domain.payment.PaymentRepository
import com.reservation.domain.payment.PaymentStatus
import com.reservation.domain.payment.PgRecord
import com.reservation.domain.product.ProductStockRepository
import com.reservation.support.money.Money
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.LocalDateTime

data class RecoveryResult(
    val status: OrderStatus,
    val releaseRedisFor: Long? = null,
)

@Service
class PendingOrderWriter(
    private val pending: PendingOrderRepository,
    private val orders: OrderRepository,
    private val products: OrderProductRepository,
    private val payments: PaymentRepository,
    private val points: UserPointService,
    private val stocks: ProductStockRepository,
) {
    @Transactional
    fun reconcile(
        orderId: Long,
        snapshot: List<Payment>,
        record: PgRecord?,
    ): RecoveryResult? {
        val order = pending.lockOrder(orderId) ?: return null
        // PG를 조회하는 동안 바뀐 주문은 다음 주기에 다시 대조한다.
        if (pending.lockPayments(orderId) != snapshot) return null
        val product = products.findByOrderId(orderId).singleOrNull() ?: return null
        if (product.confirmedAt != null || product.canceledAt != null) return null

        val point = snapshot.filter { it.method == PaymentMethod.Y_POINT }
        val external = snapshot.filter { it.method != PaymentMethod.Y_POINT }
        if (point.size > 1 || external.size > 1 || snapshot.any { !it.amount.isGreaterThan(Money.ZERO) }) return null
        val pg = external.singleOrNull()
        val debit = point.singleOrNull()
        val total = snapshot.fold(Money.ZERO) { sum, payment -> sum + payment.amount }
        if (total.isGreaterThan(order.totalAmount)) return null
        if (pg != null && (total != order.totalAmount || !matches(pg, record))) return null
        // V8 이전 주문은 결제 기록 없이 포인트만 차감됐을 가능성이 있다.
        if (pg == null && total != order.totalAmount && order.redisReserved == null) return null

        val approved = if (pg == null) total == order.totalAmount else record?.status == PaymentStatus.APPROVED
        if (debit != null) {
            val transaction = pending.lockPoint(debit.pgTransactionId ?: return null) ?: return null
            if (transaction.userId != order.userId || Money(transaction.amount) != debit.amount) return null
            if (debit.status !in setOf(PaymentStatus.APPROVED, PaymentStatus.CANCELLED)) return null
            if (debit.status == PaymentStatus.CANCELLED && !transaction.refunded) return null
            if (approved && transaction.refunded) return null
        }

        if (pg?.status == PaymentStatus.PENDING) {
            checkNotNull(record)
            check(payments.finishAttempt(record.requestId, record.status, record.transactionId))
        }
        val next = if (approved) OrderStatus.CONFIRMED else OrderStatus.FAILED
        checkNotNull(orders.updateStatusIfCurrent(orderId, OrderStatus.PENDING, next))
        if (approved) {
            products.markConfirmedByOrderId(orderId, LocalDateTime.now())
            return RecoveryResult(next)
        }

        if (debit?.status == PaymentStatus.APPROVED) {
            val id = checkNotNull(debit.pgTransactionId)
            points.refund(id)
            check(payments.updateStatusByOrderIdAndTransactionIds(orderId, listOf(id), PaymentStatus.CANCELLED) == 1)
        }
        products.markCanceledByOrderId(orderId, LocalDateTime.now())
        stocks.incrementStock(product.productOptionId)
        return RecoveryResult(next, product.productOptionId.takeIf { order.redisReserved == true })
    }

    private fun matches(
        payment: Payment,
        record: PgRecord?,
    ): Boolean {
        if (record == null ||
            record.requestId != payment.externalRequestId ||
            record.method != payment.method ||
            record.amount != payment.amount
        ) {
            return false
        }
        if (record.status !in setOf(PaymentStatus.APPROVED, PaymentStatus.FAILED, PaymentStatus.CANCELLED)) return false
        if (record.status == PaymentStatus.FAILED && record.transactionId != null) return false
        if (record.status != PaymentStatus.FAILED && record.transactionId.isNullOrBlank()) return false
        if (payment.status != PaymentStatus.PENDING && payment.status != record.status) return false
        return payment.pgTransactionId == null || payment.pgTransactionId == record.transactionId
    }
}
