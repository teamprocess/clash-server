-- 사용: psql "$DB" -v users=1000 -f seed.sql   (users: 100 또는 1000)
\set ON_ERROR_STOP on
DO $$ BEGIN
  IF current_database() <> 'clash_loadtest' THEN
    RAISE EXCEPTION '부하 테스트 DB(clash_loadtest)가 아님: %', current_database();
  END IF;
END $$;
CREATE EXTENSION IF NOT EXISTS pgcrypto;

BEGIN;
DELETE FROM user_attendances;
DELETE FROM record_active_sessions_v2;
DELETE FROM users WHERE username LIKE 'lt%';
DELETE FROM seasons WHERE name = 'LOADTEST';

-- 일반 사용자. 로그인하지 않으므로 비밀번호는 임의 값
INSERT INTO users (created_at, updated_at, username, email, name, password, role,
                   total_exp, total_cookie, user_status)
SELECT now(), now(), 'lt' || g, 'lt' || g || '@loadtest.local', '사용자' || g, 'x', 'USER', 0, 0, 'ACTIVE'
FROM generate_series(1, :users) g;

-- 결과 확인용 관리자 계정
INSERT INTO users (created_at, updated_at, username, email, name, password, role,
                   total_exp, total_cookie, user_status)
VALUES (now(), now(), 'ltadmin', 'ltadmin@loadtest.local', '부하테스트',
        crypt('loadtest1234', gen_salt('bf', 10)), 'ADMIN', 0, 0, 'ACTIVE');

-- k6 로그인용 50명. RateLimitFilter가 ADMIN도 계정당 분당 1000회로 제한해서 요청을 나눠 보냄.
-- 랭킹 대상 인원이 바뀌지 않도록 새로 만들지 않고 기존 사용자의 역할만 바꿈
UPDATE users SET role = 'ADMIN', password = (SELECT password FROM users WHERE username = 'ltadmin')
WHERE username IN (SELECT 'lt' || g FROM generate_series(1, 50) g);

-- 완료된 기록: 사용자마다 120일 x 하루 5개, 40분씩
INSERT INTO record_active_sessions_v2 (fk_user_id, session_type, started_at, ended_at)
SELECT u.id, 'TASK', s.t, s.t + interval '40 minutes'
FROM (SELECT now() - d * interval '1 day' - k * interval '2 hours' - interval '90 minutes' AS t
      FROM generate_series(0, 119) d, generate_series(0, 4) k) s
CROSS JOIN (SELECT id FROM users WHERE username LIKE 'lt%' AND username <> 'ltadmin') u
ORDER BY s.t;

-- 진행 중인 기록(ended_at IS NULL): 사용자 10%
INSERT INTO record_active_sessions_v2 (fk_user_id, session_type, started_at)
SELECT id, 'TASK', now() - interval '30 minutes'
FROM users WHERE username LIKE 'lt%' AND username <> 'ltadmin' AND id % 10 = 0;

-- 기존 시즌은 2026-07-16에 끝나서, SEASON 조회용으로 하나 추가
INSERT INTO seasons (created_at, updated_at, name, start_date, end_date)
VALUES (now(), now(), 'LOADTEST', current_date - 101, current_date + 30);
COMMIT;
VACUUM ANALYZE;
SELECT (SELECT count(*) FROM users) AS users, (SELECT count(*) FROM record_active_sessions_v2) AS sessions;
