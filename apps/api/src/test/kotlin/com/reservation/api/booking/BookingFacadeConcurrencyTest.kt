package com.reservation.api.booking

import com.reservation.application.booking.BookingFacade
import com.reservation.application.booking.PendingOrderRecovery
import com.reservation.application.booking.command.BookingCommand
import com.reservation.application.payment.PaymentOutcomeUnknown
import com.reservation.application.payment.command.PaymentCommand
import com.reservation.application.user.UserPointService
import com.reservation.domain.order.OrderStatus
import com.reservation.domain.payment.PaymentMethod
import com.reservation.domain.payment.PaymentStatus
import com.reservation.domain.payment.pg.PgChargeRequest
import com.reservation.domain.payment.pg.PgChargeResponse
import com.reservation.domain.product.ProductRepository
import com.reservation.domain.product.ProductType
import com.reservation.domain.product.StockCounterRepository
import com.reservation.fixture.RedisContainerFixture
import com.reservation.pg.MockCreditCardGateway
import com.reservation.storage.rdb.order.OrderJpaRepository
import com.reservation.storage.rdb.order.product.OrderProductJpaRepository
import com.reservation.storage.rdb.payment.PaymentJpaRepository
import com.reservation.storage.rdb.product.ProductEntity
import com.reservation.storage.rdb.product.ProductJpaRepository
import com.reservation.storage.rdb.product.booking.BookingScheduleEntity
import com.reservation.storage.rdb.product.booking.BookingScheduleJpaRepository
import com.reservation.storage.rdb.product.option.ProductOptionEntity
import com.reservation.storage.rdb.product.option.ProductOptionJpaRepository
import com.reservation.storage.rdb.product.stock.ProductStockEntity
import com.reservation.storage.rdb.product.stock.ProductStockJpaRepository
import com.reservation.storage.rdb.user.point.PointTransactionEntity
import com.reservation.storage.rdb.user.point.PointTransactionJpaRepository
import com.reservation.storage.rdb.user.point.PointTransactionStatus
import com.reservation.storage.rdb.user.point.UserPointEntity
import com.reservation.storage.rdb.user.point.UserPointJpaRepository
import com.reservation.support.error.ErrorException
import com.reservation.support.error.ErrorType
import com.reservation.support.redis.RedisUnavailableException
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.mockito.Mockito
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean
import org.springframework.transaction.support.TransactionSynchronizationManager
import java.time.Instant
import java.time.LocalDateTime
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

@SpringBootTest
open class BookingFacadeConcurrencyTest {
    @Autowired
    lateinit var bookingFacade: BookingFacade

    @Autowired
    lateinit var productRepository: ProductRepository

    @Autowired
    lateinit var productJpaRepository: ProductJpaRepository

    @Autowired
    lateinit var productOptionJpaRepository: ProductOptionJpaRepository

    @Autowired
    lateinit var bookingScheduleJpaRepository: BookingScheduleJpaRepository

    @Autowired
    lateinit var productStockJpaRepository: ProductStockJpaRepository

    @Autowired
    lateinit var orderJpaRepository: OrderJpaRepository

    @Autowired
    lateinit var orderProductJpaRepository: OrderProductJpaRepository

    @Autowired
    lateinit var paymentJpaRepository: PaymentJpaRepository

    @Autowired
    lateinit var userPointJpaRepository: UserPointJpaRepository

    @Autowired
    lateinit var pointService: UserPointService

    @Autowired
    lateinit var pointTransactionJpaRepository: PointTransactionJpaRepository

    @MockitoBean
    lateinit var stockCounterRepository: StockCounterRepository

    @MockitoSpyBean
    lateinit var cardGateway: MockCreditCardGateway

    private fun <T> anyArgument(): T = Mockito.any()

    @Autowired
    lateinit var recovery: PendingOrderRecovery

    private class ProcessStopped : Error()

