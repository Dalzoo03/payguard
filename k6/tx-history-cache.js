// 거래내역 첫 페이지 조회를 반복해 지연 시간(p95/p99)을 측정한다.
// setup에서 거래 30건을 만들어 두고, 조회 중에는 쓰기가 없으므로 첫 요청 이후 대부분 캐시 적중 경로를 탄다.
import http from 'k6/http';
import { check } from 'k6';
import { BASE_URL, authHeaders, createUserWithAccount, deposit } from './lib.js';

export const options = {
  scenarios: {
    history: {
      executor: 'constant-vus',
      vus: Number(__ENV.VUS || 20),
      duration: __ENV.DURATION || '30s',
    },
  },
  summaryTrendStats: ['avg', 'min', 'med', 'p(90)', 'p(95)', 'p(99)', 'max'],
  thresholds: {
    checks: ['rate==1'],
    http_req_failed: ['rate<0.01'],
    'http_req_duration{name:history}': ['p(95)<500'],
  },
};

export function setup() {
  const owner = createUserWithAccount('history');
  for (let i = 0; i < 30; i++) {
    deposit(owner.token, owner.accountId, 1000);
  }
  return owner;
}

export default function (owner) {
  const res = http.get(`${BASE_URL}/api/accounts/${owner.accountId}/transactions?page=0&size=20`,
    Object.assign(authHeaders(owner.token), { tags: { name: 'history' } }));
  check(res, {
    '200': (r) => r.status === 200,
    '20건 반환': (r) => r.status === 200 && r.json().length === 20,
  });
}
