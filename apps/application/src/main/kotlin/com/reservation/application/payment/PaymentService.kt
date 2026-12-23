package com.reservation.application.payment

import com.reservation.application.payment.command.PaymentCommand
import com.reservation.domain.outbox.CompensationFailurePayload
import com.reservation.domain.outbox.OutboxEvent
import com.reservation.domain.outbox.OutboxEventRepository
import com.reservation.domain.outbox.OutboxEventType
import com.reservation.domain.payment.Payment
import com.reservation.domain.payment.PaymentExecutionResult
import com.reservation.domain.payment.PaymentMethod
import com.reservation.domain.payment.PaymentRepository
import com.reservation.domain.payment.PaymentStatus
import com.reservation.support.error.ErrorException
import com.reservation.support.error.ErrorType
import com.reservation.support.extension.logger
import com.reservation.support.money.Money
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import java.util.UUID

@Service
class PaymentService(
    private val strategyRegistry: PaymentStrategyRegistry,
    private val validator: PaymentValidator,
    private val paymentRepository: PaymentRepository,
    private val outboxEventRepository: OutboxEventRepository,
) {
    private val log by logger()

    fun validate(
        commands: List<PaymentCommand>,
        totalAmount: Money,
    ) {
        validator.validate(commands)
        validator.validateTotal(commands, totalAmount)
    }

    /*
     * 결제 실행은 외부 PG 호출과 포인트 차감을 포함한다.
     * 상위 DB 트랜잭션에 묶이면 원격 호출 시간만큼 커넥션과 락을 점유하므로 기존 트랜잭션을 중단한다.
     */
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    fun execute(
        commands: List<PaymentCommand>,
        totalAmount: Money,
        orderId: Long,
    ): List<PaymentExecutionResult> {
        validate(commands, totalAmount)

        val ordered =
            commands.sortedBy { command ->
                when (command.method) {
                    PaymentMethod.Y_POINT -> 0
                    else -> 1
                }
            }
        val results = mutableListOf<PaymentExecutionResult>()
        try {
            for (command in ordered) {
                val strategy = strategyRegistry.get(command.method)
                if (command.method == PaymentMethod.Y_POINT) {
                    val result = strategy.pay(command)
                    results.add(result)
                    paymentRepository.saveAll(
                        listOf(Payment(0L, orderId, result.method, result.amount, PaymentStatus.APPROVED, result.transactionId, null)),
                    )
                } else {
                    results.add(chargePg(orderId, command, strategy))
                }
            }
            return results.toList()
        } catch (e: PaymentOutcomeUnknown) {
            // PG 대조 전에는 포인트와 예약 재고를 임의로 반환하지 않는다.
            throw e
        } catch (e: Exception) {
            val failures = compensate(orderId, results)
            markCancelled(orderId, results - failures.toSet())
            throw e
        }
    }

    private fun chargePg(
        orderId: Long,
        command: PaymentCommand,
        strategy: PaymentStrategy,
    ): PaymentExecutionResult {
        val requestId = UUID.randomUUID().toString()
        val attempt = Payment(0L, orderId, command.method, command.amount, PaymentStatus.PENDING, null, requestId)
        // execute는 NOT_SUPPORTED이므로 saveAll의 트랜잭션은 PG 호출 전에 커밋된다.
        paymentRepository.saveAll(listOf(attempt))
        val result =
            try {
                strategy.pay(command.copy(externalRequestId = requestId))
            } catch (e: ErrorException) {
                if (e.errorType != ErrorType.PAYMENT_DECLINED && e.errorType != ErrorType.PAYMENT_METHOD_INVALID) {
                    throw PaymentOutcomeUnknown(requestId, e)
                }
                check(paymentRepository.finishAttempt(requestId, PaymentStatus.FAILED, null))
                throw e
            } catch (e: Exception) {
                throw PaymentOutcomeUnknown(requestId, e)
            }
        try {
            check(paymentRepository.finishAttempt(requestId, PaymentStatus.APPROVED, result.transactionId))
        } catch (e: Exception) {
            throw PaymentOutcomeUnknown(requestId, e)
        }
        return result
    }

    /*
     * 보상은 best-effort 취소 루프이므로 전체를 하나의 DB 트랜잭션으로 묶지 않는다.
     * 포인트 환불, 결제 상태 변경, outbox 저장처럼 DB가 필요한 작업만 각자 짧은 트랜잭션에서 처리한다.
     */
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    fun compensate(
        orderId: Long?,
        results: List<PaymentExecutionResult>,
    ): List<PaymentExecutionResult> {
        val failures = mutableListOf<PaymentExecutionResult>()
        results.reversed().forEach { result ->
            runCatching {
                strategyRegistry.get(result.method).cancel(result.transactionId)
            }.onFailure { ex ->
                failures.add(result)
                log.error(ex) { "보상 처리 실패 method=${result.method} txId=${result.transactionId}" }
                if (orderId != null) saveCompensationFailure(orderId, result, ex)
            }
        }
        return failures
    }

    fun markCancelled(
        orderId: Long,
        results: List<PaymentExecutionResult>,
    ): Int =
        paymentRepository.updateStatusByOrderIdAndTransactionIds(
            orderId = orderId,
            transactionIds = results.map { it.transactionId },
            status = PaymentStatus.CANCELLED,
        )

    private fun saveCompensationFailure(
        orderId: Long,
        result: PaymentExecutionResult,
        cause: Throwable,
    ) {
        runCatching {
            outboxEventRepository.save(
                OutboxEvent(
                    orderId = orderId,
                    eventType = OutboxEventType.COMPENSATION_FAILURE,
                    payload =
                        CompensationFailurePayload(
                            orderId = orderId,
                            method = result.method,
                            amount = result.amount,
                            pgTransactionId = result.transactionId,
                            reason = cause.message ?: cause.javaClass.simpleName,
                        ),
                ),
            )
        }.onFailure { outboxFailure ->
            log.error(outboxFailure) { "보상 실패 outbox 저장 실패 orderId=$orderId txId=${result.transactionId}" }
        }
    }
}

class PaymentOutcomeUnknown(
    requestId: String,
    cause: Exception,
) : RuntimeException("PG 결과 대조 필요 externalRequestId=$requestId", cause)
