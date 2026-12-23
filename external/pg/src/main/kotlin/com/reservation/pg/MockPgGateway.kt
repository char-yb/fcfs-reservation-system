package com.reservation.pg

import com.reservation.domain.payment.MockPgLedger
import com.reservation.domain.payment.PaymentGateway
import com.reservation.domain.payment.PaymentMethod
import com.reservation.domain.payment.PaymentStatus
import com.reservation.domain.payment.PgRecord
import com.reservation.domain.payment.pg.PgCancelResponse
import com.reservation.domain.payment.pg.PgChargeRequest
import com.reservation.domain.payment.pg.PgChargeResponse
import com.reservation.support.error.ErrorException
import com.reservation.support.error.ErrorType
import java.time.Instant
import java.util.UUID

abstract class MockPgGateway(
    final override val method: PaymentMethod,
    private val ledger: MockPgLedger,
) : PaymentGateway {
    override fun charge(request: PgChargeRequest): PgChargeResponse {
        val declined = request.token.startsWith("exceeded_limit_")
        val transactionId = if (declined) null else "tx_${UUID.randomUUID()}"
        val status = if (declined) PaymentStatus.FAILED else PaymentStatus.APPROVED
        ledger.record(PgRecord(request.externalRequestId, method, request.amount, status, transactionId))
        if (transactionId == null) throw ErrorException(ErrorType.PAYMENT_DECLINED)
        return PgChargeResponse(transactionId, Instant.now())
    }

    override fun lookup(externalRequestId: String): PgRecord? = ledger.find(externalRequestId)

    override fun cancel(transactionId: String): PgCancelResponse {
        ledger.cancel(transactionId)
        return PgCancelResponse(cancelledAt = Instant.now())
    }
}
