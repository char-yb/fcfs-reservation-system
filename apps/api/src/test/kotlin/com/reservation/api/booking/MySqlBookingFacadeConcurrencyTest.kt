package com.reservation.api.booking

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.test.context.ActiveProfiles
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.testcontainers.mysql.MySQLContainer
import java.sql.Connection
import javax.sql.DataSource

@ActiveProfiles("mysql-test")
class MySqlBookingFacadeConcurrencyTest : BookingFacadeConcurrencyTest() {
    @Test
    @DisplayName("예약 동시성 테스트는 MySQL의 REPEATABLE READ 격리 수준에서 실행한다")
    fun verifyDatabase(
        @Autowired dataSource: DataSource,
    ) {
        dataSource.connection.use { connection ->
            connection.metaData.databaseProductName shouldBe "MySQL"
            connection.transactionIsolation shouldBe Connection.TRANSACTION_REPEATABLE_READ
        }
    }

    companion object {
        private val mysql = MySQLContainer("mysql:8.4")

        @JvmStatic
        @DynamicPropertySource
        fun mysqlProperties(registry: DynamicPropertyRegistry) {
            mysql.start()
            registry.add("datasource.reservation.driver-class-name") { mysql.driverClassName }
            registry.add("datasource.reservation.jdbc-url") { mysql.jdbcUrl }
            registry.add("datasource.reservation.username") { mysql.username }
            registry.add("datasource.reservation.password") { mysql.password }
        }
    }
}
