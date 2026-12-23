package com.reservation.storage.redis.product

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import org.redisson.Redisson
import org.redisson.api.RedissonClient
import org.redisson.config.Config
import org.testcontainers.containers.GenericContainer
import org.testcontainers.utility.DockerImageName

class StockRedisCounterRepositoryTest :
    StringSpec({
        val redisContainer =
            GenericContainer(DockerImageName.parse("redis:7-alpine"))
                .withExposedPorts(REDIS_PORT)
        lateinit var redissonClient: RedissonClient
        lateinit var repository: StockRedisCounterRepository

        beforeSpec {
            redisContainer.start()
            val config = Config()
            config
                .useSingleServer()
                .setTimeout(200)
                .setAddress("redis://${redisContainer.host}:${redisContainer.getMappedPort(REDIS_PORT)}")
            redissonClient = Redisson.create(config)
            repository = StockRedisCounterRepository(redissonClient)
        }

        afterSpec {
            redissonClient.shutdown()
            redisContainer.stop()
        }

        fun redis(vararg args: String): String = redisContainer.execInContainer("redis-cli", *args).stdout.trim()

        fun evalCount(): Long =
            redis("INFO", "commandstats")
                .lineSequence()
                .firstOrNull { it.startsWith("cmdstat_eval:") }
                ?.substringAfter("calls=")
                ?.substringBefore(',')
                ?.toLong() ?: 0L

        fun pauseWrites() {
            // 첫 명령을 200ms 응답 제한보다 오래 대기시켜 Redisson의 재전송 경로를 실행한다.
            redis("CLIENT", "PAUSE", "800", "WRITE") shouldBe "OK"
        }

        "응답 지연으로 복구 명령이 재전송되어도 한 번만 증가한다" {
            repository.initialize(4L, 0)
            val before = evalCount()
            pauseWrites()
            repository.increment(4L)

            (evalCount() - before >= 2) shouldBe true
            redissonClient.getAtomicLong("stock:4").get() shouldBe 1L
            val key = redis("KEYS", "stock-op:{stock:4}:*").lines().single()
            (redis("TTL", key).toLong() in 1..30) shouldBe true
            repository.increment(4L)
            redissonClient.getAtomicLong("stock:4").get() shouldBe 2L
        }

        "마지막 재고 차감이 재전송되면 최초 차감 결과 0을 반환한다" {
            repository.initialize(5L, 1)
            pauseWrites()
            repository.decrement(5L) shouldBe 0L
            repository.decrement(5L) shouldBe -1L
        }

        "응답 지연으로 차감 명령이 재전송되어도 한 번만 감소한다" {
            repository.initialize(6L, 10)
            pauseWrites()
            repository.decrement(6L) shouldBe 9L
            redissonClient.getAtomicLong("stock:6").get() shouldBe 9L
        }

        "매진과 키 부재 시 재전송 결과 키를 생성하지 않는다" {
            repository.initialize(7L, 0)
            repository.decrement(7L) shouldBe -1L
            repository.decrement(8L) shouldBe null
            repository.increment(8L)
            redis("KEYS", "stock-op:{stock:7}:*") shouldBe ""
            redis("KEYS", "stock-op:{stock:8}:*") shouldBe ""
        }

        "재고 카운터는 0 아래로 내려가지 않는다" {
            redissonClient.getAtomicLong("stock:1").set(1L)

            repository.decrement(1L) shouldBe 0L
            repository.decrement(1L) shouldBe -1L

            redissonClient.getAtomicLong("stock:1").get() shouldBe 0L
        }

        "재고 카운터 키가 없으면 음수 키를 만들지 않는다" {
            repository.decrement(2L) shouldBe null

            redissonClient.keys.countExists("stock:2") shouldBe 0L
        }

        "복구는 기존 키만 증가시키고 유실된 키를 만들지 않는다" {
            repository.initialize(3L, 1)
            repository.decrement(3L) shouldBe 0L
            repository.increment(3L)
            repository.decrement(3L) shouldBe 0L
            redissonClient.keys.delete("stock:3")
            repository.increment(3L)
            redissonClient.keys.countExists("stock:3") shouldBe 0L
        }
    }) {
    companion object {
        private const val REDIS_PORT = 6379
    }
}
