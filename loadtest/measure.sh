#!/bin/bash
# 같은 조건으로 3회 측정한다. 사용: ./measure.sh <단계 이름> [PERIOD] [RATE]   예) ./measure.sh 1-original DAY 150
cd "$(dirname "$0")"; STAGE=$1; PERIOD=${2:-DAY}; RATE=${3:-150}
DB=${DB:-postgresql://clash:clash@localhost:5433/clash_loadtest}
p=$(echo "$PERIOD" | tr A-Z a-z)
psql "$DB" -q -v users=1000 -f seed.sql 2>/dev/null || exit 1
for i in 1 2 3; do
  k6 run -q -e PERIOD=$PERIOD -e RATE=$RATE --summary-export=results/k6-$STAGE-$p-r$RATE-$i.json ranking.js > results/k6-$STAGE-$p-r$RATE-$i.txt 2>&1
  sleep 5
done
python3 - "$STAGE" "$p" "$RATE" <<'P'
import json, statistics, sys
s, p, r = sys.argv[1:]
rows = []
for i in (1, 2, 3):
    path = f'results/k6-{s}-{p}-r{r}-{i}.json'
    data = json.load(open(path))
    data.pop('setup_data', None)  # 로그인 세션 쿠키는 저장하지 않음
    json.dump(data, open(path, 'w'), indent=4)
    m = data['metrics']
    d = m['http_req_duration{scenario:measure}']; f = m['http_req_failed{scenario:measure}']
    rows.append((d['med'], d['p(95)'], d['p(99)'], m['http_reqs{scenario:measure}']['count'] / 60,
                 100 * f.get('value', f.get('rate', 0)), m.get('dropped_iterations', {}).get('count', 0)))
print('회차  p50  p95  p99  처리량/s  실패율%  못 보낸 요청')
for i, x in enumerate(rows, 1): print(i, *(f'{v:.1f}' for v in x), sep='\t')
print('중간값', *(f'{statistics.median(c):.1f}' for c in zip(*rows)), sep='\t')
P
