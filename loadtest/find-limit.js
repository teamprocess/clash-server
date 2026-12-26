// 한계 RATE 찾기: RATES를 순서대로 12초씩(사이 3초 휴식) 건다.
// 사용: k6 run -e PERIOD=DAY -e RATES=40,80,120,160 find-limit.js
import { ranking, setup as login } from './ranking.js';
export const setup = login;
export const step = ranking;
const rates = (__ENV.RATES || '40,80,120,160').split(',').map(Number);
const scenarios = {
  warmup: { executor: 'constant-vus', vus: 5, duration: '10s', exec: 'step' },
};
const thresholds = {};
rates.forEach((rate, i) => {
  const name = `r${rate}`;
  scenarios[name] = {
    executor: 'constant-arrival-rate', startTime: `${12 + i * 15}s`, duration: '12s', gracefulStop: '3s',
    rate, timeUnit: '1s', preAllocatedVUs: 200, maxVUs: 200, exec: 'step',
  };
  thresholds[`http_req_duration{scenario:${name}}`] = ['p(95)<60000'];
  thresholds[`http_reqs{scenario:${name}}`] = ['count>0'];
  thresholds[`dropped_iterations{scenario:${name}}`] = ['count>=0'];
  thresholds[`http_req_failed{scenario:${name}}`] = ['rate<0.01'];
});
export const options = { scenarios, thresholds, summaryTrendStats: ['med', 'p(95)', 'p(99)', 'max'] };
export function handleSummary(d) {
  const m = d.metrics;
  const v = (metric, r, k) => m[`${metric}{scenario:r${r}}`]?.values?.[k] ?? 0;
  let out = 'RATE  완료/s  p50(ms)  p95(ms)  p99(ms)  못 보낸 요청  실패율\n';
  for (const r of rates) {
    out += [r, (v('http_reqs', r, 'count') / 12).toFixed(1), v('http_req_duration', r, 'med').toFixed(1),
      v('http_req_duration', r, 'p(95)').toFixed(1), v('http_req_duration', r, 'p(99)').toFixed(1),
      v('dropped_iterations', r, 'count'), (v('http_req_failed', r, 'rate') * 100).toFixed(2) + '%'].join('\t') + '\n';
  }
  return { stdout: out };
}
