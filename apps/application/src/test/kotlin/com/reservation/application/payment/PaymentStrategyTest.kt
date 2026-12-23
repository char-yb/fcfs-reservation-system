package com.reservation.application.payment

import com.reservation.application.fixture.FakeUserPointRepository
import com.reservation.application.fixture.RecordingPaymentGateway
import com.reservation.application.fixture.userPoint
import com.reservation.application.payment.command.PaymentCommand
import com.reservation.application.payment.credit.CreditCardPaymentStrategy
import com.reservation.application.payment.ypay.YPayPaymentStrategy
import com.reservation.application.payment.ypoint.YPointPaymentStrategy
import com.reservation.application.user.UserPointService
import com.reservation.domain.payment.PaymentMethod
import com.reservation.support.error.ErrorException
import com.reservation.support.error.ErrorType
import com.reservation.support.money.Money
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe

class PaymentStrategyTest :
    StringSpec({
        "정수로 정확히 표현되는 포인트만 차감한다" {
            val service = UserPointService(FakeUserPointRepository(listOf(userPoint(pointBalance = 100L))))
            val strategy = YPointPaymentStrategy(service)
            val command = PaymentCommand(PaymentMethod.Y_POINT, Money("40.00".toBigDecimal()), 1L)
            strategy.pay(command)
            listOf("0.90", "9223372036854775808").forEach { amount ->
                val failure = shouldThrow<ErrorException> { strategy.pay(command.copy(amount = Money(amount.toBigDecimal()))) }
                failure.errorType shouldBe ErrorType.PAYMENT_METHOD_INVALID
            }
            service.getPoint(1L).pointBalance shouldBe 60L
        }

        "신용카드는 카드 토큰으로 PG 결제를 요청한다" {
            val gateway = RecordingPaymentGateway(PaymentMethod.CREDIT_CARD)
            val strategy = CreditCardPaymentStrategy(PgGatewayRegistry(listOf(gateway)))

            val result =
                strategy.pay(
                    PaymentCommand(
                        method = PaymentMethod.CREDIT_CARD,
                        amount = 70_000L,
                        userId = 1L,
                        attributes = mapOf("cardToken" to "card-token"),
                    ).copy(externalRequestId = "request-id"),
                )

            result.method shouldBe PaymentMethod.CREDIT_CARD
            gateway.chargeRequests.single().method shouldBe "CARD"
            gateway.chargeRequests.single().amount shouldBe Money(70_000L)
            gateway.chargeRequests.single().token shouldBe "card-token"
            gateway.chargeRequests.single().externalRequestId shouldBe "request-id"
        }

        "신용카드 토큰이 없으면 결제를 거부한다" {
            val strategy = CreditCardPaymentStrategy(PgGatewayRegistry(listOf(RecordingPaymentGateway(PaymentMethod.CREDIT_CARD))))

            val exception =
                shouldThrow<ErrorException> {
                    strategy.pay(PaymentCommand(method = PaymentMethod.CREDIT_CARD, amount = 70_000L, userId = 1L))
                }

            exception.errorType shouldBe ErrorType.PAYMENT_METHOD_INVALID
        }

        "Y 페이는 페이 토큰으로 PG 결제를 요청한다" {
            val gateway = RecordingPaymentGateway(PaymentMethod.Y_PAY)
            val strategy = YPayPaymentStrategy(PgGatewayRegistry(listOf(gateway)))

            val result =
                strategy.pay(
                    PaymentCommand(
                        method = PaymentMethod.Y_PAY,
                        amount = 70_000L,
                        userId = 1L,
                        attributes = mapOf("payToken" to "pay-token"),
                    ).copy(externalRequestId = "request-id"),
                )

            result.method shouldBe PaymentMethod.Y_PAY
            gateway.chargeRequests.single().method shouldBe "Y_PAY"
            gateway.chargeRequests.single().amount shouldBe Money(70_000L)
            gateway.chargeRequests.single().token shouldBe "pay-token"
            gateway.chargeRequests.single().externalRequestId shouldBe "request-id"
        }

        "Y 페이 토큰이 없으면 결제를 거부한다" {
            val strategy = YPayPaymentStrategy(PgGatewayRegistry(listOf(RecordingPaymentGateway(PaymentMethod.Y_PAY))))

            val exception =
                shouldThrow<ErrorException> {
                    strategy.pay(PaymentCommand(method = PaymentMethod.Y_PAY, amount = 70_000L, userId = 1L))
                }

            exception.errorType shouldBe ErrorType.PAYMENT_METHOD_INVALID
        }

        "Y 포인트는 서버가 주입한 사용자 식별자로 포인트를 차감한다" {
            val repository = FakeUserPointRepository(listOf(userPoint(pointBalance = 30_000L)))
            val strategy = YPointPaymentStrategy(UserPointService(repository))

            val result = strategy.pay(PaymentCommand(method = PaymentMethod.Y_POINT, amount = 20_000L, userId = 1L))

            result.method shouldBe PaymentMethod.Y_POINT
            repository.points[1L]?.pointBalance shouldBe 10_000L
        }

        "Y 포인트 취소는 거래 식별자를 기준으로 환불한다" {
            val repository = FakeUserPointRepository(listOf(userPoint(pointBalance = 30_000L)))
            val strategy = YPointPaymentStrategy(UserPointService(repository))

            val payment = strategy.pay(PaymentCommand(PaymentMethod.Y_POINT, 20_000L, 1L))
            val result = strategy.cancel(payment.transactionId)

            result.method shouldBe PaymentMethod.Y_POINT
            repository.points[1L]?.pointBalance shouldBe 30_000L
        }
    })
