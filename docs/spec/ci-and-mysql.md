# GitHub Actions와 MySQL 예약 검증

기존 Gradle 검증과 예약 동시성 테스트를 재사용한다. 운영 코드, DB 스키마와 배포 절차는 변경하지 않는다.

## A. GitHub Actions

- main 대상 pull request와 main push에서 Java 25와 Docker를 제공하는 Linux 러너로 검증한다.
- 저장소 읽기 권한만 사용한다. 별도 DB 계정, 외부 서비스의 비밀 값, 배포 단계는 필요하지 않다.
- Gradle Wrapper로 ktlintCheck, 전체 test, domain·application의 기존 JaCoCo 라인 커버리지 80% 기준을 검사한다.
- 테스트 실패, Docker 미가동, 커버리지 미달 또는 린트 오류는 검증 실패로 처리한다.

## B. MySQL Testcontainers

- H2 검증을 유지하고 같은 예약 동시성 테스트를 Compose와 동일한 MySQL 8.4에서도 실행한다.
- 테스트 전용 컨테이너에 Flyway 마이그레이션을 적용하고 JPA 매핑을 검증한다.
  로컬 시드와 운영 DB 설정은 사용하지 않는다. 기존 Redis 테스트 컨테이너를 재사용한다.
- MySQL 연결과 REPEATABLE READ 격리 수준을 확인해 H2로 잘못 연결된 경우 실패시킨다.
- 표준 test 태스크에서 자동 실행한다. Docker가 없을 때 건너뛰지 않는다.

| 검증 | 통과 기준 |
|---|---|
| 동일 주문 키 동시 요청 | 주문과 결제 각 1건, 재고 1개만 차감 |
| Redis 키 부재와 마지막 재고 경합 | 한 건만 확정, 나머지 매진, DB 잔량 0 |
| 동일 사용자 동시 포인트 결제 | 잔액 범위 내 한 건만 승인하고 실패 주문 재고 복원 |
| 동일 거래 환불 100회 | 잔액은 한 번만 복구되고 거래 한 건만 환불 완료 |
| 중복 거래 ID 및 환불 실패 | 기존 거래 보존, 잔액 복구 실패 시 상태 롤백과 재시도 성공 |

## 완료 기준

로컬에서 MySQL 테스트와 CI와 동일한 전체 검증을 통과한다.
푸시한 커밋 SHA에 해당하는 GitHub Actions 실행 결과를 확인한다.
