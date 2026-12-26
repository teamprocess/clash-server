#!/usr/bin/env python3
"""수정 전후 쿼리가 같은 랭킹을 반환하는지 EXCEPT ALL 양방향으로 비교한다. 데이터는 되돌린다.
경계값(진행 중, 시작 시각에 걸침, 시작/종료 시각과 정확히 같음, 기간 밖)도 넣고 비교한다.
"""
import os, re, subprocess, sys
from datetime import datetime, timedelta, timezone
DB = os.environ.get('DB', 'postgresql://clash:clash@localhost:5433/clash_loadtest')
q = re.search(r'QUERY = f"""(.*?)"""', open(os.path.join(os.path.dirname(os.path.abspath(__file__)), 'explain.py')).read(), re.S).group(1)
q = q.replace('order by point desc', '')
OLD = q.replace('{COND}', 'coalesce(ss.ended_at, $4) >= $2')
NEW = q.replace('{COND}', '(ss.ended_at >= $2 or ss.ended_at is null)')
now = datetime.now(timezone(timedelta(hours=9)))
today = (now - timedelta(hours=6)).date()
starts = {'DAY': f"'{today}'::date", 'WEEK': f"'{today}'::date - 6",
          'MONTH': f"('{today}'::date - interval '1 month')::date + 1",
          'SEASON': "(select start_date from seasons where name = 'LOADTEST')"}
sql = 'begin;\n'
for name, d in starts.items():
    s, n = f"((({d}) + time '06:00') at time zone 'Asia/Seoul')", f"'{now.isoformat()}'::timestamptz"
    sql += f"""insert into record_active_sessions_v2 (fk_user_id, session_type, started_at, ended_at)
select u.id, 'TASK', v.a, v.b from (select id from users where username = 'lt77') u, (values
  ({s} - interval '1 hour', {s} + interval '1 minute'), ({s} - interval '1 hour', {s}),
  ({s} - interval '1 hour', {s} - interval '1 microsecond'), ({s}, {s} + interval '1 minute'),
  ({n}, {n} + interval '1 minute'), ({n} - interval '1 minute', {n} + interval '1 minute')) v(a, b);\n"""
    f = lambda x: x.replace('$1', '1').replace('$2', s).replace('$3', n).replace('$4', n)
    o, w = f(OLD), f(NEW)
    sql += f"""select '{name}', (select count(*) from ({o}) x), (select sum(point) from ({o}) x), (select sum(point) from ({w}) x),
  (select count(*) from (({o}) except all ({w})) x), (select count(*) from (({w}) except all ({o})) x);\n"""
r = subprocess.run(['psql', DB, '-XAtq', '-F', '\t', '-v', 'ON_ERROR_STOP=1'], input=sql + 'rollback;\n', capture_output=True, text=True)
if r.returncode: sys.exit(r.stderr)
print('기간\t행 수\t합계(전)\t합계(후)\t전-후\t후-전'); print(r.stdout, end='')
sys.exit(any(l.split('\t')[4:] != ['0', '0'] for l in r.stdout.splitlines()))