    @Test
    fun interruptedAfterPgApprovalLeavesCommittedAttempt() {
        val option = saveOpenBookingOptionWithStock(quantity = 1)
        val command = bookingCommand(option, UUID.randomUUID().toString())
        lateinit var approvedRequest: PgChargeRequest
        Mockito
            .doAnswer { invocation ->
                TransactionSynchronizationManager.isActualTransactionActive() shouldBe false
                invocation.callRealMethod()
                approvedRequest = invocation.getArgument(0)
                // 일반 예외 보상 경로를 거치지 않고 승인 응답이 유실되는 상황을 모사한다.
                throw ProcessStopped()
            }.`when`(cardGateway)
            .charge(anyArgument())

        shouldThrow<ProcessStopped> { bookingFacade.booking(command) }

        val order = orderJpaRepository.findAll().single()
        order.status shouldBe OrderStatus.PENDING
        val attempt = paymentJpaRepository.findAllByOrderId(order.id).single()
        attempt.status shouldBe PaymentStatus.PENDING
        attempt.method shouldBe PaymentMethod.CREDIT_CARD
        attempt.amount.compareTo(approvedRequest.amount.amount) shouldBe 0
        attempt.pgTransactionId shouldBe null
        attempt.externalRequestId.isNullOrBlank() shouldBe false
        attempt.externalRequestId shouldBe approvedRequest.externalRequestId
        recovery.recoverBefore(LocalDateTime.now().minusMinutes(15))
        orderJpaRepository.findAll().single().status shouldBe OrderStatus.PENDING
        recovery.recoverBefore(LocalDateTime.now().plusSeconds(1))
        orderJpaRepository.findAll().single().status shouldBe OrderStatus.CONFIRMED
        val recovered = paymentJpaRepository.findAll().single()
        recovered.status shouldBe PaymentStatus.APPROVED
        recovered.pgTransactionId.isNullOrBlank() shouldBe false
        Mockito.verify(cardGateway).charge(anyArgument())
        productStockJpaRepository.findById(option).orElseThrow().remainingQuantity shouldBe 0
    }

    private fun interruptMixedPayment(
        token: String,
        fallback: Boolean = false,
    ): Long {
        val option = saveOpenBookingOptionWithStock(quantity = 1)
        if (fallback) Mockito.`when`(stockCounterRepository.decrement(option)).thenReturn(null)
        pointService.charge(1L, 30_000L)
        val command =
            bookingCommand(
                option,
                UUID.randomUUID().toString(),
                listOf(
                    PaymentCommand(PaymentMethod.Y_POINT, 30_000L, 1L),
                    PaymentCommand(PaymentMethod.CREDIT_CARD, 70_000L, 1L, mapOf("cardToken" to token)),
                ),
            )
        Mockito
            .doAnswer { invocation ->
                try {
                    invocation.callRealMethod()
                } catch (e: ErrorException) {
                    e.errorType shouldBe ErrorType.PAYMENT_DECLINED
                }
                throw ProcessStopped()
            }.`when`(cardGateway)
            .charge(anyArgument())
        shouldThrow<ProcessStopped> { bookingFacade.booking(command) }
        pointService.getPoint(1L).pointBalance shouldBe 0L
        return option
    }

    @Test
    fun concurrentRecoveryRefundsDeclinedMixedPaymentOnce() {
        val option = interruptMixedPayment("exceeded_limit_test")
        val cutoff = LocalDateTime.now().plusSeconds(1)
        concurrently(4) { recovery.recoverBefore(cutoff) }
        recovery.recoverBefore(cutoff)

        orderJpaRepository.findAll().single().status shouldBe OrderStatus.FAILED
        (orderProductJpaRepository.findAll().single().canceledAt != null) shouldBe true
        paymentJpaRepository.findAll().associate { it.method to it.status } shouldBe
            mapOf(PaymentMethod.Y_POINT to PaymentStatus.CANCELLED, PaymentMethod.CREDIT_CARD to PaymentStatus.FAILED)
        pointTransactionJpaRepository.findAll().single().status shouldBe PointTransactionStatus.REFUNDED
        pointService.getPoint(1L).pointBalance shouldBe 30_000L
        productStockJpaRepository.findById(option).orElseThrow().remainingQuantity shouldBe 1
        Mockito.verify(stockCounterRepository).increment(option)
    }

