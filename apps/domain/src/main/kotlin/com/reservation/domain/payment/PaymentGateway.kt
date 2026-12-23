package com.reservation.domain.payment

import com.reservation.domain.payment.pg.PgCancelResponse
import com.reservation.domain.payment.pg.PgChargeRequest
import com.reservation.domain.payment.pg.PgChargeResponse

interface PaymentGateway {
    val method: PaymentMethod

    fun charge(request: PgChargeRequest): PgChargeResponse

    // 조회 불가 또는 미등록 요청은 거절로 간주하지 않는다.
    fun lookup(externalRequestId: String): PgRecord? = null

    fun cancel(transactionId: String): PgCancelResponse
}
