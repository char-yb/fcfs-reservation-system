# Fault Tolerance & Compensation

> 본 문서는 현재 구현 기준의 Redis 장애 fallback, 결제 실패 보상, 보상 실패 기록, 부분 실패 한계를 정리한다.
> 기본 우선순위는 정합성, 공정성, 가용성 순이다.

---

## 1. 장애 시나리오와 대응 범위

| 장애 | 현재 대응 |
|---|---|
| Redis counter 장애 | `RedisUnavailableException`으로 변환 후 DB-only fallback |
| Redis lock 장애 | counter 복구 후 DB-only fallback. 이미 action이 시작된 경우 원래 예외 유지 |
| Redis circuit open | Redis 호출을 application에 `RedisUnavailableException`으로 전달 |
| 재고 소진 | `STOCK_SOLD_OUT` 반환. Redis 장애 fallback 대상 아님 |
| 로컬 또는 Redis 공정락 획득 실패 | `LOCK_ACQUISITION_FAILED` 반환. Redis 장애 fallback 대상 아님 |
| 외부 PG 명시적 실패 | 성공 결제 역순 cancel, 주문 FAILED, DB/Redis 재고 복구 |
| 보상 실패 | `outbox_events`에 `COMPENSATION_FAILURE` 기록 |
| API 서버가 결제 중 죽음 | 오래된 PENDING 주문이 남을 수 있음. PG 승인 여부와 포인트 차감 여부를 대조한 뒤 복구해야 함 |

현재 구현은 모든 장애를 자동 복구하지 않는다. 핵심 흐름에서는 오버셀링 방지와 보상 가능한 상태 기록을 우선하고, 서버 종료로 남은 미완료 주문은 장기 개선 항목에서 별도 복구 루프로 다룬다.

---

## 2. Redis 장애 감지

Redis 장애 판별은 `storage:redis` 모듈 책임이다. `apps:application`은 Redisson이나 Resilience4j 타입을 직접 알지 않고 `RedisUnavailableException`만 처리한다.

### 2.1 Circuit Breaker 위치

`@CircuitBreaker(name = "redis")`는 순수 Redis 호출에만 붙는다.

| 타입 | circuit 대상 |
|---|---|
| `StockRedisCounterRepository.decrement` | Redis Lua script 실행 |
| `StockRedisCounterRepository.initialize` | counter 초기화 |
| `RedisLockClient.getLock` | Redisson fair lock 조회 |
| `RedisLockClient.tryLock` | Redisson fair lock tryLock |

`StockRedisCounterRepository.increment`에는 circuit breaker를 두지 않는다. 보상/복구성 `INCR`은 circuit open 때문에 호출 자체가 차단되면 counter drift를 만들 수 있으므로 실제 Redis 호출을 시도하고 실패는 로그로 남긴다.

차감과 복구가 실제로 재고를 바꿀 때마다 결과 키 하나를 30초간 보관한다. 이 시간 안에 같은 Redis 명령이 재전송되면 저장된 결과를 반환한다. 키 만료·축출, 별도 호출, 모든 재시도 실패 후 DB 폴백에 따른 재고 차이는 이 방식으로 방지할 수 없다.

### 2.2 예외 변환

`RedisCircuitBreakerExceptionAspect`는 `storage:redis` 안의 circuit 대상 메서드에서 발생한 다음 예외를 `RedisUnavailableException`으로 변환한다.

| 원본 | 변환 이유 |
|---|---|
| `CallNotPermittedException` | circuit open |
| Redisson/Redis 연결·timeout 계열 예외 | application이 Redis 구현 타입을 알지 않게 하기 위함 |

### 2.3 설정

설정은 `storage/redis/src/main/resources/redis.yml`에 둔다.

```yaml
redis:
  reservation:
    command-timeout-ms: 200
    connect-timeout-ms: 1000

resilience4j:
  circuitbreaker:
    instances:
      redis:
        sliding-window-type: COUNT_BASED
        sliding-window-size: 100
        minimum-number-of-calls: 20
        failure-rate-threshold: 50
        wait-duration-in-open-state: 5s
        permitted-number-of-calls-in-half-open-state: 10
        automatic-transition-from-open-to-half-open-enabled: true
        record-exceptions:
          - org.redisson.client.RedisException
```

slow-call 기반 open 조건은 제거했다. 고부하에서 정상 Redis 응답이 느린 호출로 집계되어 DB-only fallback을 과도하게 여는 것을 막기 위해서다. 현재는 Redis command timeout/예외를 장애 판단 기준으로 둔다.

---

## 3. Redis 장애 fallback 흐름

