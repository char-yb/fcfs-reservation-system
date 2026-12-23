package com.reservation.storage.rdb.payment

import com.reservation.domain.payment.MockPgLedger
import com.reservation.domain.payment.PaymentMethod
import com.reservation.domain.payment.PaymentStatus
import com.reservation.domain.payment.PgRecord
import com.reservation.support.money.Money
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Repository
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import javax.sql.DataSource

@Repository
@Transactional(propagation = Propagation.REQUIRES_NEW)
class MockPgLedgerAdapter(
    dataSource: DataSource,
) : MockPgLedger {
    private val jdbc = JdbcTemplate(dataSource)

    override fun record(charge: PgRecord) {
        jdbc.update(
            "INSERT INTO mock_pg_charges (request_id, method, amount, status, transaction_id) VALUES (?, ?, ?, ?, ?)",
            charge.requestId,
            charge.method.name,
            charge.amount.amount,
            charge.status.name,
            charge.transactionId,
        )
    }

    override fun find(requestId: String): PgRecord? =
        jdbc
            .query("SELECT * FROM mock_pg_charges WHERE request_id = ?", { row, _ ->
                PgRecord(
                    row.getString("request_id"),
                    PaymentMethod.valueOf(row.getString("method")),
                    Money(row.getBigDecimal("amount")),
                    PaymentStatus.valueOf(row.getString("status")),
                    row.getString("transaction_id"),
                )
            }, requestId)
            .singleOrNull()

    override fun cancel(transactionId: String) {
        check(jdbc.update("UPDATE mock_pg_charges SET status = 'CANCELLED' WHERE transaction_id = ?", transactionId) == 1)
    }
}
