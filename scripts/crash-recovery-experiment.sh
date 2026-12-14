#!/usr/bin/env bash
# 실제 PayGuard JVM을 kill -9로 강제 종료하고 재기동 후 Outbox 복구를 확인하는 실험.
# 전제: docker compose up -d 로 MySQL·Redis 실행, 8080·9090 포트 비어 있음. 필요 도구: java 21, python3, curl, jq.
# 성공 시 exit 0, 검증 실패 시 non-zero.
set -euo pipefail
cd "$(dirname "$0")/.."

APP_PORT=${APP_PORT:-8080}
BANK_PORT=${BANK_PORT:-9090}
APP=http://localhost:$APP_PORT
BANK=http://localhost:$BANK_PORT
LOG_DIR=${LOG_DIR:-build/crash-experiment}
LEASE_SECONDS=${LEASE_SECONDS:-5}
POLL_MS=${POLL_MS:-500}
BANK_DELAY_MS=${BANK_DELAY_MS:-4000}
# 공유 로컬 DB의 테스트 잔여 Outbox 이벤트가 실험 은행으로 흘러가지 않도록 전용 DB·Redis DB 인덱스를 쓴다.
EXP_DB=${EXP_DB:-payguard_crash}
EXP_REDIS_DB=${EXP_REDIS_DB:-1}
PASSWORD=crash-local-password   # 로컬 실험 전용, 실제 자격 증명 아님
mkdir -p "$LOG_DIR"

BANK_PID=""; APP_PID=""
cleanup() {
  [[ -n "$APP_PID" ]] && kill "$APP_PID" 2>/dev/null || true
  [[ -n "$BANK_PID" ]] && kill "$BANK_PID" 2>/dev/null || true
  wait 2>/dev/null || true
}
trap cleanup EXIT INT TERM

log() { echo "[$(date +%H:%M:%S)] $*"; }
fail() { log "FAIL: $*"; exit 1; }
now_ms() { python3 -c 'import time; print(int(time.time()*1000))'; }
wait_http() { # url timeout_sec
  for _ in $(seq 1 $(( $2 * 5 ))); do curl -sf "$1" >/dev/null 2>&1 && return 0; sleep 0.2; done
  return 1
}

for p in "$APP_PORT" "$BANK_PORT"; do
  lsof -iTCP:"$p" -sTCP:LISTEN >/dev/null 2>&1 && fail "포트 $p 사용 중 (기존 프로세스를 강제로 정리하지 않는다)"
done

