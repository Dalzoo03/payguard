# Flyway 전환과 테스트 격리

## 신규 DB

애플리케이션 시작 시 Flyway가 `db/migration`의 V1, V2를 순서대로 적용한 후 Hibernate가 매핑을 검증한다. `schema.sql` 자동 실행은 비활성화했다. 적용한 migration 파일은 수정하지 않고 다음 버전 파일을 추가한다.

## 기존 DB: 명시적 baseline

기존 데이터베이스에는 이 변경으로 자동 baseline이나 삭제를 수행하지 않는다. 이력이 없는 비어 있지 않은 DB에서는 시작을 거부한다.

1. 애플리케이션과 작업자를 중지한다. DB 전체를 백업하고 별도 DB에서 복원 가능한지 확인한다. 비밀번호는 명령행 인수나 저장소에 남기지 않는다.
2. `SHOW CREATE TABLE`로 기존 테이블·인덱스·제약조건을 V1과 비교한다. 이 전환의 지원 기준은 전환 직전 main의 전체 스키마다. `reserved_amount`나 외부 송금·대사 테이블 등이 빠진 예전 DB는 baseline하지 말고 필요한 변경과 기존 잔액의 원장 보완 계획을 먼저 수립한다. baseline은 스키마 일치를 검사하지 않는다.
3. 잔액·예약 금액, 거래·원장 행, 거래별 차변/대변 합계, 계좌별 원장 순액을 보관한다. 기존 불일치가 있다면 먼저 원인을 확인한다.
4. 대상 DB를 가리키는 Flyway CLI 연결 설정을 환경변수 또는 저장소 밖의 보안 설정으로 제공하고 `flyway -baselineVersion=1 baseline`을 한 번 실행한다. 대상 호스트와 DB 이름을 다시 확인한다. `baselineOnMigrate`는 켜지 않는다.
5. 애플리케이션을 시작하면 V2가 기존 외부 청산 계정 CHECK를 필요한 경우에만 확장한다. V1은 재실행하지 않는다.
6. 3번의 데이터·불변식과 대조하고 `flyway_schema_history`의 성공 이력을 확인한다. 재기동 시 추가 적용 없이 같은 데이터가 유지돼야 한다.

MySQL DDL은 일반적인 트랜잭션 롤백으로 되돌릴 수 없다. 실패 시 반복 repair나 clean 대신 적용 상태를 확인하고 백업 복원 또는 별도 수정 migration을 결정한다. 실제 기존 개발 DB의 baseline·마이그레이션은 이번 자동 테스트에서 실행하지 않는다.

## 테스트

`./gradlew clean test`는 Docker가 필요하다. MySQL 8.4와 Redis 7 컨테이너를 테스트 JVM에서 시작하며 개발 DB 연결 설정을 대체한다. Spring 컨텍스트마다 별도 DB를 만들고 매 테스트 메서드 전에 테이블 데이터를 초기화한다. Flyway 이력은 유지한다. Redis도 테스트 컨테이너에서만 비운다. 현재 테스트는 병렬 실행하지 않는다.

`FlywayMigrationTests`는 다음을 검증한다.
- 빈 DB에 V1/V2 적용 및 두 번째 migrate의 적용 건수 0.
- 전환 직전 schema.sql을 고정한 legacy fixture로 만든 기존 DB의 자동 편입 거부.
- 명시적 baseline 후 V2 적용, 재실행, 충전 잔액·원장 균형 보존.
- 이전 원장 CHECK에 EXTERNAL_CLEARING 추가.

기존 동시 송금·멱등성·롤백·정산 테스트도 동일한 격리 환경에서 실행한다. GitHub Actions는 별도 고정 포트 DB 서비스 대신 Testcontainers를 사용한다. 컨테이너 이미지 다운로드에는 네트워크가 필요하다.