    @Test
    fun missingStockRollsBackAllRecoveryWrites() {
        val option = interruptMixedPayment("exceeded_limit_test")
        productStockJpaRepository.deleteById(option)
        shouldThrow<IllegalStateException> { recovery.recoverBefore(LocalDateTime.now().plusSeconds(1)) }
        orderJpaRepository.findAll().single().status shouldBe OrderStatus.PENDING
        orderProductJpaRepository.findAll().single().canceledAt shouldBe null
        paymentJpaRepository.findAll().single { it.method == PaymentMethod.CREDIT_CARD }.status shouldBe PaymentStatus.PENDING
        pointTransactionJpaRepository.findAll().single().status shouldBe PointTransactionStatus.DEDUCTED
        pointService.getPoint(1L).pointBalance shouldBe 0L
        Mockito.verify(stockCounterRepository, Mockito.never()).increment(option)
    }

    @Test
    fun recoveryDoesNotIncrementRedisForFallbackReservation() {
        val option = interruptMixedPayment("exceeded_limit_test", fallback = true)
        recovery.recoverBefore(LocalDateTime.now().plusSeconds(1))
        orderJpaRepository.findAll().single().status shouldBe OrderStatus.FAILED
        productStockJpaRepository.findById(option).orElseThrow().remainingQuantity shouldBe 1
        Mockito.verify(stockCounterRepository, Mockito.never()).increment(option)
    }

    @Test
    fun approvedMixedPaymentRequiresUnrefundedPointDebit() {
        val option = interruptMixedPayment("card-token")
        pointService.refund(pointTransactionJpaRepository.findAll().single().transactionId)
        recovery.recoverBefore(LocalDateTime.now().plusSeconds(1))
        orderJpaRepository.findAll().single().status shouldBe OrderStatus.PENDING
        productStockJpaRepository.findById(option).orElseThrow().remainingQuantity shouldBe 0
        Mockito.verify(stockCounterRepository, Mockito.never()).increment(option)
    }

    @Test
    fun confirmedMixedPaymentRetainsBothDebits() {
        val option = interruptMixedPayment("card-token")
        recovery.recoverBefore(LocalDateTime.now().plusSeconds(1))
        orderJpaRepository.findAll().single().status shouldBe OrderStatus.CONFIRMED
        (orderProductJpaRepository.findAll().single().confirmedAt != null) shouldBe true
        paymentJpaRepository.findAll().count { it.status == PaymentStatus.APPROVED } shouldBe 2
        pointService.getPoint(1L).pointBalance shouldBe 0L
        productStockJpaRepository.findById(option).orElseThrow().remainingQuantity shouldBe 0
    }

    @Test
    fun lostPgResponseDoesNotReleaseOrChargeAgain() {
        val option = saveOpenBookingOptionWithStock(quantity = 2)
        val command = bookingCommand(option, UUID.randomUUID().toString())
        Mockito.doThrow(IllegalStateException("PG response lost")).`when`(cardGateway).charge(anyArgument())

        shouldThrow<PaymentOutcomeUnknown> { bookingFacade.booking(command) }
        recovery.recoverBefore(LocalDateTime.now().plusSeconds(1))
        shouldThrow<ErrorException> { bookingFacade.booking(command) }.errorType shouldBe ErrorType.DUPLICATE_REQUEST

        Mockito.verify(cardGateway).charge(anyArgument())
        orderJpaRepository.findAll().single().status shouldBe OrderStatus.PENDING
        paymentJpaRepository.findAll().single().status shouldBe PaymentStatus.PENDING
        productStockJpaRepository.findById(option).orElseThrow().remainingQuantity shouldBe 1
    }