`StockService.executeWithStockReservation`은 Redis counter와 lock을 통과하면 `true`, DB-only fallback으로 예약하면 `false`를 반환한다. 이 값은 결제 실패 후 Redis counter 복구 여부를 판단하는 데 사용한다.

```text
Redis 정상:
  Lua decrement 성공
  → lock 획득
  → BookingReservationProcessor.reserve(REQUIRES_NEW)
  → true 반환

Redis 장애:
  counter 또는 lock 호출에서 RedisUnavailableException
  → counter가 이미 차감됐다면 increment 복구
  → action이 아직 시작 전이면 fallbackAction 실행
  → false 반환
```

### 예외별 처리

| 예외 | fallback 여부 | 이유 |
|---|---|---|
| 카운터 키 부재 | 실행 | 초기화까지 DB로 처리하며 보상 INCR도 없는 키를 생성하지 않는다 |
| `RedisUnavailableException` action 시작 전 | 실행 | Redis 없이 DB 조건부 update로 정합성 유지 가능 |
| `RedisUnavailableException` action 시작 후 | 실행 안 함 | DB 예약이 이미 시작됐으므로 원래 흐름 보존 |
| `STOCK_SOLD_OUT` | 실행 안 함 | 비즈니스 결과이며 Redis 장애가 아님 |
| `LOCK_ACQUISITION_FAILED` | 실행 안 함 | Redis 장애가 아니라 대기 시간 초과 |
| 결제 실패 | 실행 안 함 | 예약은 이미 생성됐으므로 보상 흐름으로 처리 |

Redis fallback에서는 공정성과 처리량이 약해진다. 대신 DB `UPDATE ... WHERE remaining_quantity > 0`와 CHECK 제약으로 오버셀링은 막는다.

---

## 4. 결제 실패 보상

### 4.1 정상 보상 흐름

```text
1. BookingReservationProcessor.reserve
   - DB 재고 차감
   - 주문 PENDING 생성
2. PaymentService.execute
   - Y_POINT 우선 실행
   - CREDIT_CARD/Y_PAY 실행
3. 후속 결제 실패
   - 성공 결제들을 역순 cancel
   - BookingFacade가 주문 FAILED 처리
   - DB 재고 복구
   - Redis counter를 실제 차감한 경우에만 복구
4. 원래 결제 예외 반환
```

`PaymentService.execute`는 `Propagation.NOT_SUPPORTED`로 실행된다. 외부 PG 호출이나 포인트 차감이 상위 DB 트랜잭션과 묶이지 않게 하기 위함이다.

### 4.2 보상 실패

보상 실패는 추가 보상을 시도하지 않는다. 실패한 보상 대상은 `outbox_events`에 `COMPENSATION_FAILURE`로 저장한다.

저장 payload는 `CompensationFailurePayload`다.

| 필드 | 의미 |
|---|---|
| `orderId` | 주문 ID |
| `method` | 보상 실패 결제 수단 |
| `amount` | 결제 금액 |
| `pgTransactionId` | 취소 실패 transaction id |
| `reason` | 실패 사유 |

현재 구현은 outbox worker를 자동 실행하지 않는다. outbox는 사후 확인과 재처리 근거를 남기는 저장소 역할이다.

---

## 5. 주문 상태와 재고 복구

주문 상태 변경은 `OrderRepository.updateStatusIfCurrent`를 사용한다.

| 메서드 | 조건 | 결과 |
|---|---|---|
| `confirm(orderId)` | 현재 `PENDING` | `CONFIRMED` |
| `failAndRelease(orderId, productOptionId)` | 현재 `PENDING` | `FAILED`, `order_products.canceled_at`, DB 재고 +1 |

이미 `CONFIRMED` 또는 `FAILED`인 주문을 다시 바꾸려 하면 `INVALID_ORDER_STATUS_TRANSITION`을 반환한다. 이 조건부 상태 전이는 보상 흐름이 중복 호출되더라도 주문 상태를 덮어쓰지 않기 위한 방어다.

---

## 6. 부분 실패와 한계

### 6.1 결제 중 서버 종료

카드와 Y 페이는 승인 요청 전에 주문 ID, 수단, 금액, 고유한 `external_request_id`를 `payments`에 커밋한다. 토큰은 저장하지 않는다. PG 호출 중에는 DB 트랜잭션을 열지 않는다. 승인되면 같은 행에 `pg_transaction_id`와 `APPROVED`를 기록한다. 명시적 거절은 `FAILED`로 기록하고 앞서 성공한 결제를 보상한다.

응답 유실이나 승인 결과 저장 실패 시 주문과 재고를 보류한다. 아래 쿼리로 주문별 시도와 선행 포인트 결제 기록을 조회한다.

