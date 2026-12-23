package com.reservation.storage.redis.lock

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import jdk.jfr.Recording
import jdk.jfr.consumer.RecordingFile
import java.nio.file.Files
import java.time.Duration

class LockPhaseEventTest :
    StringSpec({
        "JFR은 락 획득과 작업 예외를 기록하고 원래 예외를 그대로 전달한다" {
            val file = Files.createTempFile("lock-phase", ".jfr")
            val failure = IllegalStateException("rollback")
            try {
                Recording().use { recording ->
                    recording.enable(LockPhaseEvent::class.java)
                    recording.start()
                    shouldThrow<IllegalStateException> {
                        LocalLockQueue().execute("test", Duration.ofSeconds(2)) {
                            measureLockPhase("action") { throw failure }
                        }
                    } shouldBe failure
                    recording.stop()
                    recording.dump(file)
                }
                val phases = RecordingFile.readAllEvents(file).filter { it.eventType.name == "fcfs.LockPhase" }
                phases.map { it.getString("phase") } shouldBe listOf("local.wait", "action")
                phases.first().getBoolean("acquired") shouldBe true
            } finally {
                Files.deleteIfExists(file)
            }
        }
    })
