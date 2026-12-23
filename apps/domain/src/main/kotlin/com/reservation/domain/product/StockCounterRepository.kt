package com.reservation.domain.product

interface StockCounterRepository {
    /** 차감 후 잔량을 반환한다. 매진은 -1, 키 부재는 null이다. */
    fun decrement(productOptionId: Long): Long?

    fun increment(productOptionId: Long)

    fun initialize(
        productOptionId: Long,
        quantity: Int,
    )
}
