// k6 공통 헬퍼: 테스트 사용자 가입·로그인(JWT)·계좌 개설·충전.
import http from 'k6/http';
import { check, fail } from 'k6';

export const BASE_URL = __ENV.BASE_URL || 'http://localhost:8080';
// 로컬 테스트 전용 비밀번호. 실제 자격 증명이 아니다.
const PASSWORD = __ENV.K6_PASSWORD || 'k6-local-password';

export function uniqueKey(prefix) {
  return `${prefix}-${Date.now()}-${Math.random().toString(36).slice(2, 10)}`;
}

export function authHeaders(token, extra = {}) {
  return { headers: Object.assign({ 'Content-Type': 'application/json', Authorization: `Bearer ${token}` }, extra) };
}

function expectStatus(res, status, label) {
  if (res.status !== status) {
    fail(`${label} 실패: status=${res.status} body=${res.body}`);
  }
  return res.json();
}

/** 사용자를 가입시키고 JWT를 발급받아 계좌 1개를 연다. */
export function createUserWithAccount(label) {
  const email = `${uniqueKey(`k6-${label}`)}@example.test`;
  expectStatus(
    http.post(`${BASE_URL}/api/users`, JSON.stringify({ email, name: `k6 ${label}`, password: PASSWORD }),
      { headers: { 'Content-Type': 'application/json' } }), 201, '회원가입');
  const login = expectStatus(
    http.post(`${BASE_URL}/api/auth/login`, JSON.stringify({ email, password: PASSWORD }),
      { headers: { 'Content-Type': 'application/json' } }), 200, '로그인');
  const token = login.accessToken;
  const account = expectStatus(http.post(`${BASE_URL}/api/accounts`, null, authHeaders(token)), 201, '계좌 개설');
  return { token, accountId: account.id };
}

/** 테스트 충전 API(local/test 프로필 전용)로 잔액을 채운다. */
export function deposit(token, accountId, amount) {
  expectStatus(http.post(`${BASE_URL}/api/accounts/${accountId}/deposits`, JSON.stringify({ amount }),
    authHeaders(token, { 'Idempotency-Key': uniqueKey('k6-deposit') })), 201, '충전');
}

export function balance(token, accountId) {
  return expectStatus(http.get(`${BASE_URL}/api/accounts/${accountId}`, authHeaders(token)), 200, '잔액 조회').balance;
}

export function transfer(token, fromAccountId, toAccountId, amount, idempotencyKey) {
  return http.post(`${BASE_URL}/api/transfers/internal`, JSON.stringify({ fromAccountId, toAccountId, amount }),
    authHeaders(token, { 'Idempotency-Key': idempotencyKey }));
}

/** teardown 검증 결과를 기록하고 실패 시 비정상 종료시킨다. */
export function verify(name, ok, detail) {
  console.log(`[검증] ${name}: ${ok ? 'PASS' : 'FAIL'} (${detail})`);
  check(null, { [name]: () => ok });
  if (!ok) {
    fail(`${name} 실패: ${detail}`);
  }
}
