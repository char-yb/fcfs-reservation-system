package com.reservation.storage.rdb.order

import com.reservation.domain.order.OrderStatus
import jakarta.persistence.LockModeType
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Lock
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import java.util.Optional

interface OrderJpaRepository : JpaRepository<OrderEntity, Long> {
    @Modifying
    @Query(
        "UPDATE OrderEntity o SET o.compensationStarted = true WHERE o.id = :id AND o.status = :pending AND o.compensationStarted = false",
    )
    fun startCompensation(
        id: Long,
        pending: OrderStatus = OrderStatus.PENDING,
    ): Int

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT o FROM OrderEntity o WHERE o.id = :id AND o.status = :pending")
    fun lockPending(
        id: Long,
        pending: OrderStatus = OrderStatus.PENDING,
    ): OrderEntity?

    fun findByOrderKey(orderKey: String): Optional<OrderEntity>

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query(
        """
        UPDATE OrderEntity o
        SET o.status = :nextStatus, o.updatedAt = CURRENT_TIMESTAMP
        WHERE o.id = :id AND o.status = :currentStatus
        """,
    )
    fun updateStatusIfCurrent(
        id: Long,
        currentStatus: OrderStatus,
        nextStatus: OrderStatus,
    ): Int
}
