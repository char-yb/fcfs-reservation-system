package com.reservation.domain.payment

import com.reservation.support.money.Money

data class PgRecord(
    val requestId: String,
    val method: PaymentMethod,
    val amount: Money,
    val status: PaymentStatus,
    val transactionId: String?,
)

interface MockPgLedger {
    fun record(charge: PgRecord)

    fun find(requestId: String): PgRecord?

    fun cancel(transactionId: String)
}