```sql
SELECT order_id, method, amount, status, external_request_id, pg_transaction_id, created_at
FROM payments
WHERE order_id = :orderId
ORDER BY id;
```

#### 복구 CLI

기존 서비스와 같은 MySQL 및 Redis 환경 변수를 설정한 별도 프로세스에서 실행한다. 아래 명령은 실제 주문을 변경한다. 로컬 기본 프로필의 인메모리 H2는 재시작 후 데이터가 유지되지 않는다.

```bash
./gradlew :apps:api:bootJar
java -jar apps/api/build/libs/api-0.0.1-SNAPSHOT.jar --spring.profiles.active=prod --recover-pending
```

실행 시점 기준 생성 후 15분이 지난 주문을 ID 순으로 100건씩 읽고 한 번 순회한 뒤 종료한다. 시간은 후보를 추리는 데만 사용한다. HTTP 서버와 기동 시 Redis 전체 초기화는 실행하지 않는다. 운영자가 실행하거나 외부 작업 실행기에서 호출한다.

| 대조 결과 | 복구 동작 |
|---|---|
| PG 승인과 결제 수단, 요청 ID, 금액, 기존 거래 ID가 일치하고 포인트 원장까지 주문 총액과 일치 | 승인 거래 ID 기록, 주문 확정, 주문 상품 확정 시각 기록. 재고 유지 |
| 포인트 전액 결제이며 해당 사용자의 차감 원장이 일치하고 미환불 | 주문 확정 |
| PG 거절 또는 취소 확인 | 차감한 포인트가 있으면 한 번만 환불하고 주문 실패, 주문 상품 취소, DB 재고 반환 |
| V8 이후 주문이 결제 전 또는 일부 포인트 차감 후 PG 시도 저장 전에 중단 | 해당 포인트만 환불하고 주문 실패 및 재고 반환 |
| PG 기록 없음, 결과 불명, 금액·사용자·원장 불일치, 승인됐지만 포인트가 이미 환불됨 | 주문 보류. 재승인이나 임의 재고 반환 금지 |
| 보상 시작 표시가 있는 주문 | 자동 대조 대상에서 제외. 보상 처리 결과와 outbox를 별도 확인 |

카드와 Y 페이 모의 PG는 같은 DB의 `mock_pg_charges`에 별도 트랜잭션으로 결과를 남긴다. 실제 PG 연동 시에는 `PaymentGateway.lookup`을 해당 업체의 요청 ID 조회 API로 구현해야 한다. V8 적용 전에는 모의 PG 승인 기록이 없을 수 있다. 기존 주문에서 차감 근거가 불완전하면 운영자가 거래를 대조해야 한다.

PG 조회는 주문 트랜잭션 밖에서 수행한다. 주문 행을 잠근 뒤 조회 전후의 결제 목록과 포인트 거래를 확인한다. 주문과 결제, 포인트 환불, 주문 상품 및 DB 재고를 한 트랜잭션에 반영한다. 포인트 신규 차감과 결제 행도 함께 커밋한다. 결제 시도 저장 시 주문 잠금을 획득해 이미 종료된 주문의 결제 시작을 차단한다.

`orders.redis_reserved`가 참인 경우에만 DB 커밋 후 Redis를 한 번 증가시킨다. DB 단독 예약이나 출처가 불명확한 과거 주문에는 증가시키지 않는다. 커밋 직후 프로세스 중단이나 Redis 실패 시 DB와 카운터 차이가 남을 수 있으므로 별도 대조한다.

실행 로그에서 주문 ID와 PG 상태, 처리 결과를 확인한다. 보류는 오류 종료와 구별한다. 처리 예외가 발생하면 나머지 주문도 시도한 뒤 실패로 종료한다. 다음 쿼리로 보류 주문의 포인트 거래와 보상 진행 여부를 확인할 수 있다.

```sql
SELECT o.id, o.compensation_started, o.redis_reserved, p.method, p.amount, p.status,
       p.external_request_id, p.pg_transaction_id, t.user_id, t.amount, t.status
FROM orders o
LEFT JOIN payments p ON p.order_id = o.id
LEFT JOIN point_transactions t ON p.method = 'Y_POINT' AND t.transaction_id = p.pg_transaction_id
WHERE o.status = 'PENDING' AND o.created_at < NOW() - INTERVAL 15 MINUTE
ORDER BY o.id, p.id;
```

### 6.2 lock 보유 중 서버 종료

Redisson fair lock은 `leaseTime=5s` 후 만료된다. lock 범위가 DB 예약 구간으로 짧기 때문에 결제 전체를 lock으로 붙잡는 구조보다 영향이 작다.

