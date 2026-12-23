package com.reservation.api.global.initializer

import com.reservation.application.product.StockService
import com.reservation.support.extension.logger
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication
import org.springframework.boot.context.event.ApplicationReadyEvent
import org.springframework.context.event.EventListener
import org.springframework.stereotype.Component

/**
 * 애플리케이션 기동 시 모든 상품 옵션의 Redis 재고 카운터(stock:{productOptionId})를 DB 기준으로 초기화한다.
 *
 * ## 필요한 이유
 * Booking API는 3-layer 재고 보호를 사용한다.
 * - Layer 1: Redis atomic DECR — 빠른 매진 거절 (Fast-Fail)
 * - Layer 2: Redisson fair lock — DB 예약 구간 직렬화
 * - Layer 3: DB 조건부 UPDATE — 최후 정합성 보장
 *
 * 키가 없으면 해당 옵션은 초기화될 때까지 DB 조건부 차감으로 판매한다.
 * Redis만 재기동되면 이 초기화가 실행되지 않는다. 판매 중인 카운터를 덮어쓰면
 * 진행 중인 예약과 차이가 생길 수 있으므로 요청 경로에서는 재초기화하지 않는다.
 */
@Component
@ConditionalOnWebApplication
class StockCounterInitializer(
    private val stockService: StockService,
) {
    private val log by logger()

    @EventListener(ApplicationReadyEvent::class)
    fun initializeAll() {
        val stocks = stockService.getStocks()
        if (stocks.isEmpty()) {
            log.info { "초기화 대상 상품 옵션 없음" }
            return
        }

        var success = 0
        var failed = 0
        stocks.forEach { stock ->
            runCatching {
                stockService.initializeStockCounter(stock.productOptionId)
            }.onSuccess {
                success += 1
            }.onFailure { ex ->
                failed += 1
                log.error(ex) { "재고 카운터 초기화 실패 productOptionId=${stock.productOptionId}" }
            }
        }
        log.info { "재고 카운터 초기화 완료 total=${stocks.size} success=$success failed=$failed" }
    }
}
