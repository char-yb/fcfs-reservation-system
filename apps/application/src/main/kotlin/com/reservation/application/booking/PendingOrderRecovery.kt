package com.reservation.application.booking

import com.reservation.application.payment.PgGatewayRegistry
import com.reservation.application.product.StockService
import com.reservation.domain.order.PendingOrderRepository
import com.reservation.domain.payment.PaymentMethod
import com.reservation.domain.payment.PaymentRepository
import com.reservation.support.extension.logger
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import java.time.LocalDateTime

@Service
class PendingOrderRecovery(
    private val pending: PendingOrderRepository,
    private val payments: PaymentRepository,
    private val gateways: PgGatewayRegistry,
    private val writer: PendingOrderWriter,
    private val stock: StockService,
) {
    private val log by logger()

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    fun recoverBefore(cutoff: LocalDateTime) {
        var cursor = 0L
        var errors = 0
        while (true) {
            val ids = pending.candidates(cutoff, cursor)
            if (ids.isEmpty()) break
            for (id in ids) {
                try {
                    val snapshot = payments.findByOrderId(id).sortedBy { it.id }
                    val pg = snapshot.singleOrNull { it.method != PaymentMethod.Y_POINT }
                    val record = pg?.externalRequestId?.let { gateways.get(pg.method).lookup(it) }
                    // DB 커밋에 성공한 작업자만 Redis 카운터를 반환한다.
                    val result = writer.reconcile(id, snapshot, record)
                    result?.releaseRedisFor?.let { stock.releaseStockReservation(it) }
                    log.info { "주문 복구 orderId=$id pg=${record?.status} result=${result?.status ?: "보류 또는 선처리"}" }
                } catch (e: Exception) {
                    errors++
                    log.error(e) { "미완료 주문 복구 실패 orderId=$id" }
                }
            }
            cursor = ids.last()
        }
        check(errors == 0) { "주문 복구 중 오류 ${errors}건 발생" }
    }
}