    @Test
    fun approvalWriteFailureKeepsAttemptAndPointsForReconciliation() {
        val option = saveOpenBookingOptionWithStock(quantity = 1)
        pointService.charge(1L, 30_000L)
        val command =
            bookingCommand(
                option,
                UUID.randomUUID().toString(),
                listOf(
                    PaymentCommand(PaymentMethod.Y_POINT, 30_000L, 1L),
                    PaymentCommand(PaymentMethod.CREDIT_CARD, 70_000L, 1L, mapOf("cardToken" to "card-token")),
                ),
            )
        // PG 승인 응답의 거래 ID가 DB 컬럼 길이를 초과하여 결과 저장만 실패한다.
        Mockito.doReturn(PgChargeResponse("x".repeat(101), Instant.now())).`when`(cardGateway).charge(anyArgument())

        shouldThrow<PaymentOutcomeUnknown> { bookingFacade.booking(command) }

        val order = orderJpaRepository.findAll().single()
        order.status shouldBe OrderStatus.PENDING
        val payments = paymentJpaRepository.findAllByOrderId(order.id)
        payments.single { it.method == PaymentMethod.CREDIT_CARD }.status shouldBe PaymentStatus.PENDING
        payments.single { it.method == PaymentMethod.Y_POINT }.status shouldBe PaymentStatus.APPROVED
        pointService.getPoint(1L).pointBalance shouldBe 0L
        productStockJpaRepository.findById(option).orElseThrow().remainingQuantity shouldBe 0
    }

    @Test
    fun rejectedChargeClosesAttemptAndReleasesStock() {
        val option = saveOpenBookingOptionWithStock(quantity = 1)
        val command =
            bookingCommand(
                option,
                UUID.randomUUID().toString(),
                listOf(PaymentCommand(PaymentMethod.CREDIT_CARD, 100_000L, 1L, mapOf("cardToken" to "exceeded_limit_test"))),
            )

        shouldThrow<ErrorException> { bookingFacade.booking(command) }.errorType shouldBe ErrorType.PAYMENT_DECLINED

        orderJpaRepository.findAll().single().status shouldBe OrderStatus.FAILED
        paymentJpaRepository.findAll().single().status shouldBe PaymentStatus.FAILED
        productStockJpaRepository.findById(option).orElseThrow().remainingQuantity shouldBe 1
    }

    @BeforeEach
    fun setUp() {
        paymentJpaRepository.deleteAll()
        orderProductJpaRepository.deleteAll()
        orderJpaRepository.deleteAll()
        productStockJpaRepository.deleteAll()
        bookingScheduleJpaRepository.deleteAll()
        productOptionJpaRepository.deleteAll()
        productJpaRepository.deleteAll()
        pointTransactionJpaRepository.deleteAll()
        userPointJpaRepository.deleteAll()
        Mockito.reset(stockCounterRepository)
    }

    @Test
    @DisplayName("확정된 주문 키 재사용 시 DB 차감은 롤백하고 Redis 재고만 한 번 복구한다")
    fun duplicateOrderRestoresStock() {
        val option = saveOpenBookingOptionWithStock(quantity = 2)
        Mockito.`when`(stockCounterRepository.decrement(option)).thenReturn(1L, 0L)
        val command = bookingCommand(option, UUID.randomUUID().toString())

        bookingFacade.booking(command).status shouldBe OrderStatus.CONFIRMED
        shouldThrow<ErrorException> { bookingFacade.booking(command) }.errorType shouldBe ErrorType.DUPLICATE_REQUEST

        productStockJpaRepository.findById(option).orElseThrow().remainingQuantity shouldBe 1
        orderJpaRepository.count() shouldBe 1L
        orderProductJpaRepository.count() shouldBe 1L
        val approved = paymentJpaRepository.findAll().single()
        approved.status shouldBe PaymentStatus.APPROVED
        approved.externalRequestId.isNullOrBlank() shouldBe false
        approved.pgTransactionId.isNullOrBlank() shouldBe false
        Mockito.verify(stockCounterRepository).increment(option)
    }

