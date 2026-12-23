# 작업 기록

작업마다 한 일, 판단과 근거, 검증 결과, 남은 제한을 남긴다.

## 프로젝트를 시작한 문제 인식

README와 설계 대화에서 정한 프로젝트의 출발점이다. 개인적인 시작 동기는 사용자가 추가로 설명하면 보완한다.

- 외부 은행이 송금을 처리했어도 응답이 유실되면 내부 시스템은 성공 여부를 알 수 없다. 무조건 재시도하거나 환불하면 중복 송금이나 금액 불일치를 만들 수 있다.
- 정상 요청 처리뿐 아니라 불확실한 거래를 추적·복구하고, 원장과 잔액을 대조해 그 결과를 검증하는 것이 목표다.
- 모의 은행 송금과 단일 애플리케이션으로 시작해 복구 흐름을 완성한다. 결제·FDS·클라우드 운영은 후속 확장으로 둔다.
- 위 내용은 목표이며 달성 증거는 각 작업의 검증 결과로 남긴다.

## 기록 방법

후속 구현·설계·트러블슈팅 기록에는 아래 내용을 해당하는 범위에서 남긴다.

- **문제·증상:** 어떤 상황에서 무엇이 잘못되었는지, 기대 동작은 무엇인지.
- **원인과 근거:** 재현 방법, 로그·코드·테스트 등 확인 근거. 미확인 원인은 가설로 표시.
- **판단:** 검토한 대안, 선택 이유, 포기한 이점과 감수한 제한.
- **해결:** 실제 변경 내용과 관련 파일·커밋. 미해결이면 현재 상태 표시.
- **검증:** 실제 실행 명령과 결과, 미검증 범위. 과거 기록의 수치를 새 검증처럼 사용하지 않음.
- **후속 과제:** 남은 위험과 다음에 해결할 조건.

프로젝트 종료 시 이 기록을 근거로 `docs/retrospective.md`에 최종 회고를 작성한다.

## 2026-12-05 · 1단계 계좌·내부 송금·원장 (`a070334`)

### 한 일
- `feat/step1-account-ledger` 브랜치 생성
- `accounts.reserved_amount`와 제약조건, `ledger_entries` 테이블 추가
- 사용자 생성, 계좌 개설·조회, 충전, 내부 송금, 거래내역 API와 테스트 구현

### 판단과 근거
| 판단 | 근거 |
| --- | --- |
| 락과 `@Version`을 넣지 않음 | 2~5단계를 미리 구현하지 말라는 요청. `AGENTS.md`의 동시성 제어 규칙은 아직 미충족 |
| `accept-float-as-int: false` | `1.5` 같은 금액이 정수로 잘리는 것을 막기 위해 |
| 테스트 사용자의 `password_hash`는 `!` | 1단계에 인증이 없어 비밀번호를 받거나 해시 의존성을 추가할 이유가 없음 |
| 실패한 요청은 `FAILED` 기록 없이 전부 롤백 | 요청한 검증이 "실패 시 전체 롤백" |
| 원장 저장소는 `save`만 노출, 엔티티는 `@Immutable` | append-only 요구. DB 직접 수정은 막지 못함 |
| 로컬 DB를 삭제하지 않고 `ALTER TABLE` 적용 | 기준선 테스트가 옛 스키마를 먼저 생성함. 요청 없는 DB 삭제는 금지 |
| 신규 설치 경로는 임시 DB `payguard_freshcheck`로 확인 후 삭제 | 기존 DB를 건드리지 않고 `schema.sql` 전체를 검증하기 위해. 임시 DB는 이 작업에서 만든 것 |
| `README.md`의 기존 미커밋 변경은 커밋에서 제외 | 작업 전부터 있던 사용자 변경 |

### 검증
- `./gradlew test`: 17개 통과 (업그레이드한 로컬 DB, 빈 임시 DB)

## 2026-12-05 · Codex 리뷰 반영 (`f4cacec`)

### 한 일
- 거래내역 페이징, 충전 API의 `local`/`test` 프로필 제한, 보강 테스트 추가

