package com.reservation.storage.redis.lock

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import org.redisson.Redisson
import org.redisson.api.RedissonClient
import org.redisson.config.Config
import org.testcontainers.containers.GenericContainer
import org.testcontainers.utility.DockerImageName
import java.time.Duration
import java.util.concurrent.TimeUnit

class RedisLockClientTest :
    StringSpec({
        val redisContainer =
            GenericContainer(DockerImageName.parse("redis:7-alpine"))
                .withExposedPorts(REDIS_PORT)
        lateinit var redissonClient: RedissonClient
        lateinit var lockClient: RedisLockClient

        beforeSpec {
            redisContainer.start()
            val config = Config()
            config
                .useSingleServer()
                .setAddress("redis://${redisContainer.host}:${redisContainer.getMappedPort(REDIS_PORT)}")
            redissonClient = Redisson.create(config)
            lockClient = RedisLockClient(redissonClient)
        }

        afterSpec {
            redissonClient.shutdown()
            redisContainer.stop()
        }

        "예약 락은 공정 락을 사용한다" {
            val lock = lockClient.getFairLock("lock:booking:1")

            lock.javaClass.name shouldContain "RedissonFairLock"
        }

        "작업이 실패해도 공정락을 해제하고 원래 예외를 전달한다" {
            val processor = DistributedLockProcessor(lockClient)
            val key = "lock:booking:2"
            val failure = IllegalStateException("예약 실패")

            shouldThrow<IllegalStateException> {
                processor.executeWithLock(key, Duration.ofSeconds(1), Duration.ofSeconds(5)) {
                    throw failure
                }
            } shouldBe failure
            lockClient.getFairLock(key).isLocked shouldBe false
        }

        "락이 다른 소유자에게 넘어가도 새 락과 기존 작업 결과를 보존한다" {
            val processor = DistributedLockProcessor(lockClient)
            val key = "lock:booking:3"
            val lock = lockClient.getFairLock(key)
            val nextOwner = Thread.currentThread().threadId() + 1
            // lease 만료를 기다리지 않고 같은 키의 소유권 이전을 재현한다.
            try {
                val result =
                    processor.executeWithLock(key, Duration.ofSeconds(1), Duration.ofSeconds(5)) {
                        lock.forceUnlock() shouldBe true
                        lock.tryLockAsync(0, 5, TimeUnit.SECONDS, nextOwner).get() shouldBe true
                        "완료"
                    }

                result shouldBe "완료"
                lock.isHeldByThread(nextOwner) shouldBe true
            } finally {
                if (lock.isHeldByThread(nextOwner)) lock.unlockAsync(nextOwner).get()
            }
        }
    }) {
    companion object {
        private const val REDIS_PORT = 6379
    }
}
