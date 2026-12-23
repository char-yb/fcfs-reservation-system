package com.reservation.storage.redis.lock

import com.reservation.support.error.ErrorException
import com.reservation.support.error.ErrorType
import com.reservation.support.extension.logger
import com.reservation.support.lock.DistributedLock
import org.redisson.api.RLock
import org.redisson.client.RedisException
import org.springframework.stereotype.Component
import java.time.Duration

@Component
class DistributedLockProcessor(
    private val redisLockClient: RedisLockClient,
) : DistributedLock {
    private val log by logger()
    private val localQueue = LocalLockQueue()

    override fun <T> executeWithLock(
        key: String,
        waitTime: Duration,
        leaseTime: Duration,
        action: () -> T,
    ): T =
        localQueue.execute(key, waitTime) { remaining ->
            val lock = redisLockClient.getFairLock(key)
            val acquired =
                measureLockPhase("redis.acquire") {
                    redisLockClient.tryLock(key, lock, remaining, leaseTime).also { acquired = it }
                }
            if (!acquired) throw ErrorException(ErrorType.LOCK_ACQUISITION_FAILED)
            try {
                measureLockPhase("action") { action() }
            } finally {
                measureLockPhase("redis.release") { releaseLock(key, lock) }
            }
        }

    private fun releaseLock(
        key: String,
        lock: RLock,
    ) {
        try {
            // Redisson 공정락의 해제 Lua가 현재 스레드의 소유권을 확인한 뒤 같은 실행에서 해제한다.
            lock.unlock()
        } catch (_: IllegalMonitorStateException) {
            log.warn { "분산락 소유권 변경으로 해제 생략 key=$key" }
        } catch (e: RedisException) {
            log.warn(e) { "분산락 해제 실패 key=$key, lease 만료 대기" }
        }
    }
}
