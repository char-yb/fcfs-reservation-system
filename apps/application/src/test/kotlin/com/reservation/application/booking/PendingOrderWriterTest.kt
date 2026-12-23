package com.reservation.application.booking

import com.reservation.application.fixture.FakeOrderProductRepository
import com.reservation.application.fixture.FakeOrderRepository
import com.reservation.application.fixture.FakePaymentRepository
import com.reservation.application.fixture.FakeProductStockRepository
import com.reservation.application.fixture.FakeUserPointRepository
import com.reservation.application.fixture.orderProduct
import com.reservation.application.fixture.pendingOrder
import com.reservation.application.fixture.productStock
import com.reservation.application.fixture.userPoint
import com.reservation.application.user.UserPointService
import com.reservation.domain.order.OrderStatus
import com.reservation.domain.order.PendingOrderRepository
import com.reservation.domain.payment.Payment
import com.reservation.domain.payment.PaymentMethod
import com.reservation.domain.payment.PaymentStatus
import com.reservation.domain.payment.PgRecord
import com.reservation.domain.user.PointTransaction
import com.reservation.support.money.Money
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import java.time.LocalDateTime

private val card = Payment(1L, 1L, PaymentMethod.CREDIT_CARD, 70_000L, PaymentStatus.PENDING, null, "request")
private val point = Payment(2L, 1L, PaymentMethod.Y_POINT, 30_000L, PaymentStatus.APPROVED, "point", null)
private val approval = PgRecord("request", card.method, card.amount, PaymentStatus.APPROVED, "approved")

private class RecoveryFixture(
    val snapshot: List<Payment> = listOf(card, point),
    redisReserved: Boolean? = true,
) : PendingOrderRepository {
    val orders = FakeOrderRepository(listOf(pendingOrder().copy(redisReserved = redisReserved)))
    val payments = FakePaymentRepository(snapshot)
    val stocks = FakeProductStockRepository(listOf(productStock()))
    val ledger = FakeUserPointRepository(listOf(userPoint(2L, 0L)))
    val writer = PendingOrderWriter(this, orders, FakeOrderProductRepository(listOf(orderProduct())), payments, UserPointService(ledger), stocks)

    init {
        ledger.recordDeduction(PointTransaction("point", 2L, 30_000L))
    }

    override fun candidates(
        cutoff: LocalDateTime,
        afterId: Long,
    ) = emptyList<Long>()

    override fun lockOrder(id: Long) = orders.findById(id)?.takeIf { it.status == OrderStatus.PENDING }

    override fun lockPayments(id: Long) = payments.findByOrderId(id)

    override fun lockPoint(transactionId: String) = ledger.findTransaction(transactionId)
}

class PendingOrderWriterTest :
    StringSpec({
        "승인 내역이 없거나 요청 키, 금액, 수단, 거래 ID가 맞지 않으면 보류한다" {
            listOf(
                null,
                approval.copy(requestId = "wrong"),
                approval.copy(amount = Money(1)),
                approval.copy(method = PaymentMethod.Y_PAY),
                approval.copy(transactionId = null),
                approval.copy(status = PaymentStatus.UNKNOWN),
            ).forEach { record ->
                val fixture = RecoveryFixture()
                fixture.writer.reconcile(1L, fixture.snapshot, record) shouldBe null
                fixture.orders.findById(1L)?.status shouldBe OrderStatus.PENDING
                fixture.stocks.incrementCalls shouldBe 0
                fixture.payments.payments shouldBe fixture.snapshot
            }
        }

        "포인트 원거래가 없거나 사용자 또는 금액이 다르면 확정하지 않는다" {
            listOf(null, PointTransaction("point", 3L, 30_000L), PointTransaction("point", 2L, 1L)).forEach { tx ->
                val fixture = RecoveryFixture()
                fixture.ledger.transactions.clear()
                if (tx != null) fixture.ledger.recordDeduction(tx)
                fixture.writer.reconcile(1L, fixture.snapshot, approval)
                fixture.orders.findById(1L)?.status shouldBe OrderStatus.PENDING
            }
        }

        "조회 후 결제가 바뀌면 기존 조회 결과를 적용하지 않는다" {
            val fixture = RecoveryFixture()
            fixture.payments.payments.clear()
            fixture.writer.reconcile(1L, fixture.snapshot, approval)
            fixture.orders.findById(1L)?.status shouldBe OrderStatus.PENDING
        }

        "포인트 전액 결제와 PG 복합 승인은 재고 반환 없이 확정한다" {
            val mixed = RecoveryFixture()
            mixed.writer.reconcile(1L, mixed.snapshot, approval)
            mixed.orders.findById(1L)?.status shouldBe OrderStatus.CONFIRMED
            mixed.payments.payments
                .first()
                .pgTransactionId shouldBe "approved"
            val full = RecoveryFixture(listOf(point.copy(amount = Money(100_000))))
            full.ledger.recordDeduction(PointTransaction("point", 2L, 100_000L))
            full.writer.reconcile(1L, full.snapshot, null)
            full.orders.findById(1L)?.status shouldBe OrderStatus.CONFIRMED
            full.stocks.incrementCalls shouldBe 0
        }

        "포인트 일부 차감 후 PG 호출 전 중단되면 재고와 포인트를 한 번만 반환한다" {
            val fixture = RecoveryFixture(listOf(point))
            fixture.writer.reconcile(1L, fixture.snapshot, null) shouldBe RecoveryResult(OrderStatus.FAILED, 1L)
            fixture.writer.reconcile(1L, fixture.snapshot, null) shouldBe null
            fixture.orders.findById(1L)?.status shouldBe OrderStatus.FAILED
            fixture.stocks.incrementCalls shouldBe 1
            fixture.ledger.findByUserId(2L)?.pointBalance shouldBe 30_000L
            fixture.payments.payments
                .single()
                .status shouldBe PaymentStatus.CANCELLED
        }

        "결제 전 중단된 새 주문만 반환하고 이력이 불완전한 이전 주문은 보류한다" {
            val legacy = RecoveryFixture(emptyList(), null)
            legacy.writer.reconcile(1L, emptyList(), null)
            legacy.orders.findById(1L)?.status shouldBe OrderStatus.PENDING
            val fallback = RecoveryFixture(emptyList(), false)
            fallback.writer.reconcile(1L, emptyList(), null) shouldBe RecoveryResult(OrderStatus.FAILED)
            fallback.orders.findById(1L)?.status shouldBe OrderStatus.FAILED
            fallback.stocks.incrementCalls shouldBe 1
        }
    })
