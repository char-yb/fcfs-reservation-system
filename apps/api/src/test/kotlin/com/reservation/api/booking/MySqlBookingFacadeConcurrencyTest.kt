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

@ActiveProfiles("prod")
class MySqlBookingFacadeConcurrencyTest : BookingFacadeConcurrencyTest() {
    @Test
    @DisplayName("MySQL 예약 풀은 자동 커밋을 끄고 REPEATABLE READ 격리 수준을 사용한다")
    fun verifyDatabase(
        @Autowired dataSource: DataSource,
    ) {
        dataSource.connection.use { connection ->
            connection.metaData.databaseProductName shouldBe "MySQL"
            connection.autoCommit shouldBe false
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
