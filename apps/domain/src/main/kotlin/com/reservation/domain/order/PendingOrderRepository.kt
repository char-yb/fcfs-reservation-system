package com.reservation.domain.order

import com.reservation.domain.payment.Payment
import com.reservation.domain.user.PointTransaction
import java.time.LocalDateTime

interface PendingOrderRepository {
    fun candidates(
        cutoff: LocalDateTime,
        afterId: Long,
    ): List<Long>

    fun lockOrder(id: Long): Order?

    fun lockPayments(id: Long): List<Payment>

    fun lockPoint(transactionId: String): PointTransaction?
}
