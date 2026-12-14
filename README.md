# PayGuard

외부 시스템 장애와 중복 요청에도 거래를 안전하게 복구하고, 원장 대사로 금액 정합성을 검증하는 **송금·결제·정산 플랫폼**입니다.

Java와 Spring 기반의 백엔드 포트폴리오로, 정상적인 송금뿐 아니라 **"돈은 나갔는데 응답을 받지 못한 상황"**을 끝까지 처리하고 검증하는 데 초점을 둡니다.

> [!NOTE]
> 아래 주요 기능, 장애 재현 시나리오, 구현 순서는 프로젝트의 **설계 목표 및 로드맵**입니다. 실제 구현 및 검증 완료 항목은 단계별 체크리스트로 관리합니다.

## 해결하려는 문제

송금 시스템에서는 요청이 실패한 것처럼 보여도 외부 은행이나 PG에서는 이미 처리됐을 수 있습니다. 이때 무조건 재시도하면 중복 송금이, 즉시 환불하면 금액 불일치가 발생합니다.

PayGuard는 거래 상태를 추적하고 외부 처리 결과를 확인해 복구합니다. 이후 원장과 잔액을 대조해 복구 결과까지 검증합니다.

## 핵심 아키텍처 및 복구 흐름

### 외부 송금 응답 유실 복구 시퀀스

```mermaid
sequenceDiagram
    actor Client
    participant API as PayGuard API
    participant DB as MySQL (Account/Tx/Outbox/Ledger)
    participant Worker as OutboxWorker (SKIP LOCKED)
    participant Bank as Mock Bank (Idempotent)

    Client->>API: POST /api/transfers/external (JWT, Idempotency-Key)
    API->>DB: 단일 TX: 계좌 락 + reserved_amount 증가 + PENDING_EXTERNAL + Outbox(PENDING)
    API-->>Client: 202 Accepted (자금 예약 완료)

    Worker->>DB: READ COMMITTED + FOR UPDATE SKIP LOCKED (claim)
    Worker->>Bank: sendTransfer(externalReferenceId)
    Bank--xWorker: 응답 타임아웃 (은행은 이미 성공)
    Worker->>DB: PENDING_EXTERNAL 유지 + retry_count 증가 + next_retry_at 갱신

    Worker->>Bank: getTransferStatus(externalReferenceId)
    alt SUCCESS
        Bank-->>Worker: SUCCESS
        Worker->>DB: 단일 TX: balance/reserved 차감 + COMPLETED + 복식부기 원장 2건
    else FAILED
        Bank-->>Worker: FAILED
        Worker->>DB: 단일 TX: reserved 해제(balance 유지) + FAILED
    else PENDING / NOT_FOUND / 통신 오류 (재조회 초과)
        Worker->>DB: MANUAL_REVIEW 전환 (자동 환불 금지, 예약 자금 유지)
    end
```

### 외부 송금 상태 전이

```mermaid
stateDiagram-v2
    [*] --> PENDING_EXTERNAL: 자금 예약 (reserved_amount += amount)
    PENDING_EXTERNAL --> COMPLETED: 외부 SUCCESS 확정 (balance/reserved 차감 + 원장 2건)
    PENDING_EXTERNAL --> FAILED: 외부 FAILED 확정 (reserved 해제, balance 불변)
    PENDING_EXTERNAL --> MANUAL_REVIEW: 재조회 횟수 초과 (자동 환불 금지, 예약 유지)
```

## 주요 기능 (목표 범위)

| 영역 | 구현 내용 |
| --- | --- |
| 계좌 | 계좌 생성, 잔액 조회, 거래내역 조회 |
| 내부 송금 | 출금·입금·거래 기록의 원자적 처리, 잔액 부족 검증 |
| 중복·동시 요청 | 멱등성 키, 동시성 제어를 통한 중복 처리·초과 출금 방지 |
| 외부 연동 | 모의 은행 서버를 통한 외부 송금 요청과 결과 조회 (결제·PG 연동은 후속 확장) |
| 장애 복구 | Outbox 기반 요청 전달, 결과 불확실 거래 조회, 재처리·보상 |
| 원장 | 복식부기 방식으로 자금 이동 기록, 취소 시 반대 분개 기록 |
| 정산·대사 | 일일 거래 집계, 계좌 잔액·원장·외부 내역의 불일치 탐지 |

## 핵심 차별점

### 1. 결과가 불확실한 거래를 복구한다
대표 시나리오는 **외부 송금은 성공했지만 응답이 유실된 상황**입니다.

- 송금 요청, 자금 예약, Outbox 이벤트를 같은 DB 트랜잭션에 기록합니다.
- 작업자가 외부 시스템에 고유한 거래 식별자로 요청합니다.
- 응답이 타임아웃되면 거래를 `결과 확인 중` 상태로 유지합니다.
- 외부 결과를 조회해 성공이면 확정하고, 실패가 확정되면 예약 자금을 해제합니다.
- 앱이 재시작돼도 미완료 거래를 찾아 처리를 이어갑니다.
- 외부 요청은 중복 전달될 수 있다고 가정하며, 외부 시스템의 멱등 처리 및 결과 조회 계약을 모의 서버에 구현합니다.

### 2. 돈의 이동을 원장으로 설명한다
잔액 컬럼뿐 아니라 거래에 연결된 불변 원장 기록을 남깁니다.