    @Test
    @DisplayName("Redis 장애 fallback에서 동일 주문 키 동시 요청은 하나만 확정한다")
    fun sameOrderKeyWithRedisFallback() {
        val productOptionId = saveOpenBookingOptionWithStock(quantity = 2)
        Mockito
            .`when`(stockCounterRepository.decrement(productOptionId))
            .thenThrow(RedisUnavailableException("redis down"))
        val orderKey = UUID.randomUUID().toString()
        val command = bookingCommand(productOptionId = productOptionId, orderKey = orderKey)
        val results = concurrently(2) { runCatching { bookingFacade.booking(command).status } }

        results.count { it.getOrNull() == OrderStatus.CONFIRMED } shouldBe 1
        results.count { result ->
            val exception = result.exceptionOrNull()
            exception is ErrorException && exception.errorType == ErrorType.DUPLICATE_REQUEST
        } shouldBe 1
        orderJpaRepository.findAll().count { it.status == OrderStatus.CONFIRMED } shouldBe 1
        orderProductJpaRepository.findAll().count { it.productOptionId == productOptionId } shouldBe 1
        productStockJpaRepository.findById(productOptionId).orElseThrow().remainingQuantity shouldBe 1
        paymentJpaRepository.findAll().size shouldBe 1
    }

    @Test
    @DisplayName("같은 사용자 Y 포인트 동시 결제는 잔액 범위 안에서만 확정한다")
    fun sameUserYPointConcurrentDeduct() {
        val productOptionId = saveOpenBookingOptionWithStock(quantity = 2)
        userPointJpaRepository.save(UserPointEntity(userId = 1L, pointBalance = 100_000L))
        Mockito
            .`when`(stockCounterRepository.decrement(productOptionId))
            .thenThrow(RedisUnavailableException("redis down"))
        val results =
            concurrently(2) {
                val command =
                    bookingCommand(
                        productOptionId = productOptionId,
                        orderKey = UUID.randomUUID().toString(),
                        payments = listOf(PaymentCommand(PaymentMethod.Y_POINT, 100_000L, 1L)),
                    )
                runCatching { bookingFacade.booking(command).status }
            }

        results.count { it.getOrNull() == OrderStatus.CONFIRMED } shouldBe 1
        results.count { result ->
            val exception = result.exceptionOrNull()
            exception is ErrorException && exception.errorType == ErrorType.INSUFFICIENT_POINT
        } shouldBe 1
        userPointJpaRepository.findById(1L).orElseThrow().pointBalance shouldBe 0L
        orderJpaRepository.findAll().count { it.status == OrderStatus.CONFIRMED } shouldBe 1
        orderJpaRepository.findAll().count { it.status == OrderStatus.FAILED } shouldBe 1
        productStockJpaRepository.findById(productOptionId).orElseThrow().remainingQuantity shouldBe 1
        paymentJpaRepository.findAll().size shouldBe 1
    }

    @Test
    fun concurrentRefundCreditsOnce() {
        pointService.charge(1L, 100L)
        val id = pointService.deduct(1L, 40L)

        concurrently(100) { pointService.refund(id) }

        pointService.getPoint(1L).pointBalance shouldBe 100L
        val transaction = pointTransactionJpaRepository.findAll().single()
        transaction.transactionId shouldBe id
        transaction.status shouldBe PointTransactionStatus.REFUNDED
        (transaction.refundedAt != null) shouldBe true
    }

    @Test
    @DisplayName("중복 거래 ID로 저장해도 환불한 원거래를 덮어쓰지 않는다")
    fun duplicateTransactionCannotOverwriteRefund() {
        pointService.charge(1L, 100L)
        val id = pointService.deduct(1L, 40L)
        pointService.refund(id)

        shouldThrow<DataIntegrityViolationException> {
            pointTransactionJpaRepository.save(PointTransactionEntity(id, 2L, 90L))
        }

        val original = pointTransactionJpaRepository.findById(id).orElseThrow()
        original.userId shouldBe 1L
        original.amount shouldBe 40L
        original.status shouldBe PointTransactionStatus.REFUNDED
    }

    @Test
    fun refundRollsBackWhenBalanceUpdateFails() {
        pointService.charge(1L, 100L)
        val id = pointService.deduct(1L, 40L)
        userPointJpaRepository.deleteById(1L)

        shouldThrow<ErrorException> { pointService.refund(id) }.errorType shouldBe ErrorType.USER_NOT_FOUND
        val transaction = pointTransactionJpaRepository.findById(id).orElseThrow()
        transaction.status shouldBe PointTransactionStatus.DEDUCTED
        transaction.refundedAt shouldBe null
        pointService.charge(1L, 60L)
        pointService.refund(id)
        pointService.getPoint(1L).pointBalance shouldBe 100L
    }

