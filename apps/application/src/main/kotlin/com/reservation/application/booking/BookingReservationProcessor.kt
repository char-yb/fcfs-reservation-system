package com.reservation.application.booking

import com.reservation.application.booking.command.BookingCommand
import com.reservation.domain.order.Order
import com.reservation.domain.order.OrderProduct
import com.reservation.domain.order.OrderProductRepository
import com.reservation.domain.order.OrderRepository
import com.reservation.domain.order.OrderStatus
import com.reservation.domain.product.BookingProductOption
import com.reservation.domain.product.ProductStockRepository
import com.reservation.support.error.ErrorException
import com.reservation.support.error.ErrorType
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import java.time.LocalDateTime

@Service
class BookingReservationProcessor(
    private val productStockRepository: ProductStockRepository,
    private val orderRepository: OrderRepository,
    private val orderProductRepository: OrderProductRepository,
) {
    /*
     * 분산락 내부의 DB 변경은 상위 트랜잭션에 합류하지 않는다.
     * MySQL REPEATABLE READ 환경에서 락 해제 후 커밋이 밀리면 다음 요청이 오래된 snapshot으로
     * 진입할 수 있으므로, 락 안의 변경은 독립 트랜잭션으로 시작하고 락 해제 전에 커밋한다.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    fun reserve(
        command: BookingCommand,
        bookingOption: BookingProductOption,
        redisReserved: Boolean = false,
    ): Order {
        // 정상 경로는 주문 저장 시 uk_order_key로 중복을 막고, 충돌하면 같은 트랜잭션의 차감도 롤백한다.
        if (!productStockRepository.decrementStock(command.productOptionId)) {
            // 저장까지 가지 않는 경우에도 기존 주문 키에는 중복 오류를 우선한다.
            if (orderRepository.findByOrderKey(command.orderKey) != null) throw ErrorException(ErrorType.DUPLICATE_REQUEST)
            throw ErrorException(ErrorType.STOCK_SOLD_OUT)
        }

        val order =
            orderRepository.save(
                Order(
                    id = 0L,
                    userId = command.userId,
                    totalAmount = command.totalAmount,
                    status = OrderStatus.PENDING,
                    orderKey = command.orderKey,
                    redisReserved = redisReserved,
                ),
            )
        orderProductRepository.save(
            OrderProduct.ordered(
                orderId = order.id,
                productId = bookingOption.productId,
                productOptionId = bookingOption.id,
            ),
        )
        return order
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    fun startCompensation(orderId: Long): Boolean = orderRepository.startCompensation(orderId)

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    fun confirm(orderId: Long): Order {
        val confirmed =
            orderRepository.updateStatusIfCurrent(
                id = orderId,
                currentStatus = OrderStatus.PENDING,
                nextStatus = OrderStatus.CONFIRMED,
            ) ?: throw ErrorException(ErrorType.INVALID_ORDER_STATUS_TRANSITION)
        orderProductRepository.markConfirmedByOrderId(orderId, LocalDateTime.now())
        return confirmed
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    fun failAndRelease(
        orderId: Long,
        productOptionId: Long,
    ): Order {
        val failed =
            orderRepository.updateStatusIfCurrent(
                id = orderId,
                currentStatus = OrderStatus.PENDING,
                nextStatus = OrderStatus.FAILED,
            ) ?: throw ErrorException(ErrorType.INVALID_ORDER_STATUS_TRANSITION)
        orderProductRepository.markCanceledByOrderId(orderId, LocalDateTime.now())
        productStockRepository.incrementStock(productOptionId)
        return failed
    }
}