log "1) ./gradlew clean bootJar"
./gradlew -q clean bootJar
JAR=$(ls build/libs/*-SNAPSHOT.jar | grep -v plain | head -1)
mkdir -p "$LOG_DIR"

start_app() { # log_file
  DB_NAME=$EXP_DB PAYGUARD_BANK_MODE=http PAYGUARD_BANK_BASE_URL=$BANK PAYGUARD_BANK_TIMEOUT=${BANK_TIMEOUT:-10s} \
    java -jar "$JAR" --server.port="$APP_PORT" \
      --spring.data.redis.database="$EXP_REDIS_DB" \
      --payguard.outbox.scheduler.enabled=true \
      --payguard.outbox.lease-seconds="$LEASE_SECONDS" \
      --payguard.outbox.poll-interval-ms="$POLL_MS" >"$1" 2>&1 &
  APP_PID=$!
  wait_http "$APP/actuator/health" 90 || fail "PayGuard 기동 실패 ($1 참고)"
}

log "   실험 전용 DB $EXP_DB 준비 (없으면 생성, 기존 데이터는 지우지 않음)"
docker compose exec -T mysql mysql -uroot -proot_local_pw -e \
  "CREATE DATABASE IF NOT EXISTS $EXP_DB; GRANT ALL PRIVILEGES ON $EXP_DB.* TO 'payguard'@'%';" 2>/dev/null \
  || fail "실험 DB 준비 실패 (docker compose up -d 확인)"

log "2) mock-bank 기동 (responseDelayMs=$BANK_DELAY_MS)"
python3 mock-bank/server.py --port "$BANK_PORT" --delay-ms "$BANK_DELAY_MS" >"$LOG_DIR/mock-bank.log" 2>&1 &
BANK_PID=$!
wait_http "$BANK/health" 10 || fail "mock-bank 기동 실패"

log "3) PayGuard 기동 (bank.mode=http, lease=${LEASE_SECONDS}s, poll=${POLL_MS}ms)"
start_app "$LOG_DIR/app-1.log"
log "   PayGuard PID=$APP_PID"

json() { curl -sS -H 'Content-Type: application/json' "$@"; }
EMAIL="crash-$(date +%s)-$RANDOM@example.test"
json -X POST "$APP/api/users" -d "{\"email\":\"$EMAIL\",\"name\":\"crash\",\"password\":\"$PASSWORD\"}" >/dev/null
TOKEN=$(json -X POST "$APP/api/auth/login" -d "{\"email\":\"$EMAIL\",\"password\":\"$PASSWORD\"}" | jq -r .accessToken)
[[ -n "$TOKEN" && "$TOKEN" != null ]] || fail "로그인 실패"
AUTH=(-H "Authorization: Bearer $TOKEN")
ACCOUNT_ID=$(json "${AUTH[@]}" -X POST "$APP/api/accounts" | jq -r .id)
json "${AUTH[@]}" -H "Idempotency-Key: dep-$EMAIL" -X POST "$APP/api/accounts/$ACCOUNT_ID/deposits" -d '{"amount":10000}' >/dev/null
log "4) 계좌 $ACCOUNT_ID 개설, 10,000원 충전"

RESP=$(json -w '\n%{http_code}' "${AUTH[@]}" -H "Idempotency-Key: ext-$EMAIL" -X POST "$APP/api/transfers/external" \
  -d "{\"fromAccountId\":$ACCOUNT_ID,\"toBankCode\":\"004\",\"toAccountNumber\":\"1234567890\",\"amount\":3000}")
CODE=$(tail -1 <<<"$RESP"); BODY=$(sed '$d' <<<"$RESP")
[[ "$CODE" == 202 ]] || fail "외부 송금 요청 응답 $CODE: $BODY"
TX_ID=$(jq -r .id <<<"$BODY"); REF=$(jq -r .externalReferenceId <<<"$BODY")
log "5) 외부 송금 3,000원 요청 202 (tx=$TX_ID, ref=$REF)"

for _ in $(seq 1 100); do
  [[ $(curl -s "$BANK/transfers/$REF" | jq -r .status) == SUCCESS ]] && break; sleep 0.05
done
BANK_STATE=$(curl -s "$BANK/transfers/$REF")
[[ $(jq -r .status <<<"$BANK_STATE") == SUCCESS ]] || fail "은행 송금 실행이 관측되지 않음"
KILLED_PID=$APP_PID
kill -9 "$KILLED_PID"; wait "$KILLED_PID" 2>/dev/null || true; APP_PID=""
log "6) 은행 실행 확인($BANK_STATE) 직후 PayGuard JVM kill -9 (PID=$KILLED_PID)"
kill -0 "$KILLED_PID" 2>/dev/null && fail "프로세스가 아직 살아 있음"

mysql_q() { docker compose exec -T mysql mysql -upayguard -ppayguard_local_pw "$EXP_DB" -N -e "$1" 2>/dev/null; }
log "7) 재기동 전 DB 상태"
PRE=$(mysql_q "SELECT t.status, o.status, o.retry_count, a.balance, a.reserved_amount FROM transactions t JOIN outbox_events o ON o.transaction_id=t.id JOIN accounts a ON a.id=t.from_account_id WHERE t.id=$TX_ID")
log "   tx / outbox / retry / balance / reserved = $PRE"
[[ $(awk '{print $1}' <<<"$PRE") == PENDING_EXTERNAL ]] || fail "재기동 전 거래가 이미 확정됨 (kill 타이밍 실패): $PRE"

curl -sf -X POST "$BANK/admin/config" -H 'Content-Type: application/json' -d '{"responseDelayMs":0}' >/dev/null
RESTART_MS=$(now_ms)
log "8) mock-bank 지연 0 설정, PayGuard 재기동"
start_app "$LOG_DIR/app-2.log"
log "   새 PayGuard PID=$APP_PID (기동 $(( $(now_ms) - RESTART_MS ))ms)"

STATUS=""
for _ in $(seq 1 120); do
  STATUS=$(curl -s "${AUTH[@]}" "$APP/api/accounts/$ACCOUNT_ID/transactions?size=20" | jq -r ".[] | select(.id==$TX_ID) | .status")
  [[ "$STATUS" == COMPLETED || "$STATUS" == FAILED || "$STATUS" == MANUAL_REVIEW ]] && break; sleep 0.5
done
RECOVERED_MS=$(( $(now_ms) - RESTART_MS ))
ACC=$(curl -s "${AUTH[@]}" "$APP/api/accounts/$ACCOUNT_ID")
BAL=$(jq -r .balance <<<"$ACC"); RES=$(jq -r .reservedAmount <<<"$ACC")
EXEC=$(curl -s "$BANK/transfers/$REF" | jq -r .executionCount)
OUTBOX=$(mysql_q "SELECT status, retry_count FROM outbox_events WHERE transaction_id=$TX_ID")
LEDGER=$(mysql_q "SELECT COUNT(*) FROM ledger_entries WHERE transaction_id=$TX_ID")

log "9) 결과: 거래=$STATUS, outbox=[$OUTBOX], 잔액=$BAL, 예약=$RES, 원장행=$LEDGER, 은행 executionCount=$EXEC"
log "   재기동 시작부터 COMPLETED 관측까지 ${RECOVERED_MS}ms (JVM 기동 + lease ${LEASE_SECONDS}s 만료 대기 포함)"
[[ "$STATUS" == COMPLETED ]] || fail "거래 상태 $STATUS"
[[ "$BAL" == 7000 ]] || fail "잔액 $BAL"
[[ "$RES" == 0 ]] || fail "예약 $RES"
[[ "$EXEC" == 1 ]] || fail "은행 실행 $EXEC회 (중복 송금)"
log "PASS: kill -9 PID=$KILLED_PID 후 재기동 복구, 잔액 7000, 예약 0, executionCount=1"
