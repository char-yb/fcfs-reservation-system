package com.reservation

import com.reservation.application.booking.PendingOrderRecovery
import org.springframework.boot.WebApplicationType
import org.springframework.boot.autoconfigure.SpringBootApplication
import org.springframework.boot.runApplication
import java.time.LocalDateTime

@SpringBootApplication
class FcfsReservationApplication

fun main(args: Array<String>) {
    if ("--recover-pending" !in args) {
        runApplication<FcfsReservationApplication>(*args)
        return
    }
    runApplication<FcfsReservationApplication>(*args) {
        setWebApplicationType(WebApplicationType.NONE)
    }.use { context ->
        context.getBean(PendingOrderRecovery::class.java).recoverBefore(LocalDateTime.now().minusMinutes(15))
    }
}
