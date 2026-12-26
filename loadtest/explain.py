#!/usr/bin/env python3
"""랭킹 쿼리의 실행 계획과 실행 시간(7회 중간값)을 저장한다.
사용: python3 explain.py <단계 이름> <original|fixed>   예) python3 explain.py 1-original original
접속 정보는 환경 변수 DB (기본값: 로컬 5433 테스트 DB)
"""
import os, re, statistics, subprocess, sys
from datetime import datetime, timedelta, timezone

DB = os.environ.get('DB', 'postgresql://clash:clash@localhost:5433/clash_loadtest')
STAGE, KIND = sys.argv[1], sys.argv[2]
COND = {'original': 'coalesce(ss.ended_at, $4) >= $2',
        'fixed': '(ss.ended_at >= $2 or ss.ended_at is null)'}[KIND]
# RecordActiveSessionV2JpaRepository.findStudyTimeRankingByUserIdAndPeriod 와 같은 쿼리
QUERY = f"""select u.id as userId, u.name as name, u.profile_image as profileImage,
  case when count(r.id) > 0 then true else false end as isRival, u.username as linkedId,
  cast(coalesce(sum(case when ss.started_at is not null then
    extract(epoch from (least(coalesce(ss.ended_at, $4), $3) - greatest(ss.started_at, $2))) end), 0) as bigint) as point,
  u.current_rank_tier as rankTier, u.current_exp_tier as expTier
from users u
left join record_active_sessions_v2 ss on ss.fk_user_id = u.id and ss.started_at < $3 and {COND}
left join rivals r on ((r.fk_first_user_id = u.id and r.fk_second_user_id = $1)
    or (r.fk_second_user_id = u.id and r.fk_first_user_id = $1)) and r.rival_linking_status = 'ACCEPTED'
group by u.id, u.name, u.profile_image, u.username, u.current_rank_tier, u.current_exp_tier
order by point desc"""

def psql(sql):
    r = subprocess.run(['psql', DB, '-XAtq', '-v', 'ON_ERROR_STOP=1'], input=sql, capture_output=True, text=True)
    if r.returncode: sys.exit(r.stderr)
    return r.stdout

KST = timezone(timedelta(hours=9))
now = datetime.now(KST)
today = (now - timedelta(hours=6)).date()          # 하루 기준 06시
season = datetime.strptime(psql("select start_date from seasons where name='LOADTEST'").strip(), '%Y-%m-%d').date()
month = subprocess.run(['psql', DB, '-XAtqc', f"select (date '{today}' - interval '1 month')::date + 1"], capture_output=True, text=True).stdout.strip()
starts = {'DAY': today, 'WEEK': today - timedelta(days=6), 'MONTH': month, 'SEASON': season}
os.makedirs('results', exist_ok=True)
for mode in ('custom', 'generic'):
    for period, start in starts.items():
        args = f"(1, '{start} 06:00+09', '{now.isoformat()}', '{now.isoformat()}')"
        head = f"set plan_cache_mode=force_{mode}_plan;\nprepare q(bigint, timestamptz, timestamptz, timestamptz) as {QUERY};\n"
        run = f"explain (analyze, buffers, timing off) execute q{args};\n"
        times = [float(t) for t in re.findall(r'^Execution Time: ([\d.]+)', psql(head + run * 8), re.M)][1:]
        plan = psql(head + f"explain (analyze, buffers) execute q{args};")
        med = statistics.median(times)
        scan = sorted({m.strip() for m in re.findall(r'((?:Parallel )?(?:Seq Scan|Index Scan|Index Only Scan|Bitmap Heap Scan|Bitmap Index Scan)[^(]*record_active_sessions_v2\S*)', plan)})
        print(f"{mode:8}{period:7} {med:7.1f} ms  (min {min(times):.1f}, max {max(times):.1f})  {scan}")
        with open(f'results/explain-{STAGE}-{period.lower()}-{mode}.txt', 'w') as f:
            f.write(f"-- {STAGE} / {period} / {mode} plan / 7회 중간값 {med:.1f} ms\n-- start={start} 06:00+09, now=end={now.isoformat()}\n\n{plan}")
