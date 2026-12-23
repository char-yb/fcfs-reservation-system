package com.reservation.application.user

import com.reservation.application.fixture.FakeUserPointRepository
import com.reservation.application.fixture.userPoint
import com.reservation.support.error.ErrorException
import com.reservation.support.error.ErrorType
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe

class UserPointServiceTest :
    StringSpec({
        "사용자 포인트를 조회한다" {
            val repository = FakeUserPointRepository(listOf(userPoint(pointBalance = 10_000L)))
            val service = UserPointService(repository)

            service.getPoint(1L).pointBalance shouldBe 10_000L
        }

        "사용자 포인트가 없으면 조회를 거부한다" {
            val service = UserPointService(FakeUserPointRepository())

            val exception =
                shouldThrow<ErrorException> {
                    service.getPoint(1L)
                }

            exception.errorType shouldBe ErrorType.USER_NOT_FOUND
        }

        "포인트를 충전한다" {
            val repository = FakeUserPointRepository(listOf(userPoint(pointBalance = 10_000L)))
            val service = UserPointService(repository)

            service.charge(userId = 1L, amount = 5_000L).pointBalance shouldBe 15_000L
        }

        "포인트가 없던 사용자도 충전하면 잔액을 생성한다" {
            val repository = FakeUserPointRepository()
            val service = UserPointService(repository)

            service.charge(userId = 1L, amount = 5_000L).pointBalance shouldBe 5_000L
        }

        "포인트를 차감하고 거래 식별자를 반환한다" {
            val repository = FakeUserPointRepository(listOf(userPoint(pointBalance = 10_000L)))
            val service = UserPointService(repository)

            val transactionId = service.deduct(userId = 1L, amount = 7_000L)

            repository.transactions[transactionId]?.amount shouldBe 7_000L
            repository.points[1L]?.pointBalance shouldBe 3_000L
        }

        "포인트 차감 대상 사용자가 없으면 거부한다" {
            val service = UserPointService(FakeUserPointRepository())

            val exception =
                shouldThrow<ErrorException> {
                    service.deduct(userId = 1L, amount = 7_000L)
                }

            exception.errorType shouldBe ErrorType.USER_NOT_FOUND
        }

        "포인트 잔액이 부족하면 차감하지 않는다" {
            val repository = FakeUserPointRepository(listOf(userPoint(pointBalance = 3_000L)))
            val service = UserPointService(repository)

            val exception =
                shouldThrow<ErrorException> {
                    service.deduct(userId = 1L, amount = 7_000L)
                }

            exception.errorType shouldBe ErrorType.INSUFFICIENT_POINT
            repository.points[1L]?.pointBalance shouldBe 3_000L
            repository.transactions.size shouldBe 0
        }

        "같은 금액의 거래도 각각 한 번만 환불한다" {
            val service = UserPointService(FakeUserPointRepository(listOf(userPoint(pointBalance = 100L))))
            val first = service.deduct(1L, 40L)
            val second = service.deduct(1L, 40L)
            repeat(100) { service.refund(first) }
            service.getPoint(1L).pointBalance shouldBe 60L
            service.refund(second)
            service.getPoint(1L).pointBalance shouldBe 100L
        }

        "미등록 거래 ID에서 사용자와 금액을 추출하지 않는다" {
            val service = UserPointService(FakeUserPointRepository(listOf(userPoint(pointBalance = 100L))))
            shouldThrow<ErrorException> { service.refund("pt_1_7000_uuid") }.errorType shouldBe ErrorType.INVALID_REQUEST
            service.getPoint(1L).pointBalance shouldBe 100L
        }

        "0과 음수는 충전하거나 차감할 수 없다" {
            val repository = FakeUserPointRepository(listOf(userPoint(pointBalance = 100L)))
            val service = UserPointService(repository)
            listOf(0L, -1L).forEach { amount ->
                shouldThrow<ErrorException> { service.charge(2L, amount) }
                shouldThrow<ErrorException> { service.charge(1L, amount) }
                shouldThrow<ErrorException> { service.deduct(1L, amount) }
            }
            repository.findByUserId(2L) shouldBe null
            service.getPoint(1L).pointBalance shouldBe 100L
            repository.transactions.size shouldBe 0
        }
    })
