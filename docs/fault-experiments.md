# 장애 재현 실험과 결과

README의 6가지 장애 시나리오를 자동화 테스트로 재현하고, 최종 거래 상태와 원장·잔액·대사 결과를 정리한다.
여기 적은 결과는 모두 아래 실행 환경에서 `./gradlew clean test`로 실제 실행한 결과다. 처리량(TPS)·지연 시간·k6 수치는 측정하지 않았다.

## 실행 환경과 전체 결과

| 항목 | 값 |
| --- | --- |
| 실행 명령 | `docker compose up -d` 후 `./gradlew clean test` |
| 실행 일시 | 2026-12-05 (로컬 macOS, Java 21, MySQL 8.4·Redis 7 Docker Compose) |
| 결과 | `BUILD SUCCESSFUL`, 55건 실행, 실패 0 · 오류 0 · 스킵 0 |
| 클래스별 건수 | `AccountLedgerTests` 26, `ConcurrencyIdempotencyTests` 9, `ExternalTransferRecoveryTests` 11, `SettlementReconciliationTests` 5, `OutboxClaimConcurrencyTests` 1, `DepositProfileTests` 2, `PayguardApplicationTests` 1 |

공통 조건
- 테스트는 실제 MySQL에 붙는 `@SpringBootTest` 통합 테스트다. API 호출은 MockMvc, 외부 은행은 앱 내부 모의 은행(`MockBankClient`)이다.
- Outbox 스케줄러는 테스트에서 꺼 두고 `OutboxWorker.processDue()`를 직접 호출해 장애 주입 시점을 고정한다. 최대 시도 횟수는 기본값 5회다.
- "원장 잔액"은 계좌별 `ledger_entries`의 CREDIT − DEBIT 합계이며, 테스트는 계좌 `balance`와 이 값이 같은지 확인한다.

## 요약

| # | 장애 상황 | 재현 테스트 | 요청 수 / 주입 시점 | 최종 거래 상태 | 결과 |
| --- | --- | --- | --- | --- | --- |
| 1 | 같은 송금 요청 반복 | `ConcurrencyIdempotencyTests` | 같은 키 순차 2회, 동시 10회 | `COMPLETED` 1건 | 자금 이동 1회, 같은 응답 재생 |
| 2 | 같은 계좌 동시 출금 | `ConcurrencyIdempotencyTests` | 잔액 10,000원에 1,000원 출금 20건 동시 | 성공 10 · 잔액 부족 409 10 | 초과 출금 0건, 잔액 = 원장 |
| 3 | 외부 성공 후 응답 유실 | `ExternalTransferRecoveryTests` | 은행 처리 성공 직후 응답 타임아웃 | `COMPLETED` | 결과 조회로 확정, 은행 실행 1회 |
| 4 | 외부 성공 후 내부 반영 전 중단 | `ExternalTransferRecoveryTests` | 중단 직후 DB 상태를 직접 구성 | `COMPLETED` | 재처리로 확정, 은행 실행 1회 |
| 5 | 외부 지연·미확정 | `ExternalTransferRecoveryTests` | `NOT_FOUND`/`PENDING`/조회 타임아웃 × 5회 | `MANUAL_REVIEW` | 예약 자금 보존, 환불·원장 기록 없음 |
| 6 | 정산·대사 재실행·불일치 | `SettlementReconciliationTests` | 같은 날짜 2회 실행, 불일치 주입 | 거래 상태 변경 없음 | 결과 동일, 불일치 탐지·비보정 |

## 1. 같은 송금 요청 반복 전송 (멱등성)

재현 명령
```bash
./gradlew test --tests 'com.payguard.ConcurrencyIdempotencyTests'
```

