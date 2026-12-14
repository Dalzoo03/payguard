# PayGuard 포트폴리오 요약 & 면접 대비 정리

## 1. 이력서 · 포트폴리오 핵심 4줄 요약

**PayGuard — 장애 복구 및 복식부기 원장 기반 송금·정산 백엔드 플랫폼** (`Java 21`, `Spring Boot`, `JPA`, `MySQL`, `Redis`, `k6`, `GitHub Actions`)

- **외부 송금 장애 복구(Outbox) & 실제 `kill -9` 검증**: 자금 예약(`reserved_amount`)·거래·Outbox를 단일 트랜잭션으로 저장하고 `FOR UPDATE SKIP LOCKED` 작업자가 독립 HTTP 모의 은행에 멱등 요청. 응답 유실·프로세스 강제 종료(`kill -9`) 후 재기동 시 **5.2~5.7초 내 `COMPLETED` 자동 복구(중복 송금 0건)** 확인. 재조회 초과 시 자동 환불을 막고 `MANUAL_REVIEW`로 격리
- **복식부기 원장 · 대사 리포트**: 모든 자금 이동을 불변 원장(차변/대변)으로 기록하고, 일일 정산(`upsert`) 및 3종 불일치(원장 균형·계좌 잔액·외부 내역)를 자동 덮어쓰기 없이 리포트하는 대사 검증 구현
- **MySQL InnoDB 갭 락 데드락 해결**: 동시 Outbox 작업자에서 발생한 `CannotAcquireLockException`을 `SHOW ENGINE INNODB STATUS`로 `REPEATABLE READ` + `FOR UPDATE SKIP LOCKED` supremum 갭 락 경합으로 규명, `claimDue`에 `READ COMMITTED` 적용 및 8스레드×20라운드 회귀 테스트 검증
- **동시성·보안·성능 실측**: 비관적 락(계좌 ID 오름차순)·`Idempotency-Key`·JWT 인증·Redis 조회 캐싱(장애 시 DB 폴백) 적용. CI **67개 테스트 통과** 및 k6 실측(동시 출금 200건 초과 출금 **0건**, 동일 키 20건 **1회 차감**, Redis 캐시 ON/OFF 비교 **RPS +133.9% · p95 -55.0%**)

---

## 2. 면접 예상 꼬리질문 & 핵심 답변 8선

### Q1. 왜 Kafka 대신 DB 기반 Outbox 작업자를 선택했나요?
- 단일 애플리케이션에서 핵심 문제인 **"DB 상태 변경과 외부 송금 요청 사이의 원자성·장애 복구"**를 가장 단순하게 보장하기 위해서입니다.
- MySQL 트랜잭션 안에 자금 예약·거래·Outbox 이벤트를 함께 기록하므로, Kafka 브로커 운영 복잡도 없이도 유실 없는 전달과 재기동 복구를 달성했습니다. 트래픽이 커져 소비자를 분리해야 할 때 Outbox 테이블을 CDC(Debezium)나 Kafka로 확장할 수 있는 구조입니다.

### Q2. 외부 은행 응답이 타임아웃 났을 때 왜 바로 환불(예약 해제)하지 않나요?
- 응답 타임아웃은 "실패"가 아니라 **"은행이 처리했는지 알 수 없는 상태"**이기 때문입니다.
- 은행에서 이미 송금이 성공했는데 우리 쪽에서 즉시 환불하면 **실제 출금 + 잔액 원복**으로 금액 불일치가 발생합니다. 그래서 `PENDING_EXTERNAL`로 예약 자금을 유지한 채 결과 조회로 확정/해제하고, 재조회 횟수를 초과해도 자동 환불하지 않고 `MANUAL_REVIEW`로 격리합니다.

