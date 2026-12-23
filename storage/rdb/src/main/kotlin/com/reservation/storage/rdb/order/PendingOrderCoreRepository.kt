package com.reservation.storage.rdb.order

import com.reservation.domain.order.Order
import com.reservation.domain.order.OrderStatus
import com.reservation.domain.order.PendingOrderRepository
import com.reservation.domain.payment.Payment
import com.reservation.domain.user.PointTransaction
import com.reservation.storage.rdb.payment.PaymentEntity
import com.reservation.storage.rdb.user.point.PointTransactionEntity
import jakarta.persistence.EntityManager
import jakarta.persistence.LockModeType
import org.springframework.stereotype.Repository
import java.time.LocalDateTime

@Repository
class PendingOrderCoreRepository(
    private val orders: OrderJpaRepository,
    private val em: EntityManager,
) : PendingOrderRepository {
    override fun candidates(
        cutoff: LocalDateTime,
        afterId: Long,
    ): List<Long> =
        em
            .createQuery(
                """
            SELECT o.id FROM OrderEntity o
            WHERE o.status = :pending AND o.createdAt < :cutoff AND o.id > :afterId
              AND o.compensationStarted = false AND o.deletedAt IS NULL
            ORDER BY o.id
            """,
                Long::class.javaObjectType,
            ).setParameter("pending", OrderStatus.PENDING)
            .setParameter("cutoff", cutoff)
            .setParameter("afterId", afterId)
            .setMaxResults(100)
            .resultList

    override fun lockOrder(id: Long): Order? =
        orders.lockPending(id)?.takeUnless { it.compensationStarted || it.deletedAt != null }?.toDomain()

    override fun lockPayments(id: Long): List<Payment> =
        em
            .createQuery("SELECT p FROM PaymentEntity p WHERE p.orderId = :id ORDER BY p.id", PaymentEntity::class.java)
            .setParameter("id", id)
            .setLockMode(LockModeType.PESSIMISTIC_WRITE)
            .resultList
            .map { it.toDomain() }

    override fun lockPoint(transactionId: String): PointTransaction? =
        em.find(PointTransactionEntity::class.java, transactionId, LockModeType.PESSIMISTIC_WRITE)?.toDomain()
}