| 테스트 | 조건 | 검증 결과 |
| --- | --- | --- |
| [`sequentialRetryReplaysStoredResponse`](../src/test/java/com/payguard/ConcurrencyIdempotencyTests.java#L79) | 같은 `Idempotency-Key`로 1,000원 내부 송금 2회 순차 | 두 응답 모두 201, 본문 동일. 송금 거래 1건, 출금 계좌 9,000원 = 원장 잔액 |
| [`concurrentRetriesWithSameKeyMoveMoneyOnce`](../src/test/java/com/payguard/ConcurrencyIdempotencyTests.java#L108) | 같은 키로 1,000원 송금 10건 동시 | 10건 모두 201, 같은 거래 ID. 송금 거래 1건, 잔액 9,000원 = 원장, 멱등 키 행 1건 |
| [`depositRetryReplaysStoredResponse`](../src/test/java/com/payguard/ConcurrencyIdempotencyTests.java#L94) | 같은 키로 500원 충전 2회 | 같은 응답 재생, 잔액 500원 = 원장 |
| [`sameKeyWithDifferentRequestOrUserIsConflict`](../src/test/java/com/payguard/ConcurrencyIdempotencyTests.java#L124) | 같은 키로 금액·수취 계좌·사용자·API를 바꿔 요청 | 모두 409, 추가 자금 이동 없음 |
| [`failedRequestDoesNotConsumeKey`](../src/test/java/com/payguard/ConcurrencyIdempotencyTests.java#L155) | 잔액 부족으로 실패한 키를 충전 후 재사용 | 실패는 키를 소모하지 않음. 재요청 201, 잔액 0 = 원장 |
| [`missingOrBlankKeyIsBadRequest`](../src/test/java/com/payguard/ConcurrencyIdempotencyTests.java#L144) | 키 누락·공백 | 400, 잔액 변화 없음 |

외부 송금 API도 같은 키 재요청 시 같은 202 응답을 재생하고 예약 금액이 늘지 않는다([`successfulExternalTransferReservesThenConfirms`](../src/test/java/com/payguard/ExternalTransferRecoveryTests.java#L128)).

## 2. 같은 계좌 동시 출금 (초과 출금 0건)

재현 명령
```bash
./gradlew test --tests 'com.payguard.ConcurrencyIdempotencyTests.concurrentWithdrawalsNeverOverdraw'
```

| 테스트 | 조건 | 검증 결과 |
| --- | --- | --- |
| [`concurrentWithdrawalsNeverOverdraw`](../src/test/java/com/payguard/ConcurrencyIdempotencyTests.java#L36) | 잔액 10,000원 계좌에서 서로 다른 키로 1,000원 송금 20건 동시 | 201 정확히 10건, 409 정확히 10건. 출금 계좌 0원 = 원장, 수취 계좌 10,000원 = 원장 |
| [`opposingTransfersDoNotDeadlock`](../src/test/java/com/payguard/ConcurrencyIdempotencyTests.java#L62) | 두 계좌 간 반대 방향 100원 송금 40건 동시 | 40건 모두 201(데드락 없음), 두 계좌 모두 100,000원 = 원장 |
| [`concurrentDepositsAreAllApplied`](../src/test/java/com/payguard/ConcurrencyIdempotencyTests.java#L51) | 1,000원 충전 10건 동시 | 모두 201, 잔액 10,000원 = 원장(갱신 유실 없음) |
| [`reservationCountsAgainstAvailableBalanceAndInputIsValidated`](../src/test/java/com/payguard/ExternalTransferRecoveryTests.java#L294) | 외부 송금 6,000원 예약 후 6,000원 추가 요청 | 가용 잔액 4,000원이라 409. 예약 6,000원 유지 |

## 3. 외부 성공 후 응답 유실(타임아웃) 복구

재현 명령
```bash
./gradlew test --tests 'com.payguard.ExternalTransferRecoveryTests.responseLostAfterBankSuccessIsRecoveredByStatusQuery'
```

조건: 10,000원 계좌에서 3,000원 외부 송금. 모의 은행이 송금을 실제 처리한 뒤 응답만 타임아웃(`SUCCESS_RESPONSE_LOST`)하도록 주입한다.

| 시점 | 거래 / Outbox | 잔액 / 예약 | 은행 실행 횟수 |
| --- | --- | --- | --- |
| 1차 작업 (응답 유실) | `PENDING_EXTERNAL` / `PENDING`, 재시도 1 | 10,000 / 3,000 | 1 |
| 재시도 시각 전 작업 | 변화 없음 | 10,000 / 3,000 | 1 |
| 재시도 시각 후 작업 (결과 조회 `SUCCESS`) | `COMPLETED` / `COMPLETED` | 7,000 = 원장 / 0 | 1 |

중복 송금이 없음을 은행 실행 횟수 1로 확인한다. 관련 보강 테스트:
- [`overlappingLeasesSendingSameReferenceExecuteOnceAndDebitOnce`](../src/test/java/com/payguard/ExternalTransferRecoveryTests.java#L52): lease 만료로 작업자 16개가 같은 참조 ID로 동시에 송금 요청 → 은행 실행 1회. 이후 이벤트를 다시 처리 대상으로 돌려도 원장 2행, 잔액 7,000 = 원장.
- [`concurrentWorkersSettleEachEventOnce`](../src/test/java/com/payguard/ExternalTransferRecoveryTests.java#L262): 작업자 4개 동시 실행 → 은행 실행 1회, 원장 2행.
- [`ledgerFailureDuringConfirmationRollsBackEverything`](../src/test/java/com/payguard/ExternalTransferRecoveryTests.java#L94): 은행 성공 후 두 번째 원장 저장 실패 주입 → 내부 반영 전체 롤백(거래 `PENDING_EXTERNAL`, 원장 0행, 예약 3,000 유지). 재처리 시 `COMPLETED`, 은행 실행 1회.
- [`confirmedBankFailureReleasesReservation`](../src/test/java/com/payguard/ExternalTransferRecoveryTests.java#L186): 은행 실패 확정 → `FAILED`, 예약 해제, 원장 기록 없음.

## 4. 외부 성공 후 내부 반영 전 중단 → 재시작 복구

재현 명령
```bash
./gradlew test --tests 'com.payguard.ExternalTransferRecoveryTests.restartRecoversTransfersLeftUnsettledAfterBankSuccess'
```

> [!IMPORTANT]
> 이 실험은 **실제 프로세스를 강제 종료하지 않는다.** 중단 직후 DB에 남는 상태를 테스트가 직접 만들고, 새 작업자 실행으로 복구되는지 확인하는 **DB 상태 재현 기반** 실험이다. JVM kill·컨테이너 재시작으로 확인한 결과는 아직 없다.

조건: 10,000원 계좌에서 외부 송금 2건을 만들고, 모의 은행에는 두 건 모두 성공 기록을 남긴다.
- 2,000원 건: 은행 성공 후 내부 반영 전에 중단 → 거래 `PENDING_EXTERNAL`, Outbox `PENDING`.
- 3,000원 건: 은행 호출 중 중단 → Outbox `PROCESSING`, 재시도 1, lease 만료 시각.

| 시점 | 거래 / Outbox | 잔액 / 예약 | 은행 실행 횟수 |
| --- | --- | --- | --- |
| 중단 상태 | 두 건 `PENDING_EXTERNAL` | 10,000 / 5,000 | 각 1 |
| 작업자 1회 실행 후 | 두 건 `COMPLETED` / `COMPLETED` | 5,000 = 원장 / 0 | 각 1 (재송금 없음) |

두 거래 모두 원장 2행(차변·대변)이 남는다.

## 5. 외부 시스템 지연·미확정 → `MANUAL_REVIEW`, 예약 자금 보존

재현 명령
```bash
./gradlew test --tests 'com.payguard.ExternalTransferRecoveryTests.unconfirmedResultBeyondRetryLimitGoesToManualReviewWithoutRefund'
```

[`unconfirmedResultBeyondRetryLimitGoesToManualReviewWithoutRefund`](../src/test/java/com/payguard/ExternalTransferRecoveryTests.java#L203)는 다음 3가지 미확정 상황을 파라미터로 실행한다(3건 모두 통과).

| 시나리오 | 주입 |
| --- | --- |
| `NOT_FOUND` | 송금 요청이 타임아웃되고 은행에 접수 기록 없음 |
| `PENDING` | 은행이 접수했지만 처리 중 상태가 계속됨 |
| `STATUS_TIMEOUT` | 송금 요청 타임아웃 + 결과 조회도 타임아웃 |

| 시점 | 거래 / Outbox | 잔액 / 예약 |
| --- | --- | --- |
| 1~4회차 작업 | `PENDING_EXTERNAL` / `PENDING`, 재시도 횟수 = 회차 | 10,000 / 3,000 |
| 5회차 작업 (최대 시도 도달) | `MANUAL_REVIEW` / `MANUAL_REVIEW` | 10,000 = 원장 / 3,000 |
| 이후 작업 실행 | 변화 없음 (작업자가 다시 가져가지 않음) | 10,000 / 3,000 |

외부 결과를 확정할 수 없으므로 자동 환불하지 않고 예약을 유지하며 원장 기록도 남기지 않는다. 운영자 검토 화면·처리 API는 구현하지 않았다.

## 6. 정산·대사 재실행 멱등성과 불일치 탐지(비자동보정)

재현 명령
```bash
./gradlew test --tests 'com.payguard.SettlementReconciliationTests'
```

공유 DB에서 다른 테스트와 섞이지 않도록, 테스트가 만든 거래의 `created_at`을 무작위 과거 날짜로 옮겨 그 날짜만 집계·대사한다.

| 테스트 | 조건 | 검증 결과 |
| --- | --- | --- |
| [`healthyDaySettlesExactlyAndReconcilesWithoutMismatchEvenWhenRerun`](../src/test/java/com/payguard/SettlementReconciliationTests.java#L43) | 충전 10,000 + 내부 송금 2,500 + 외부 송금 3,000(완료) | 정산 3건·15,500원 `COMPLETED`, 해당 계좌·거래 불일치 0. 정산·대사 재실행 응답 동일, 날짜별 정산·리포트 각 1행, 불일치 행 수 = 리포트 건수 |
| [`corruptedBalanceIsReportedButNotOverwrittenAndRerunDoesNotDuplicate`](../src/test/java/com/payguard/SettlementReconciliationTests.java#L73) | 잔액을 10,000 → 9,999로 직접 변조 | `BALANCE_MISMATCH`(기대 10000, 실제 9999) 1건. 잔액은 9,999 그대로(자동 보정 없음). 재실행 결과 동일, 불일치 행 중복 없음 |
| [`bankSuccessForInternallyFailedTransferIsExternalMismatch`](../src/test/java/com/payguard/SettlementReconciliationTests.java#L100) | 내부 `FAILED` 거래에 은행 성공 기록 주입 | `EXTERNAL_MISMATCH`(기대 SUCCESS, 실제 FAILED) 1건. 거래 상태 `FAILED` 유지, 재실행 결과 동일 |
| [`completedTransferWithoutBankRecordIsExternalMismatch`](../src/test/java/com/payguard/SettlementReconciliationTests.java#L131) | 내부 `COMPLETED` 건의 은행 조회 타임아웃 | `EXTERNAL_MISMATCH`(기대 UNCONFIRMED, 실제 COMPLETED) 1건 |
| [`completedTransactionWithUnbalancedLedgerIsLedgerImbalance`](../src/test/java/com/payguard/SettlementReconciliationTests.java#L155) | 차변만 있는 `COMPLETED` 거래 주입 | `LEDGER_IMBALANCE` 1건 |

정산·대사는 Spring Batch가 아니라 관리자 API(`/api/admin/settlements/run`, `/api/admin/reconciliations/run`)로 실행한다.

## 실제 트러블슈팅: Outbox claim 데드락 (`43bba03`)

증상: 4단계에서 여러 작업자가 동시에 `claimDue(1)`로 서로 다른 Outbox 이벤트를 가져올 때 MySQL 데드락이 발생했다.

원인: MySQL InnoDB 기본 격리 수준 `REPEATABLE READ`에서 `SELECT ... FOR UPDATE SKIP LOCKED` 범위 스캔이 `idx_outbox_due (status, next_retry_at)` 인덱스 끝(supremum)에 갭 락을 남긴다. 이어지는 claim `UPDATE`가 `status`·`next_retry_at`을 바꾸며 인덱스 끝 위치에 insert intention 락을 요청하는데, 다른 작업자의 갭 락과 서로 기다리면서 **서로 다른 행을 잡은 작업자끼리** 데드락이 났다.

해결: `ExternalTransferService.claimDue`를 `@Transactional(isolation = Isolation.READ_COMMITTED)`로 실행한다. `READ COMMITTED`에서는 이 갭 락을 잡지 않으며, 한 이벤트를 한 작업자만 잡는 보장은 행 락과 `SKIP LOCKED`로 유지된다.

회귀 테스트: [`OutboxClaimConcurrencyTests.concurrentSingleEventClaimsDoNotDeadlock`](../src/test/java/com/payguard/external/OutboxClaimConcurrencyTests.java#L29) — 라운드마다 이벤트 8건을 만들고 작업자 8개가 동시에 `claimDue(1)`을 호출하는 과정을 20라운드 반복한다.

```bash
./gradlew test --tests 'com.payguard.external.OutboxClaimConcurrencyTests'
```

5단계 보강: 기존 검증은 `doesNotHaveDuplicates()`뿐이라 claim 결과가 비어도 통과했다. 보강하면서 다음 두 가지를 확인했다.
- claim은 `ORDER BY next_retry_at, id`로 가져오므로, 공유 DB에 다른 테스트가 남긴 처리 대상 이벤트(예: `2000-01-01`로 당겨 둔 이벤트)가 이번 라운드 이벤트보다 먼저 잡힐 수 있다. 그래서 테스트가 라운드 이벤트의 `next_retry_at`을 `1999-01-01`로 당겨 이 8건이 정렬상 가장 앞에 오게 한다. 운영 코드는 `ExternalTransferService.request`에서 `Instant.now().truncatedTo(ChronoUnit.SECONDS)`로 초 단위로 내려 저장하므로, 소수초 없는 `TIMESTAMP` 반올림으로 새 이벤트가 미래 시각이 되지는 않는다.
- `SKIP LOCKED`는 다른 작업자가 잠깐 잠근 행을 건너뛰므로, 동시 단계에서 일부 작업자가 빈 결과를 받는 것이 실제로 관찰됐다(8개 중 5~6건만 claim). 이는 중복 방지 계약 위반이 아니라 다음 주기에 처리되는 동작이다. 그래서 동시 단계에서 최소 1건 claim과 중복 없음을 확인하고, 남은 이벤트를 순차로 가져와 **라운드 이벤트 8건이 모두 정확히 한 번씩** claim됐는지 검증한다.

## 남은 한계와 후속 확장

아래 항목은 아직 실행·측정하지 않았다.

| 항목 | 현재 상태 |
| --- | --- |
| 실제 프로세스 강제 종료 실험 | 미실행. 4번은 DB 상태 재현 기반이며 JVM kill·컨테이너 재시작으로 검증하지 않았다 |
| k6 부하 테스트·TPS·지연 시간 | 미실행. 측정 수치 없음 |
| 실제 네트워크 장애 | 미실행. 장애는 앱 내부 모의 은행 시나리오로 주입했고 별도 은행 서버·네트워크 지연은 없다 |
| 서킷 브레이커 | 미구현 |
| 인증·JWT | 미구현. `X-User-Id` 헤더로 사용자를 식별하고 계좌 소유권만 확인한다 |
| Spring Batch 정산·대사 | 미구현. 관리자 API로 실행한다 |
| `MANUAL_REVIEW` 처리 | 상태 전환까지만 구현. 운영자 확인·환불·확정 API는 없다 |
| 결제·PG 연동, FDS, 실제 금융기관 연동, Kubernetes·AWS 운영 | 후속 확장 |
| 테스트 격리 | 통합 테스트가 하나의 로컬 MySQL을 공유한다. 각 테스트는 자기 데이터로 검증 범위를 한정한다 |