서버가 lock을 보유한 채 죽더라도 최종 정합성은 DB 조건부 update와 CHECK 제약이 지킨다.

---

## 7. Redis 복구 후 counter drift

Redis 장애 + circuit OPEN 구간에 DB-only fallback으로 처리된 예약은 Redis counter를 차감하지 않는다. Redis가 복구되더라도 counter가 DB 실제 재고보다 높게 유지되어 L1/L2 보호가 정상 작동하지 않는다.

`StockCounterInitializer`는 앱 기동 시에만 counter를 초기화하므로 운영 중 Redis 복구만으로는 counter drift가 해소되지 않는다. 이때는 다음 Admin API를 호출해 DB 기준으로 counter를 재동기화해야 한다.

```
POST /api/v1/admin/stock/{productOptionId}/sync
```

이 엔드포인트는 기존 `StockService.initializeStockCounter(productOptionId)`를 호출해 DB `remaining_quantity` 값을 Redis counter에 덮어쓴다.

**주의사항:**
- Redis 복구 직후 ~ sync 호출 사이에 들어온 요청은 stale counter로 L1 통과하나, DB 조건부 UPDATE가 최후 보호선으로 동작하므로 오버셀링은 발생하지 않는다.
- 여러 인스턴스에서 동시에 호출하면 `SET` 덮어쓰기 타이밍에 따라 직전 예약이 반영되지 않을 수 있다. 단일 인스턴스에서 직렬 호출을 권장한다.
- 이 엔드포인트에는 별도 인증이 없으므로 네트워크 레벨에서 접근을 제한해야 한다.

---

## 8. 관측과 운영 체크

| 지표 | 의미 |
|---|---|
| Redis circuit state | Redis 장애 또는 circuit open 여부 |
| Redis `stock:{productOptionId}` | 빠른 매진 판단에 쓰는 L1 counter |
| DB `product_stock.remaining_quantity` | 최종 재고 기준 |
| DB confirmed orders | 실제 판매 완료 수량 |
| PENDING 주문 수 | 부분 실패 또는 결제 중단 가능성 |
| `outbox_events`의 `COMPENSATION_FAILURE` | 수동/자동 재처리 대상 |

Redis 복구 후 counter drift 여부는 운영 주기로 다음을 확인한다.

```text
redis_stock == db_remaining  # 불일치 시 /sync 호출 필요
```

k6 정합성 검증은 다음 관계를 확인한다.

```text
expected_remaining = total_quantity - confirmed_orders
db_remaining == expected_remaining
redis_stock == db_remaining
pending_orders == 0
```

Redis fallback 경로에서 확정 주문이 발생하면 일시적으로 Redis counter와 DB confirmed count의 의미가 달라질 수 있다. 그래서 운영에서는 Redis counter 자체보다 DB confirmed count와 DB remaining을 최종 기준으로 본다.

---

## 9. 테스트 전략

| 테스트 | 검증 |
|---|---|
| `StockServiceTest` | sold-out 시 counter 미복구, lock/action 실패 시 복구, Redis 장애 fallback |
| `StockRedisCounterRepositoryTest` | Lua counter가 0 아래로 내려가지 않음, 키 없음이면 음수 키 미생성 |
| `BookingReservationProcessorTest` | DB 재고 차감 + PENDING 주문 생성, 실패/확정 조건부 상태 전이 |
| `PaymentServiceTest` | Y_POINT 우선 실행, 역순 보상, 보상 실패 outbox 기록 |
| `BookingFacadeTest` | 예약 성공, 결제 실패 보상, Redis fallback 후 결제 실패 시 counter 미복구 |
| k6 + 정합성 검증 스크립트 | 500/1000 TPS 후 DB/Redis 정합성 |

최근 로컬 booking spike 결과는 다음과 같다.

| peak TPS | 성공 예약 | 정상 매진 | 기타 expected fail | unexpected | dropped | p95 | p99 | 사후 정합성 검증 |
|---:|---:|---:|---:|---:|---:|---:|---:|---|
| 500 | 10 | 160,764 | 0 | 0.00% | 0 | 4.285ms | 14.451ms | 통과 |
| 1000 | 10 | 318,514 | 0 | 0.00% | 0 | 3.275ms | 21.827ms | 통과 |

사후 정합성 검증은 두 실행 모두 `confirmed_orders=10`, `pending_orders=0`, `db_remaining=0`, `redis_stock=0`이었다. 장애 대응 관점에서 중요한 점은 실패 응답이 애플리케이션 예외나 lock timeout으로 새지 않고, 매진이라는 제어된 결과로 수렴했다는 것이다.

실행 절차는 [`05-runbook-and-validation.md`](./05-runbook-and-validation.md)를 따른다.
