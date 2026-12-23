package com.reservation.storage.redis.product

import com.reservation.domain.product.StockCounterRepository
import io.github.resilience4j.circuitbreaker.annotation.CircuitBreaker
import org.redisson.api.RScript
import org.redisson.api.RedissonClient
import org.redisson.client.codec.StringCodec
import org.springframework.stereotype.Repository
import java.util.UUID

@Repository
class StockRedisCounterRepository(
    private val redissonClient: RedissonClient,
) : StockCounterRepository {
    @CircuitBreaker(name = "redis")
    override fun decrement(productOptionId: Long): Long? = changeStock(productOptionId, "DECR").takeUnless { it == MISSING_KEY }

    override fun increment(productOptionId: Long) {
        changeStock(productOptionId, "INCR")
    }

    private fun changeStock(
        productOptionId: Long,
        command: String,
    ): Long {
        val stockKey = STOCK_KEY_PREFIX + productOptionId
        // Redisson이 EVAL을 재전송해도 같은 결과 키를 쓴다. 중괄호 안의 값으로 재고 키와 슬롯을 맞춘다.
        val resultKey = "stock-op:{$stockKey}:${UUID.randomUUID()}"
        return redissonClient.getScript(StringCodec.INSTANCE).eval<Long>(
            RScript.Mode.READ_WRITE,
            CHANGE_STOCK_SCRIPT,
            RScript.ReturnType.INTEGER,
            listOf(stockKey, resultKey),
            command,
        )
    }

    @CircuitBreaker(name = "redis")
    override fun initialize(
        productOptionId: Long,
        quantity: Int,
    ) {
        redissonClient.getAtomicLong(STOCK_KEY_PREFIX + productOptionId).set(quantity.toLong())
    }

    companion object {
        private const val STOCK_KEY_PREFIX = "stock:"
        private const val MISSING_KEY = -2L
        private const val RESULT_TTL_SECONDS = 30
        private const val CHANGE_STOCK_SCRIPT =
            """
            local previous = redis.call('GET', KEYS[2])
            if previous then
                return tonumber(previous)
            end

            local current = redis.call('GET', KEYS[1])
            if not current then
                return $MISSING_KEY
            end
            if ARGV[1] == 'DECR' and tonumber(current) <= 0 then
                return -1
            end

            local remaining = redis.call(ARGV[1], KEYS[1])
            redis.call('SET', KEYS[2], remaining, 'EX', $RESULT_TTL_SECONDS)
            return remaining
            """
    }
}
