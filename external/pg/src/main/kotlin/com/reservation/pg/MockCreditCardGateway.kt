package com.reservation.pg

import com.reservation.domain.payment.MockPgLedger
import com.reservation.domain.payment.PaymentMethod
import org.springframework.stereotype.Component

@Component
class MockCreditCardGateway(
    ledger: MockPgLedger,
) : MockPgGateway(PaymentMethod.CREDIT_CARD, ledger)
