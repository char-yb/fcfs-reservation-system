package com.reservation.application.booking

import com.reservation.application.booking.command.BookingCommand
import com.reservation.application.booking.result.BookingResult
import com.reservation.application.payment.PaymentOutcomeUnknown
import com.reservation.application.payment.PaymentService
import com.reservation.application.product.ProductService
import com.reservation.application.product.StockService
import com.reservation.domain.order.Order
import com.reservation.domain.payment.PaymentExecutionResult
import com.reservation.support.error.ErrorException
import com.reservation.support.error.ErrorType
import com.reservation.support.extension.logger
import org.springframework.stereotype.Component

@Component
class BookingFacade(
    private val productService: ProductService,
    private val bookingReservationProcessor: BookingReservationProcessor,
    private val paymentService: PaymentService,
    private val stockService: StockService,
) {
    private val log by logger()

    fun booking(command: BookingCommand): BookingResult {
        val bookingOption = productService.getBookingOption(command.productOptionId)
        bookingOption.validateSaleOpen()
        if (!command.totalAmount.isEqualsThan(bookingOption.price)) {
            throw ErrorException(ErrorType.ORDER_AMOUNT_INVALID)
        }

        paymentService.validate(command.payments, command.totalAmount)

        lateinit var reservedOrder: Order
        val redisCounterReserved =
            stockService.executeWithStockReservation(
                productOptionId = command.productOptionId,
                action = {
                    reservedOrder = bookingReservationProcessor.reserve(command, bookingOption, redisReserved = true)
                },
                fallbackAction = {
                    reservedOrder = bookingReservationProcessor.reserve(command, bookingOption)
                },
            )

        var paymentResults = emptyList<PaymentExecutionResult>()
        try {
            paymentResults = paymentService.execute(command.payments, command.totalAmount, reservedOrder.id)

            val confirmed = bookingReservationProcessor.confirm(reservedOrder.id)
            return BookingResult(orderId = confirmed.id, status = confirmed.status, payments = paymentResults)
        } catch (e: PaymentOutcomeUnknown) {
            log.error(e) { "결제 결과 미확정 orderId=${reservedOrder.id}" }
            throw e
        } catch (e: Exception) {
            log.warn(e) { "예약 결제/확정 실패 orderId=${reservedOrder.id}, DB 재고 복구" }
            if (paymentResults.isNotEmpty()) {
                // 복구가 이미 확정한 결제는 취소하지 않는다.
                if (!bookingReservationProcessor.startCompensation(reservedOrder.id)) throw e
                val compensationFailures = paymentService.compensate(reservedOrder.id, paymentResults)
                paymentService.markCancelled(reservedOrder.id, paymentResults - compensationFailures.toSet())
            }
            runCatching {
                bookingReservationProcessor.failAndRelease(reservedOrder.id, command.productOptionId)
            }.onSuccess {
                if (redisCounterReserved) {
                    stockService.releaseStockReservation(command.productOptionId)
                }
            }.onFailure { recoveryFailure ->
                log.error(recoveryFailure) { "예약 실패 후 DB 복구 실패 orderId=${reservedOrder.id}" }
            }
            throw e
        }
    }
}
