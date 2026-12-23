package com.reservation.storage.redis.lock

import com.reservation.support.error.ErrorException
import com.reservation.support.error.ErrorType
import java.time.Duration
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock

/** 같은 키의 Redis 공정락에는 인스턴스당 한 요청만 진입한다. */
internal class LocalLockQueue {
    private class Entry {
        val lock = ReentrantLock(true)
        var users = 0
    }

    private val entries = ConcurrentHashMap<String, Entry>()

    val size: Int
        get() = entries.size

    fun <T> execute(
        key: String,
        waitTime: Duration,
        action: (Duration) -> T,
    ): T {
        val start = System.nanoTime()
        val budget = waitTime.toNanos()
        // 대기 시작 전부터 참조를 세어 마지막 해제와 새 요청 사이에 같은 키의 락이 둘 생기지 않게 한다.
        val entry = entries.compute(key) { _, current -> (current ?: Entry()).also { it.users++ } }!!
        try {
            val acquired =
                try {
                    measureLockPhase("local.wait") {
                        entry.lock.tryLock(budget - (System.nanoTime() - start), TimeUnit.NANOSECONDS).also { acquired = it }
                    }
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    throw ErrorException(ErrorType.LOCK_ACQUISITION_FAILED)
                }
            if (!acquired) throw ErrorException(ErrorType.LOCK_ACQUISITION_FAILED)
            try {
                val remaining = waitTime.minusNanos(System.nanoTime() - start)
                if (remaining.isNegative || remaining.isZero) throw ErrorException(ErrorType.LOCK_ACQUISITION_FAILED)
                return action(remaining)
            } finally {
                entry.lock.unlock()
            }
        } finally {
            entries.computeIfPresent(key) { _, current ->
                current.users--
                current.takeIf { it.users > 0 }
            }
        }
    }
}
