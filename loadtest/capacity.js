// 한계 처리량: 동시 사용자 30명이 쉬지 않고 요청할 때 초당 몇 건을 처리하는지 잰다.
// 사용: k6 run -e PERIOD=DAY capacity.js
import { ranking, setup as login } from './ranking.js';
export const setup = login;
export default ranking;
const DUR = 30;
export const options = {
  scenarios: {
    warmup: { executor: 'constant-vus', vus: 5, duration: '8s', exec: 'default' },
    cap: { executor: 'constant-vus', vus: 30, startTime: '10s', duration: `${DUR}s`, exec: 'default' },
  },
  summaryTrendStats: ['med', 'p(95)'],
  thresholds: {
    'http_reqs{scenario:cap}': ['count>0'], 'http_req_duration{scenario:cap}': ['p(95)<60000'],
    'http_req_failed{scenario:cap}': ['rate<0.01'],
  },
};
export function handleSummary(d) {
  const v = (m, k) => d.metrics[`${m}{scenario:cap}`].values[k];
  return { stdout: `처리량 ${(v('http_reqs', 'count') / DUR).toFixed(1)}/s  p50 ${v('http_req_duration', 'med').toFixed(1)}ms  p95 ${v('http_req_duration', 'p(95)').toFixed(1)}ms  실패율 ${(v('http_req_failed', 'rate') * 100).toFixed(2)}%\n` };
}
