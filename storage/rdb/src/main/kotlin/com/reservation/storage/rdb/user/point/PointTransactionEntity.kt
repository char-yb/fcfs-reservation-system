package com.reservation.storage.rdb.user.point

import com.reservation.domain.user.PointTransaction
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.Id
import jakarta.persistence.PostLoad
import jakarta.persistence.PostPersist
import jakarta.persistence.Table
import jakarta.persistence.Transient
import org.springframework.data.domain.Persistable
import java.time.LocalDateTime

enum class PointTransactionStatus {
    DEDUCTED,
    REFUNDED,
}

@Entity
@Table(name = "point_transactions")
class PointTransactionEntity(
    @Id
    @Column(name = "transaction_id", length = 100)
    val transactionId: String,
    @Column(name = "user_id", nullable = false)
    val userId: Long,
    @Column(name = "amount", nullable = false)
    val amount: Long,
    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 20)
    val status: PointTransactionStatus = PointTransactionStatus.DEDUCTED,
    @Column(name = "created_at", nullable = false, insertable = false, updatable = false)
    val createdAt: LocalDateTime? = null,
    @Column(name = "refunded_at")
    val refundedAt: LocalDateTime? = null,
) : Persistable<String> {
    // 서비스에서 ID를 발급하므로 save가 새 차감을 기존 거래에 merge하지 않도록 구분한다.
    @Transient
    private var newTransaction = true

    override fun getId(): String = transactionId

    override fun isNew(): Boolean = newTransaction

    @PostLoad
    @PostPersist
    private fun markPersisted() {
        newTransaction = false
    }

    fun toDomain(): PointTransaction = PointTransaction(transactionId, userId, amount, status == PointTransactionStatus.REFUNDED)
}
