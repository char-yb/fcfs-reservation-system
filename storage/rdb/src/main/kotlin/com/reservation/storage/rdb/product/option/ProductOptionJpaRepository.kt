package com.reservation.storage.rdb.product.option

import com.reservation.domain.product.ProductType
import com.reservation.storage.rdb.product.ProductEntity
import com.reservation.storage.rdb.product.booking.BookingScheduleEntity
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query

interface ProductOptionJpaRepository : JpaRepository<ProductOptionEntity, Long> {
    @Query(
        """
        SELECT new com.reservation.storage.rdb.product.option.BookingOptionRow(p, o, s)
        FROM ProductOptionEntity o
        JOIN ProductEntity p ON p.id = o.productId
        JOIN BookingScheduleEntity s ON s.productOptionId = o.id
        WHERE o.id = :productOptionId AND p.type = :type
        """,
    )
    fun findBookingOption(
        productOptionId: Long,
        type: ProductType,
    ): BookingOptionRow?
}

data class BookingOptionRow(
    val product: ProductEntity,
    val option: ProductOptionEntity,
    val schedule: BookingScheduleEntity,
)
