// 사용: k6 run -e PERIOD=DAY -e RATE=30 --summary-export=before-day.json ranking.js
import http from 'k6/http';
import exec from 'k6/execution';
import { check } from 'k6';

const BASE = __ENV.BASE || 'http://localhost:8080';
const PERIOD = __ENV.PERIOD || 'DAY'; // DAY | WEEK | MONTH | SEASON
const RATE = Number(__ENV.RATE || 30); // 초당 요청 수. 전후 비교는 같은 값으로

export const options = {
  summaryTrendStats: ['avg', 'med', 'p(95)', 'p(99)', 'max'],
  scenarios: {
    warmup: { executor: 'constant-vus', vus: 5, duration: '20s', exec: 'ranking' },
    measure: {
      executor: 'constant-arrival-rate', startTime: '25s', duration: '60s',
      rate: RATE, timeUnit: '1s', preAllocatedVUs: 50, maxVUs: 200, exec: 'ranking',
    },
  },
  thresholds: {
    'http_req_duration{scenario:measure}': ['p(95)<60000'], // measure 구간만 따로 출력하기 위한 값
    'http_req_failed{scenario:measure}': ['rate<0.01'],
    'http_reqs{scenario:measure}': ['count>0'],
  },
};

const ACCOUNTS = 50; // ADMIN도 계정당 분당 1000회 제한이 있어 seed.sql이 만든 lt1~lt50으로 나눠 보냄

function login(username) {
  const res = http.post(
    `${BASE}/api/auth/no-recaptcha-sign-in`,
    JSON.stringify({ username, password: 'loadtest1234', rememberMe: false }),
    { headers: { 'Content-Type': 'application/json' } },
  );
  if (res.status !== 200) throw new Error(`로그인 실패 ${res.status}: ${res.body}`);
  // 세션 쿠키가 Secure라 http에서는 자동으로 전송되지 않음. 헤더로 직접 보냄
  const cookie = Object.keys(res.cookies).map((n) => `${n}=${res.cookies[n][0].value}`).join('; ');
  if (!cookie) throw new Error('세션 쿠키가 없음');
  http.cookieJar().clear(BASE);
  return cookie;
}

export function setup() {
  return { cookies: Array.from({ length: ACCOUNTS }, (_, i) => login(`lt${i + 1}`)) };
}

export function ranking(data) {
  const cookie = data.cookies[exec.scenario.iterationInTest % data.cookies.length];
  const res = http.get(`${BASE}/api/rankings/category/ACTIVE_TIME/period/${PERIOD}`, {
    headers: { Cookie: cookie },
  });
  check(res, { '200': (r) => r.status === 200 });
}
