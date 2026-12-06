// 같은 Idempotency-Key로 같은 1,000원 송금을 20건 동시에 보낸다.
// 기대: 응답 모두 201(같은 응답 재생), 출금 계좌는 정확히 1,000원만 차감.
import { check } from 'k6';
import { Counter } from 'k6/metrics';
import { createUserWithAccount, deposit, balance, transfer, uniqueKey, verify } from './lib.js';

const INITIAL = 10000;
const AMOUNT = 1000;
const REQUESTS = 20;

const created = new Counter('duplicate_201');
const other = new Counter('duplicate_other_status');

export const options = {
  scenarios: {
    duplicate: { executor: 'shared-iterations', vus: REQUESTS, iterations: REQUESTS, maxDuration: '1m' },
  },
  thresholds: { checks: ['rate==1'] },
};

export function setup() {
  const sender = createUserWithAccount('idem-sender');
  const receiver = createUserWithAccount('idem-receiver');
  deposit(sender.token, sender.accountId, INITIAL);
  return { sender, receiver, key: uniqueKey('k6-idem') };
}

export default function (data) {
  const res = transfer(data.sender.token, data.sender.accountId, data.receiver.accountId, AMOUNT, data.key);
  if (res.status === 201) created.add(1);
  else other.add(1);
  check(res, { '같은 키 요청은 201': (r) => r.status === 201 });
  console.log(`[응답] status=${res.status} txId=${res.status === 201 ? res.json('id') : '-'}`);
}

export function teardown(data) {
  const from = balance(data.sender.token, data.sender.accountId);
  const to = balance(data.receiver.token, data.receiver.accountId);
  console.log(`[결과] 출금 계좌 ${from}원, 수취 계좌 ${to}원`);
  verify('출금 계좌 1회분만 차감', from === INITIAL - AMOUNT, `actual=${from}`);
  verify('수취 계좌 1회분만 입금', to === AMOUNT, `actual=${to}`);
}
