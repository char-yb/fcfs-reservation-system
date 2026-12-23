package com.reservation.pg

import com.reservation.domain.payment.MockPgLedger
import com.reservation.domain.payment.PaymentMethod
import org.springframework.stereotype.Component

@Component
class MockYPayGateway(
    ledger: MockPgLedger,
) : MockPgGateway(PaymentMethod.Y_PAY, ledger)