### 판단과 근거
| 판단 | 근거 |
| --- | --- |
| 리뷰 1번(동시성 제어)은 제외 | 2단계 범위라는 요청 |
| 범위를 벗어난 `size`·`page`는 400 | 값을 조용히 바꾸면 호출자가 잘못된 요청을 알기 어려움 |
| `page` 상한은 `Integer.MAX_VALUE / 100` | `page * size` offset이 int 범위를 넘지 않게 함 |
| 응답은 배열 유지 | 요청에 없는 응답 형식 변경을 피함 |
| 충전 API를 `DepositController`로 분리 | 송금·조회에 영향 없이 충전 엔드포인트만 프로필로 제한 |
| 롤백 테스트는 `deposit`의 `@Transactional`을 잠시 제거해 확인 | 처음부터 통과한 테스트가 실제로 결함을 잡는지 확인. 확인 후 원복 |

### 검증
- `./gradlew test --rerun-tasks`: 29개 통과, 실패·스킵 0

## 남은 제한
- 동시 요청 시 갱신 유실, 중복 요청의 이중 처리 가능 (2단계)
- 프로필을 지정하지 않으면 기본값 `local`이라 충전 API가 열림. 운영은 `SPRING_PROFILES_ACTIVE=prod` 필요
- `X-User-Id`는 위조 가능 (인증 없음)
- 기존 스키마의 DB는 수동 `ALTER TABLE` 필요하며, 기존 잔액의 원장은 채워지지 않음
  ```sql
  ALTER TABLE accounts
    ADD COLUMN reserved_amount BIGINT NOT NULL DEFAULT 0 AFTER balance,
    ADD CONSTRAINT chk_accounts_reserved_non_negative CHECK (reserved_amount >= 0),
    ADD CONSTRAINT chk_accounts_balance_covers_reserved CHECK (balance >= reserved_amount);
  ```
- offset 페이징이라 조회 중 새 거래가 생기면 항목이 중복되어 보일 수 있음


## 2026-12-23 · Flyway / Testcontainers 전환

- 문제: schema.sql 초기화로 기존 DB 변경 이력을 추적하기 어렵고, 공유 DB의 잔존 데이터 때문에 정산 테스트 날짜를 옮겨야 했다.
- 판단: 기존 DB를 자동 baseline하지 않고 명시적 검토·백업 후 편입한다. 실제 개발 DB에는 DDL·삭제를 실행하지 않는다.
- 변경: V1 스키마와 V2 원장 CHECK 보완 migration, Hibernate validate 유지, MySQL 8.4 / Redis 테스트 컨테이너와 메서드별 데이터 초기화, CI 고정 서비스 제거.
- 검증 과정: 첫 테스트에서 오래된 중복 class 파일과 JWT 실패 테스트가 개발 DB에 의존하는 문제가 드러났다. clean 빌드와 JWT 테스트의 컨테이너 연결로 보완했다.
- 검증 결과: `./gradlew clean test` 성공 후 최종 보강 상태에서 `./gradlew test --rerun-tasks` 재실행 성공. 69건, 실패·오류·스킵 0. 동시 송금·중복 송금·롤백·정산·마이그레이션 회귀 포함. `git diff --check` 통과. GitHub Actions 원격 실행과 실제 개발 DB baseline은 미실행.
- 실행 중 실수: 앞선 Gradle 테스트가 종료되기 전에 clean을 실행해 결과 파일 충돌이 발생했다. 모든 선행 실행 종료 후 순차 clean test 및 전체 재실행으로 확인했다.

### 커밋 전 리뷰 및 보완
- 테스트 초기화의 이름 접두사 검사만으로는 대상 식별이 약해, 생성 DB 목록과 실제 컨테이너 주소를 함께 검증하도록 보완했다.
- V2 원장 CHECK 교체의 DROP/ADD를 단일 ALTER TABLE로 묶었다.
- 보완 후 `./gradlew clean test`: 69건 통과, 실패·오류·스킵 0. `git diff --check` 통과. 기존 개발 DB는 미변경.
