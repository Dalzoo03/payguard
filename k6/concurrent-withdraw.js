// 같은 출금 계좌(100,000원)에 1,000원 내부 송금 200건을 동시에 보낸다.
// 기대: 성공 100건, 잔액 부족(409) 100건, 출금 계좌 0원, 수취 계좌 100,000원, 초과 출금 0건.
import { check } from 'k6';
import { Counter } from 'k6/metrics';
import { createUserWithAccount, deposit, balance, transfer, uniqueKey, verify } from './lib.js';

const INITIAL = 100000;
const AMOUNT = 1000;
const REQUESTS = 200;

const succeeded = new Counter('transfer_succeeded');
const insufficient = new Counter('transfer_insufficient_409');
const unexpected = new Counter('transfer_unexpected');

export const options = {
  scenarios: {
    withdraw: {
      executor: 'shared-iterations',
      vus: Number(__ENV.VUS || 50),
      iterations: REQUESTS,
      maxDuration: '2m',
    },
  },
  thresholds: {
    transfer_unexpected: ['count==0'],
    checks: ['rate==1'],
  },
};

export function setup() {
  const sender = createUserWithAccount('sender');
  const receiver = createUserWithAccount('receiver');
  deposit(sender.token, sender.accountId, INITIAL);
  return { sender, receiver };
}

export default function (data) {
  const res = transfer(data.sender.token, data.sender.accountId, data.receiver.accountId, AMOUNT, uniqueKey('k6-withdraw'));
  if (res.status === 201) succeeded.add(1);
  else if (res.status === 409) insufficient.add(1);
  else unexpected.add(1);
  check(res, { '201 또는 409(잔액 부족)': (r) => r.status === 201 || r.status === 409 });
}

export function teardown(data) {
  const from = balance(data.sender.token, data.sender.accountId);
  const to = balance(data.receiver.token, data.receiver.accountId);
  console.log(`[결과] 출금 계좌 ${from}원, 수취 계좌 ${to}원`);
  verify('출금 계좌 잔액 0원', from === 0, `actual=${from}`);
  verify('수취 계좌 잔액 100,000원', to === INITIAL, `actual=${to}`);
  verify('자금 총액 보존', from + to === INITIAL, `sum=${from + to}`);
}