- 거래별 차변·대변 금액 합계가 일치해야 합니다.
- 내부 송금 전후 시스템 전체 자금 총액이 보존돼야 합니다.
- 원장으로 계산한 잔액과 계좌에 저장한 잔액이 일치해야 합니다.
- 취소·보상은 기존 기록을 삭제하지 않고 반대 분개로 남깁니다.
- 정산 배치는 거래를 집계하고, 대사 배치는 불일치를 찾아 리포트합니다. 탐지된 차이를 자동으로 덮어쓰지는 않습니다.

### 3. 장애를 재현해 정합성을 증명한다
정상 요청의 처리량뿐 아니라 아래 실패 상황에서의 결과를 실험으로 검증합니다.

| 장애 상황 | 확인할 결과 |
| --- | --- |
| 같은 송금 요청을 반복 전송 | 실제 자금 이동은 한 번만 발생 |
| 같은 계좌에 동시 출금 | 잔액 부족을 초과한 출금 없음 |
| 외부 성공 후 응답 유실 | 결과 조회로 성공 확정, 중복 송금 없음 |
| 외부 성공 후 내부 반영 전 앱 종료 | 재시작 후 거래 복구 |
| 외부 시스템 지연·중단 | 거래 상태 보존, 복구 후 후속 처리 |
| 정산·대사 배치 재실행 | 중복 집계 없이 동일한 집계·대사 결과 유지 |

각 실험에는 실행 방법, 요청 수, 장애 주입 시점, 최종 거래 상태, 원장 검증 결과를 문서로 남깁니다.

## 기술 구성

- **애플리케이션**: Java 21, Spring Boot, JPA
- **데이터**: MySQL (거래·원장·Outbox의 기준 저장소)
- **캐시**: Redis (조회 캐싱부터 적용, 장애 시 동작 정책 명시)
- **배치**: Spring Batch 기반 정산·대사
- **외부 연동**: 모의 은행 서버, 서킷 브레이커
- **검증 환경**: Docker Compose, k6, 필요 시 Prometheus·Grafana

처음에는 단일 애플리케이션과 DB 기반 Outbox 작업자로 구성합니다. Kafka나 마이크로서비스 없이 핵심 복구 흐름부터 완성합니다.

## 구현 순서 (로드맵)

- [x] **1단계**: 계좌·내부 송금·원장 — 정상 송금과 롤백, 잔액 검증
- [x] **2단계**: 동시성·멱등성 — 동시 출금과 중복 요청 검증
- [x] **3단계**: 외부 송금·복구 — 모의 서버, Outbox, 결과 조회, 자금 해제
- [x] **4단계**: 정산·대사 — 집계와 불일치 탐지
- [x] **5단계**: 장애 재현·결과 문서화 — 응답 유실·앱 종료 실험과 정합성 확인 ([장애 실험 리포트](docs/fault-experiments.md))

> 결제·PG 연동, FDS와 거래 보류 심사, 실제 금융기관 연동, Kubernetes·AWS 운영은 후속 확장 범위로 둡니다.

## 검증 및 실측 요약

- **인증·보안**: `BCrypt` 회원가입 + HS256 JWT(`POST /api/auth/login`), `@AuthenticatedUser` 기반 계좌 소유권 검증, `prod` 프로필 `JWT_SECRET` 미설정 시 기동 실패(fail-fast)
- **조회 캐싱·장애 격리**: 거래내역 Redis 캐싱(계좌별 버전 키, `afterCommit` 무효화, TTL 60초) + Redis 장애 시 Fail-Open DB 폴백
- **자동화 테스트**: `./gradlew clean test` **67건 통과** (실패·오류·스킵 0건, GitHub Actions CI로 `main` push/PR 자동 검증)
- **k6 로컬 실측** ([상세 리포트](docs/fault-experiments.md)):
  - 동시 출금 200건(VUs 50): `201` 100건 · `409` 100건 · 초과 출금 **0건**
  - 동일 `Idempotency-Key` 20건 동시 요청: 20건 모두 동일 거래 ID, **정확히 1회만 차감**
  - 거래내역 조회(Redis 캐싱, VUs 20 × 30초): **93,226회**, 실패 0%, **p95 10.77ms / p99 15.94ms**
  - 거래내역 조회 캐시 OFF vs ON(동일 조건 VUs 20 × 30초): RPS **1,202 → 2,812 (+134%)**, p95 **27.37 → 12.31ms (−55%)**, p99 **37.53 → 21.02ms (−44%)**, 실패 0% (단일 머신 실측)
- **실제 `kill -9` 강제 종료 복구** (`./scripts/crash-recovery-experiment.sh`, [상세](docs/fault-experiments.md#9-실제-kill--9-강제-종료--독립-http-모의-은행-복구-실험)): 독립 HTTP 모의 은행이 송금을 실행한 직후, 응답 대기 중인 PayGuard JVM을 `kill -9` → 재기동 후 Outbox가 lease 만료 뒤 자동 복구. 2회 모두 거래 `COMPLETED`, 잔액 **7,000원**, 예약 0, 은행 실행 **1회**(중복 송금 0건), 재기동→복구 약 5.2~5.7초(lease 5초 포함, 로컬 실측)
- **트러블슈팅**: MySQL `REPEATABLE READ` + `FOR UPDATE SKIP LOCKED` 갭 락 데드락을 `SHOW ENGINE INNODB STATUS`로 규명하고 `claimDue`에 `READ COMMITTED`를 적용해 해결 ([상세 기록](docs/fault-experiments.md))

## 로컬 실행 방법

1. MySQL · Redis 실행
```bash
docker compose up -d
```

2. 애플리케이션 실행
```bash
./gradlew bootRun
```

3. 헬스 체크
```bash
curl http://localhost:8080/actuator/health
```
