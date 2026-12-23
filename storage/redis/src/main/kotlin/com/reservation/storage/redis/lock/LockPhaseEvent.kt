package com.reservation.storage.redis.lock

import jdk.jfr.Event
import jdk.jfr.Name
import jdk.jfr.StackTrace

/** JFR에서는 같은 요청 스레드의 단계별 소요 시간을 비교한다. 락 키는 기록하지 않는다. */
@Name("fcfs.LockPhase")
@StackTrace(false)
internal class LockPhaseEvent(
    val phase: String,
) : Event() {
    var acquired: Boolean = false
}

internal inline fun <T> measureLockPhase(
    phase: String,
    block: LockPhaseEvent.() -> T,
): T {
    val event = LockPhaseEvent(phase)
    if (!event.isEnabled) return event.block()
    event.begin()
    try {
        return event.block()
    } finally {
        event.commit()
    }
}