### Q3. `kill -9`로 앱을 강제 종료했는데 재기동 후 왜 중복 송금이 발생하지 않았나요?
- 두 가지 안전장치가 함께 동작합니다.
  1. **Outbox lease**: 작업자가 이벤트를 잡을 때 `PROCESSING` + 만료 시각(`next_retry_at`)을 기록하므로, 강제 종료 후 lease가 만료되면 재기동된 작업자가 미완료 이벤트를 다시 회수합니다.
  2. **외부 은행 멱등 계약(`externalReferenceId`)**: 거래마다 발급한 고유 참조 ID로 요청하므로, 재기동 후 재요청이나 결과 조회가 들어가도 은행에서 실제 송금은 정확히 1회(`executionCount=1`)만 실행됩니다.

### Q4. MySQL InnoDB 갭 락 데드락은 정확히 왜 발생했고 어떻게 해결했나요?
- MySQL 기본 격리 수준(`REPEATABLE READ`)에서 여러 Outbox 작업자가 `FOR UPDATE SKIP LOCKED`로 `idx_outbox_due` 인덱스를 범위 스캔할 때 인덱스 끝(supremum)에 **갭 락**을 잡습니다.
- 직후 각 작업자가 `status=PROCESSING, next_retry_at=now+lease`로 `UPDATE`하면서 인덱스 끝에 새 키를 넣기 위해 **insert intention 락**을 요청하다 서로의 갭 락을 기다리며 데드락이 발생했습니다(`SHOW ENGINE INNODB STATUS`로 확인).
- `claimDue` 트랜잭션만 **`READ COMMITTED`**로 변경해 범위 스캔의 갭 락을 제거하고, 8스레드×20라운드 회귀 테스트(`OutboxClaimConcurrencyTests`)로 재발 방지를 검증했습니다.

### Q5. 내부 송금에서 비관적 락을 쓸 때 데드락은 어떻게 막았나요?
- A→B와 B→A 송금이 동시에 들어오면 서로 반대 순서로 락을 잡아 데드락이 발생할 수 있습니다.
- `TransactionService`에서 항상 **계좌 ID 오름차순(`min(fromId, toId)` → `max(fromId, toId)`)**으로 `PESSIMISTIC_WRITE` 락을 획득해 순환 대기를 원천 차단했고, 양방향 동시 송금 통합 테스트로 검증했습니다.

### Q6. 왜 잔액 컬럼만 쓰지 않고 복식부기 원장을 함께 두었나요?
- 잔액 컬럼(`balance`)만 덮어쓰면 장애나 버그로 금액이 틀어졌을 때 **"어느 거래에서 얼마가 왜 어긋났는지"** 추적할 수 없습니다.
- 모든 자금 이동을 불변(`@Immutable`, `save`-only) 차변/대변 원장으로 기록하면 `거래별 차변 합 == 대변 합`과 `계좌 잔액 == SUM(CREDIT) - SUM(DEBIT)`을 언제든 수학적으로 검증할 수 있습니다.

### Q7. 대사(Reconciliation)에서 불일치를 찾으면 왜 자동으로 보정하지 않나요?
- 불일치의 원인이 외부 은행 지연인지, 버그인지, 데이터 손상인지 자동 판단하기 어렵기 때문입니다.
- 원인을 모른 채 잔액을 자동으로 덮어쓰면 2차 금액 사고로 이어질 수 있으므로, 대사는 **3종 불일치(`LEDGER_IMBALANCE`, `BALANCE_MISMATCH`, `EXTERNAL_MISMATCH`)를 탐지·리포트만** 하고 실제 보정은 원인 확인 후 반대 분개로 처리하는 원칙을 따랐습니다.

### Q8. Redis 캐시 무효화와 장애 대응은 어떻게 설계했나요?
- **소유권 우선**: 캐시 조회 전에 반드시 계좌 소유권을 먼저 검증해 타인 계좌 캐시 유출을 막습니다.
- **커밋 후 무효화**: 계좌별 버전 키를 두고, DB 트랜잭션이 커밋된 뒤(`TransactionSynchronization.afterCommit`)에만 무효화해 롤백 시 불필요한 무효화를 방지합니다.
- **Fail-Open 폴백**: Redis 타임아웃(500ms)이나 연결 장애 시 예외를 격리하고 MySQL로 폴백해 조회 API와 송금 트랜잭션이 죽지 않도록 설계했습니다.
