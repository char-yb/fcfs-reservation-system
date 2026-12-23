# k6 부하테스트 RUNBOOK

## 목적

Checkout API와 Booking API가 요구된 부하를 어떻게 처리하는지 검증한다.
기준 트래픽은 평시 50 TPS, 00:00 정각의 500~1000 TPS 피크다.
핵심 판정 기준은 오버셀링 방지, DB/Redis 재고 정합성, 예상 밖 오류 비율이다.

500~1000 TPS에서 실패가 발생해도 현재 단계에서는 자연스러운 결과로 본다.
이 RUNBOOK은 실패를 숨기기 위한 문서가 아니라, 리팩토링 전 기준선을 수집하고 병목을 찾기 위한 절차다.

## 1. 사전 준비

1. 저장소 루트에서 로컬 스택을 실행한다.

```bash
docker compose -f docker/docker-compose.yml up -d --build
```

2. API, MySQL, Redis 상태를 확인한다.

```bash
docker ps --format '{{.Names}} {{.Status}}'
curl -s http://localhost:8080/actuator/health
```

3. k6 설치 여부를 확인한다.

```bash
k6 version
```

로컬에 k6가 없다면 아래 중 하나를 선택한다.
k6는 Node.js 패키지가 아니라 별도 CLI 바이너리이므로 `npm install` 대상이 아니다.
상세 설치 옵션은 [Grafana k6 공식 설치 문서](https://grafana.com/docs/k6/latest/set-up/install-k6/)를 기준으로 한다.

```bash
# macOS
brew install k6

# Ubuntu/Debian
sudo gpg -k
sudo gpg --no-default-keyring --keyring /usr/share/keyrings/k6-archive-keyring.gpg --keyserver hkp://keyserver.ubuntu.com:80 --recv-keys C5AD17C747E3415A3642D57D77C6C491D6AC1D69
echo "deb [signed-by=/usr/share/keyrings/k6-archive-keyring.gpg] https://dl.k6.io/deb stable main" | sudo tee /etc/apt/sources.list.d/k6.list
sudo apt-get update
sudo apt-get install k6

# Windows
winget install k6 --source winget
```

설치 없이 Docker로 실행하려면 `k6/lib/config.js`의 `baseUrl`을 `http://host.docker.internal:8080`으로 바꾸고 다음처럼 실행한다.

```bash
docker pull grafana/k6
docker run --rm -i -v "$PWD/k6:/scripts" grafana/k6 run /scripts/scenarios/booking-spike.js
```

Linux에서 `host.docker.internal`이 동작하지 않으면 `--network host`를 붙이고 `baseUrl`은 `http://localhost:8080`으로 유지한다.

```bash
docker run --rm -i --network host -v "$PWD/k6:/scripts" grafana/k6 run /scripts/scenarios/booking-spike.js
```

4. 테스트 값을 확인한다.

- 공통 값은 `k6/lib/config.js` 상단에서 수정한다.
- Booking 피크 TPS는 `k6/scenarios/booking-spike.js`의 `peakTps`를 `500` 또는 `1000`으로 수정한다.
- `warmupDuration`은 00:00 직전 평시 구간이다.
- `rampDuration = '1s'`는 00:00 정각에 트래픽이 급등한다는 가정이다.
- `spikeDuration`은 00:00 이후 피크 유지 구간이다.
- 로컬 시드 값은 `k6/scripts/reset-local-data.sh` 상단에서 수정한다.
- 정합성 검증 대상 상품 옵션은 `k6/scripts/verify-local-invariants.sh` 상단의 `product_option_id`로 맞춘다.

### 주요 변수 설명

| 변수 | 의미 | 조정 기준 |
|---|---|---|
| `product_option_id` / `productOptionId` | 부하테스트 대상 상품 옵션 ID | 시드 스크립트, k6 공통 설정, 정합성 검증 스크립트가 모두 같은 값을 써야 한다. |
| `stock` | 한정 판매 수량 | 요구 기준은 10개다. 오버셀링 검증의 기준값이다. |
| `user_count` / `userCount` | 테스트 사용자 수 | 500~1000 TPS에서 사용자 ID가 부족하지 않도록 충분히 크게 둔다. |
| `baseTps` | 00:00 전 평시 요청률 | 요구 기준은 50 TPS다. |
| `peakTps` | 00:00 후 피크 요청률 | 500 TPS와 1000 TPS를 각각 실행해 비교한다. |
| `rampDuration` | 평시에서 피크로 전환되는 시간 | 00:00 정각 급등 가정이므로 1초로 둔다. |
| `spikeDuration` | 피크 요청률 유지 시간 | 요구 기준은 1~5분이다. 정식 검증에서는 5분을 권장한다. |
| `preAllocatedVUs` | k6가 미리 확보하는 VU 수 | `dropped_iterations`가 생기면 먼저 늘린다. |
| `maxVUs` | k6가 사용할 수 있는 최대 VU 수 | 피크 TPS에서 요청 생성기가 부족하면 늘린다. |
| `maxDroppedIterations` | 목표 요청률 미달 허용치 | 용량 검증은 0을 기준으로 보고, 리팩토링 전 기준선 수집에서는 실패 원인으로 기록한다. |

5. 각 시나리오 실행 전 데이터를 초기화한다.

```bash
./k6/scripts/reset-local-data.sh
```

## 2. Smoke 검증

고 TPS 실행 전에 짧은 저부하 실행으로 API 계약, 응답 분류, 정합성 검증 스크립트를 확인한다.
짧은 실행을 하려면 `k6/scenarios/booking-spike.js` 상단 값을 다음처럼 임시로 바꾼다.

```javascript
const baseTps = 5;
const peakTps = 20;
const warmupDuration = '5s';
const rampDuration = '1s';
const spikeDuration = '10s';
const cooldownDuration = '5s';
const preAllocatedVUs = 20;
const maxVUs = 100;
```

실행:

```bash
k6 run k6/scenarios/booking-spike.js
./k6/scripts/verify-local-invariants.sh
```

통과 기준:

- k6가 0으로 종료한다.
- `booking_unexpected_response_rate`가 1% 미만이다.
- `dropped_iterations`가 0이다.
- 정합성 검증 스크립트가 `정합성 검증 통과`를 출력한다.

## 3. 요구 부하 실행

각 실행은 반드시 `reset-local-data.sh` 이후 진행한다.

### Checkout 평시 50 TPS

`k6/scenarios/checkout-baseline.js` 상단 값:

```javascript
const baseTps = 50;
const duration = '2m';
const preAllocatedVUs = 100;
const maxVUs = 500;
```

실행:

```bash
./k6/scripts/reset-local-data.sh
k6 run --summary-export k6/results/checkout-baseline.json k6/scenarios/checkout-baseline.js
```

### Booking 피크 500 TPS

`k6/scenarios/booking-spike.js` 상단 값:

```javascript
const baseTps = 50;
const peakTps = 500;
const warmupDuration = '1m';
const rampDuration = '1s';
const spikeDuration = '5m';
const cooldownDuration = '30s';
const preAllocatedVUs = 500;
const maxVUs = 1500;
```

실행:

```bash
./k6/scripts/reset-local-data.sh
k6 run --summary-export k6/results/booking-500.json k6/scenarios/booking-spike.js
./k6/scripts/verify-local-invariants.sh
```

### Booking 피크 1000 TPS

`k6/scenarios/booking-spike.js` 상단 값:

```javascript
const baseTps = 50;
const peakTps = 1000;
const warmupDuration = '1m';
const rampDuration = '1s';
const spikeDuration = '5m';
const cooldownDuration = '30s';
const preAllocatedVUs = 800;
const maxVUs = 2500;
```

실행:

```bash
./k6/scripts/reset-local-data.sh
k6 run --summary-export k6/results/booking-1000.json k6/scenarios/booking-spike.js
./k6/scripts/verify-local-invariants.sh
```

### Checkout + Booking 혼합 00시 흐름

`k6/scenarios/midnight-mixed.js` 상단 값:

```javascript
const baseTps = 50;
const checkoutTps = 50;
const peakTps = 1000;
const mixedDuration = '6m31s';
const spikeDuration = '5m';
```

실행:

```bash
./k6/scripts/reset-local-data.sh
k6 run --summary-export k6/results/midnight-mixed.json k6/scenarios/midnight-mixed.js
./k6/scripts/verify-local-invariants.sh
```

## 4. 개별 장애/방어 시나리오

### 멱등성 동시 요청

```bash
./k6/scripts/reset-local-data.sh
k6 run --summary-export k6/results/idempotency-race.json k6/scenarios/idempotency-race.js
./k6/scripts/verify-local-invariants.sh
```

기대 결과:

- 동일 `Idempotency-Key`로 여러 요청이 들어가도 확정 주문은 최대 1건이다.
- 나머지는 `DUPLICATE_REQUEST`, `STOCK_SOLD_OUT`, `LOCK_ACQUISITION_FAILED` 같은 제어된 응답이어야 한다.

### 결제 실패 보상

```bash
./k6/scripts/reset-local-data.sh
k6 run --summary-export k6/results/payment-failure.json k6/scenarios/payment-failure.js
./k6/scripts/verify-local-invariants.sh
```

기대 결과:

- 결제 요청은 `PAYMENT_DECLINED`로 실패한다.
- 실패 주문이 생기더라도 DB 재고와 Redis 재고는 초기 수량으로 복구되어야 한다.

### Redis 중단 드릴

```bash
./k6/scripts/reset-local-data.sh
k6 run --summary-export k6/results/redis-stop.json k6/scenarios/booking-spike.js
```

실행 중 다른 터미널에서 Redis를 중단한다.

```bash
docker stop fcfs-reservation-redis
```

현재 구현 참고:
Redis fallback은 설계 목표로 문서화되어 있지만, 이 변경에서 백엔드 fallback을 구현하지는 않았다.
따라서 Redis 중단 드릴은 실패를 관찰하고 후속 리팩토링 포인트를 찾기 위한 테스트다.

## 5. 판정 기준

- `CONFIRMED` 주문 수가 `product_stock.total_quantity`를 넘지 않는다.
- `product_stock.remaining_quantity = total_quantity - confirmed_orders`가 유지된다.
- 정상 완료된 테스트 뒤 Redis `stock:{productOptionId}`가 DB remaining과 같다.
- 예상 밖 5xx 또는 알 수 없는 응답 코드가 `booking_unexpected_response_rate`에 쌓이지 않는다.
- `dropped_iterations`가 0이면 k6 부하 발생기가 목표 요청 수를 놓치지 않은 것이다.

500~1000 TPS 테스트가 실패하면 다음 정보를 남긴다.

- 실패한 TPS와 실행 시간
- `dropped_iterations`
- `http_req_duration` p95/p99
- `booking_unexpected_response_rate`
- `lock_timeout_total`
- DB/Redis 정합성 검증 결과
- API 로그의 대표 예외

## 6. 기록할 지표

- `http_reqs`와 실제 요청률
- `dropped_iterations`
- `http_req_duration` p95/p99
- `booking_success_total`
- `stock_sold_out_total`
- `duplicate_request_total`
- `payment_declined_total`
- `lock_timeout_total`
- `booking_unexpected_response_rate`
- 정합성 검증 결과: confirmed 주문 수, DB remaining, Redis stock

## 7. 조사 가이드

| 증상 | 우선 확인 |
|---|---|
| `dropped_iterations > 0` | k6 실행 머신 CPU, `preAllocatedVUs`, `maxVUs` 부족 여부 |
| `LOCK_ACQUISITION_FAILED` 급증 | Redisson fair lock wait time, DB update latency, API 로그 |
| 예상 밖 5xx | `docker logs fcfs-reservation-api --tail=300` |
| DB remaining 불일치 | `orders`, `payments`, `product_stock` 조회와 보상 처리 로그 |
| Redis stock drift | Redis `stock:{productOptionId}`와 DB remaining 비교, L1 카운터 복구 로그 |
| Checkout 실패 | `user_points` 시드 범위와 `userStartId`, `userCount` 값 |

## 8. 로컬 검증 기록

2026-04-30 로컬 Docker Compose 스택 기준으로 기록했다.
아래 결과는 스크립트 동작, 응답 분류, 정합성 검증을 확인하기 위한 단축 실행 결과다.
정식 용량 판단은 1~5분 피크 유지 테스트를 별도로 수행해야 한다.

| 검증 | 실행 프로파일 | 결과 |
|---|---|---|
| 정적 k6 검사 | 모든 scenario `k6 inspect` | 통과 |
| 저장소 검증 | `./.codex/hooks/verify.sh` | 통과 |
| 데이터 초기화와 정합성 baseline | 재고 10, 사용자 1000명 | 통과, DB remaining 10, Redis 10 |
| Checkout baseline | 5 TPS, 5초 | 통과, p95 13.67ms, dropped 0 |
| Booking smoke | 5 TPS에서 20 TPS까지, 총 25초 | 통과, confirmed 10, sold out 327, p95 19.21ms |
| 결제 실패 | 3 TPS, 5초 | 통과, declined 16, failed order 16, DB/Redis 재고 10으로 복구 |
| 멱등성 race | 동일 key로 20 TPS, 5초 | 통과, confirmed 1, duplicate 99 |
| Booking 500 TPS | 50 TPS에서 500 TPS까지, 총 25초 | 통과, confirmed 10, sold out 7863, lock timeout 1, p95 5.41ms |
| Booking 1000 TPS | 50 TPS에서 1000 TPS까지, 총 25초 | 통과, confirmed 10, sold out 15358, lock timeout 6, p95 3.01ms |
| Midnight mixed | checkout 5 TPS + booking 5~20 TPS, 총 25초 | 통과, confirmed 10, sold out 327, checkout unexpected 0% |

정식 결과를 남길 때는 3장의 500 TPS, 1000 TPS 명령을 `spikeDuration = '5m'` 상태로 실행하고 `k6/results/`의 summary export를 함께 보관한다.

## 예약 성공 경로

재고 10개의 급등 실험과 분리해 예약부터 모의 카드 승인, 주문 확정까지 측정한다.
아래 초기화 명령은 옵션 1의 주문과 결제, 사용자 1~1000의 잔액을 재설정한다. 테스트 전용 스택에서만 실행한다.

1. `k6/scenarios/booking-success.js` 상단에서 `targetTps`와 `duration`을 정한다.
2. 매 구간마다 아래 명령을 실행한다. 기본 재고 10개 대신 20,000개를 준비하며 목표 요청 수보다 재고가 커야 한다.
3. 임계값 위반으로 k6가 종료 코드 99를 반환해도 요청이 끝난 후 정합성을 확인한다.

```bash
./k6/scripts/reset-local-data.sh --booking-success
k6 run --summary-export k6/results/success.json k6/scenarios/booking-success.js
confirmed=$(python3 -c 'import json; print(int(json.load(open("k6/results/success.json"))["metrics"].get("booking_success_total", {}).get("count", 0)))')
./k6/scripts/verify-local-invariants.sh --confirmed "$confirmed"
```

`booking_success_total`의 건수와 초당 확정 수, `booking_confirmed_duration`의 p95·p99를 기록한다.
매진과 락 실패는 기존 시나리오에서 분류 가능한 응답이므로 `http_req_failed`만으로 성공 여부를 판단할 수 없다.
이 시나리오는 모든 요청이 확정되고 `dropped_iterations`가 0이어야 한다.
`--confirmed`는 기존 재고 검사에 응답·확정 건수 대조와 주문별 카드 승인 건수·금액 검사를 추가한다.

### MySQL 커밋 지연 비교

테스트 전용 로컬 스택에서 위의 `k6 run` 한 줄을 다음 명령으로 바꾼다. 초기화와 종료 후 정합성 검사는 동일하다. 저장소 루트에서 실행한다.

```bash
./k6/scripts/measure-booking-commit.sh --summary-export k6/results/success.json
```

스크립트는 로컬 MySQL 컨테이너의 root 계정으로 Performance Schema를 읽는다.
실행 전후 `fcfs_reservation`의 COMMIT 히스토그램 차이에서 표본 수, p99 버킷 상한(ms), 10ms·100ms 이상 건수를 출력한다.
다른 쓰기 요청을 중단하고 구간 중 DB 재시작이나 통계 초기화를 피한다.
락 실패로 k6가 99를 반환해도 측정 결과를 출력하고 종료 코드를 유지한다.

## 지속 처리량 측정

[측정 명세](../docs/spec/sustained-capacity.md)에 따라 예약과 조회를 분리한다. `sustained-capacity.js` 상단의 `endpoint`를 `booking` 또는 `checkout`으로 정하고 `targetRate`를 바꾼다. 예열은 30초로 하고 본 측정은 `5m`로 되돌린다.

테스트 전용 스택에서만 실행한다. `--capacity`는 옵션 1의 주문과 결제, 사용자 1~1,000의 잔액을 초기화하고 재고 40,000개를 준비한다. 한 구간의 예약 요청 수가 이보다 작아야 한다. 단계와 회차마다 결과 파일명을 바꾼다.

```bash
mkdir -p k6/results
out=k6/results/booking-30-1.json
./k6/scripts/reset-local-data.sh --capacity
k6 run --summary-export "$out" k6/scenarios/sustained-capacity.js
confirmed=$(python3 -c 'import json,sys; print(int(json.load(open(sys.argv[1]))["metrics"].get("booking_success_total", {}).get("count", 0)))' "$out")
./k6/scripts/verify-local-invariants.sh --confirmed "$confirmed"
```

임계값 미달(종료 코드 99)도 정합성을 검사한다. 조회는 확정 수가 0이고 DB·Redis 잔량이 모두 40,000이어야 한다.
`checks`는 요청당 한 번 실행한다. `passes + fails`, `iterations.count`, `http_reqs.count`가 같고 목표 요청률 × 300 이상인지 확인한다.
성공 처리량은 `iterations.rate × checks.value`이다. 전체 요청의 p99와 성공률, 누락, 정합성을 세 번 모두 통과한 최고 단계만 채택한다.

### 100 요청/초 예약 지연 진단

테스트 전용 API에서만 JVM 시작 옵션 `-XX:StartFlightRecording=name=fcfs,settings=default,maxsize=128m`을 적용한다. Actuator의 `health,metrics` 노출은 외부 포트가 없는 실험 환경으로 제한한다. 위 시나리오에서 `booking`, 100, `30s`로 예열하고 재초기화한 뒤 100, `5m`로 실행한다.

- 본 측정 직전부터 종료까지 같은 시각 기준으로 호스트 `iostat`, `vm_stat`, VM `/proc/diskstats`, `/proc/pressure/io`를 약 1초 간격으로 수집한다. 디스크는 MySQL 볼륨이 있는 장치를 확인한다.
- 컨테이너 내부에서 `/actuator/metrics/hikaricp.connections.{acquire,pending,active,timeout}`을 각각 조회하고 Redis의 `redis-cli --latency-history -i 1` 결과에 시각을 붙인다. acquire의 TOTAL_TIME 증가분을 COUNT 증가분으로 나눈다.
- MySQL은 [기존 커밋 측정 스크립트](scripts/measure-booking-commit.sh)의 버킷별 누적값을 같은 간격으로 읽고 인접 표본의 차이에서 p99 상한을 계산한다. `file_summary_by_event_name`의 binlog와 innodb_log_file은 SUM_TIMER_MISC의 차이를 사용한다.
- API 컨테이너에서 `jcmd 1 JFR.dump name=fcfs filename=/tmp/booking.jfr`로 저장한다. 덤프 복사가 지원되지 않으면 녹화가 계속되는 동안 완료된 JFR 조각만 시간순으로 복사한다. JVM 종료 시 임시 파일이 사라질 수 있다.
- JDK 25의 `jfr print --events fcfs.LockPhase,jdk.GCPhasePause booking.jfr`로 확인한다. `acquired`는 `local.wait`와 `redis.acquire`에서만 판독한다. 로컬 락 획득 직후 남은 시간이 없으면 Redis 호출 전에 실패할 수 있다. `action`은 락 안의 작업 전체이며 예약 경로에서는 트랜잭션 커밋까지 포함한다. `redis.release`는 해제 호출 시간이다.
- 예열을 제외한 시작·종료 시각과 k6 건수를 대조한다. 만료된 로컬 대기 구간과 다른 요청의 각 단계가 겹친 시간만 집계한다. GC는 다른 단계와 중첩될 수 있어 더하지 않는다.
