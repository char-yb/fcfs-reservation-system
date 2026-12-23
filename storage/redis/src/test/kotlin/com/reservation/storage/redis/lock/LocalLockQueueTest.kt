package com.reservation.storage.redis.lock

import com.reservation.support.error.ErrorException
import com.reservation.support.error.ErrorType
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class LocalLockQueueTest :
    StringSpec({
        "같은 키는 한 요청만 진입하고 다른 키는 기다리지 않는다" {
            val queue = LocalLockQueue()
            val entered = CountDownLatch(1)
            val release = CountDownLatch(1)
            val budget = Duration.ofSeconds(2)
            Executors.newSingleThreadExecutor().use { executor ->
                val owner =
                    executor.submit {
                        queue.execute("a", budget) {
                            entered.countDown()
                            release.await(5, TimeUnit.SECONDS) shouldBe true
                        }
                    }
                try {
                    entered.await(2, TimeUnit.SECONDS) shouldBe true
                    val failure =
                        shouldThrow<ErrorException> {
                            queue.execute("a", Duration.ofMillis(20)) { error("동일 키 중복 진입") }
                        }
                    failure.errorType shouldBe ErrorType.LOCK_ACQUISITION_FAILED
                    queue.execute("b", budget) { remaining -> (remaining in Duration.ZERO..budget) shouldBe true }
                } finally {
                    release.countDown()
                }
                owner.get(2, TimeUnit.SECONDS)
            }
            queue.size shouldBe 0
        }

        "예외와 경합 이후에도 키를 정리하고 동일 키의 실행 구간은 겹치지 않는다" {
            val queue = LocalLockQueue()
            val budget = Duration.ofSeconds(3)
            shouldThrow<IllegalStateException> { queue.execute("a", budget) { error("DB rollback") } }
            queue.size shouldBe 0
            val active = AtomicInteger()
            Executors.newFixedThreadPool(8).use { executor ->
                val tasks =
                    List(100) {
                        executor.submit {
                            queue.execute("a", budget) {
                                active.incrementAndGet() shouldBe 1
                                active.decrementAndGet() shouldBe 0
                            }
                        }
                    }
                tasks.forEach { it.get(5, TimeUnit.SECONDS) }
            }
            queue.size shouldBe 0
        }
    })