    @Test
    fun missingCounterUsesDbStockOnce() {
        val option = saveOpenBookingOptionWithStock(quantity = 1)
        Mockito.`when`(stockCounterRepository.decrement(option)).thenReturn(null)

        val results =
            concurrently(2) {
                runCatching { bookingFacade.booking(bookingCommand(option, UUID.randomUUID().toString())).status }
            }

        results.count { it.getOrNull() == OrderStatus.CONFIRMED } shouldBe 1
        results.count { (it.exceptionOrNull() as? ErrorException)?.errorType == ErrorType.STOCK_SOLD_OUT } shouldBe 1
        productStockJpaRepository.findById(option).orElseThrow().remainingQuantity shouldBe 0
        orderJpaRepository.count() shouldBe 1L
        Mockito.verify(stockCounterRepository, Mockito.never()).increment(option)
    }

    private fun <T> concurrently(
        count: Int,
        action: () -> T,
    ): List<T> =
        Executors.newFixedThreadPool(count).use { executor ->
            val ready = CountDownLatch(count)
            val start = CountDownLatch(1)
            val futures =
                List(count) {
                    executor.submit<T> {
                        ready.countDown()
                        start.await(10, TimeUnit.SECONDS) shouldBe true
                        action()
                    }
                }
            ready.await(5, TimeUnit.SECONDS) shouldBe true
            start.countDown()
            futures.map { it.get(10, TimeUnit.SECONDS) }
        }

    @Test
    @DisplayName("예약 상품과 일정이 모두 연결된 옵션만 조회한다")
    fun bookingOptionRequiresBookingProductAndSchedule() {
        val id = saveOpenBookingOptionWithStock(quantity = 1)
        val option = requireNotNull(productRepository.findBookingOptionById(id))
        option.id shouldBe id
        option.productName shouldBe "room"
        option.optionName shouldBe "standard"
        option.schedule.checkInAt.plusDays(1) shouldBe option.schedule.checkOutAt

        bookingScheduleJpaRepository.deleteAll()
        productRepository.findBookingOptionById(id) shouldBe null
        val goods = saveOpenBookingOptionWithStock(quantity = 1, type = ProductType.GOODS)
        productRepository.findBookingOptionById(goods) shouldBe null
    }

    private fun saveOpenBookingOptionWithStock(
        quantity: Int,
        type: ProductType = ProductType.BOOKING,
    ): Long {
        val now = LocalDateTime.now()
        val product =
            productJpaRepository.save(
                ProductEntity(
                    name = "room",
                    type = type,
                ),
            )
        val option =
            productOptionJpaRepository.save(
                ProductOptionEntity(
                    productId = product.id,
                    name = "standard",
                    price = 100_000L,
                    saleOpenAt = now.minusMinutes(1),
                ),
            )
        bookingScheduleJpaRepository.save(
            BookingScheduleEntity(
                productOptionId = option.id,
                checkInAt = now.plusDays(1),
                checkOutAt = now.plusDays(2),
            ),
        )
        productStockJpaRepository.save(
            ProductStockEntity(
                productOptionId = option.id,
                totalQuantity = quantity,
                remainingQuantity = quantity,
            ),
        )
        return option.id
    }

    private fun bookingCommand(
        productOptionId: Long,
        orderKey: String,
        payments: List<PaymentCommand> =
            listOf(
                PaymentCommand(
                    method = PaymentMethod.CREDIT_CARD,
                    amount = 100_000L,
                    userId = 1L,
                    attributes = mapOf("cardToken" to "card-token"),
                ),
            ),
    ): BookingCommand =
        BookingCommand(
            productOptionId = productOptionId,
            userId = 1L,
            totalAmount = 100_000L,
            orderKey = orderKey,
            payments = payments,
        )

    companion object {
        @JvmStatic
        @DynamicPropertySource
        fun redisProperties(registry: DynamicPropertyRegistry) {
            RedisContainerFixture.registerProperties(registry)
        }
    }
}
