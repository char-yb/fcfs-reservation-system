package com.reservation.application.fixture

import com.reservation.domain.product.StockCounterRepository

class FakeStockCounterRepository(
    initialRemaining: Long = 1L,
    private val decrementFailure: RuntimeException? = null,
    private val missing: Boolean = false,
    private val incrementFailure: RuntimeException? = null,
) : StockCounterRepository {
    var remaining = initialRemaining
    var incrementCalls = 0
    val initialized = mutableMapOf<Long, Int>()

    override fun decrement(productOptionId: Long): Long? {
        if (missing) return null
        decrementFailure?.let { throw it }
        if (remaining <= 0) return -1L
        remaining -= 1
        return remaining
    }

    override fun increment(productOptionId: Long) {
        incrementFailure?.let { throw it }
        incrementCalls += 1
        remaining += 1
    }

    override fun initialize(
        productOptionId: Long,
        quantity: Int,
    ) {
        initialized[productOptionId] = quantity
        remaining = quantity.toLong()
    }
}
