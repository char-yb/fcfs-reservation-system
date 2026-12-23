package com.reservation.application.payment.command

import com.reservation.domain.payment.PaymentMethod
import com.reservation.support.error.ErrorException
import com.reservation.support.error.ErrorType
import com.reservation.support.money.Money

data class PaymentCommand(
    val method: PaymentMethod,
    val amount: Money,
    val userId: Long,
    val attributes: Map<String, String> = emptyMap(),
    val externalRequestId: String? = null,
) {
    fun pointAmount(): Long =
        try {
            amount.amount.longValueExact()
        } catch (_: ArithmeticException) {
            throw ErrorException(ErrorType.PAYMENT_METHOD_INVALID)
        }

    constructor(
        method: PaymentMethod,
        amount: Long,
        userId: Long,
        attributes: Map<String, String> = emptyMap(),
    ) : this(
        method = method,
        amount = Money(amount),
        userId = userId,
        attributes = attributes,
    )
}
