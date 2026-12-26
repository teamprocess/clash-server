"""만료된 배틀을 두 참가자가 동시에 조회할 때 보상이 몇 번 지급되는지 실제 API로 확인한다.

사용: python3 loadtest/battle_api.py <서버 주소> <DB 주소> [반복 횟수]
예)   python3 loadtest/battle_api.py http://127.0.0.1:8080 postgresql://clash@127.0.0.1:5433/clash_api

로컬 전용. 서버는 ENVIRONMENT=dev로 띄운다(no-recaptcha 로그인 사용).
일반 사용자는 분당 100회로 제한되므로 반복은 40번 이하로 한다.
"""
import collections
import http.client
import json
import secrets
import subprocess
import sys
import threading
from urllib.parse import urlparse

BASE, DB = sys.argv[1], sys.argv[2]
REPEAT = int(sys.argv[3]) if len(sys.argv) > 3 else 20
for url in (BASE, DB):
    if urlparse(url).hostname not in ("127.0.0.1", "localhost"):
        sys.exit("로컬 서버와 로컬 DB에서만 실행한다")

PASSWORD = secrets.token_hex(12)
WINNER, LOSER = "battlewin", "battlelose"
LIST = "/api/compete/rivals/battles"


def sql(query):
    result = subprocess.run(["psql", DB, "-qAtX", "-v", "ON_ERROR_STOP=1", "-v", f"pw={PASSWORD}"],
                            input=query, capture_output=True, text=True)
    if result.returncode:
        sys.exit(result.stderr)
    return result.stdout.strip()


def request(method, path, body=None, cookie=None, barrier=None):
    conn = http.client.HTTPConnection(urlparse(BASE).netloc, timeout=60)
    conn.connect()
    if barrier:
        barrier.wait()
    headers = {"Content-Type": "application/json"}
    if cookie:
        headers["Cookie"] = cookie
    conn.request(method, path, json.dumps(body) if body else None, headers)
    res = conn.getresponse()
    data = res.read()
    cookies = "; ".join(v.split(";")[0] for k, v in res.getheaders() if k.lower() == "set-cookie")
    conn.close()
    return res.status, data, cookies


def login(username):
    status, data, cookie = request("POST", "/api/auth/no-recaptcha-sign-in",
                                   {"username": username, "password": PASSWORD, "rememberMe": False})
    if status != 200 or not cookie:
        sys.exit(f"로그인 실패 {status}: {data[:300]}")
    return cookie


def new_battle():
    """승자만 기간 안에 경험치를 얻은, 1분 전에 끝난 3일 배틀"""
    return int(sql(f"""
        DELETE FROM user_goods_history WHERE fk_user_id IN (SELECT id FROM users WHERE username IN ('{WINNER}', '{LOSER}'));
        DELETE FROM battles WHERE fk_applicant_id = (SELECT id FROM users WHERE username = '{WINNER}');
        UPDATE users SET total_cookie = 0 WHERE username IN ('{WINNER}', '{LOSER}');
        INSERT INTO battles (fk_rival_id, fk_applicant_id, battle_status, duration, started_at, end_at, created_at, updated_at)
        SELECT r.id, r.fk_first_user_id, 'IN_PROGRESS', 3, now() - interval '3 days 1 minute', now() - interval '1 minute', now(), now()
        FROM rivals r JOIN users u ON u.id = r.fk_first_user_id WHERE u.username = '{WINNER}' RETURNING id;"""))


def rewards(username):
    return sql(f"""SELECT u.total_cookie || '/' || (SELECT count(*) FROM user_goods_history h WHERE h.fk_user_id = u.id)
                   FROM users u WHERE username = '{username}';""")


def shown_result(data, battle_id):
    def walk(node):
        if isinstance(node, dict):
            if node.get("id") == battle_id and "result" in node:
                return node["result"]
            node = list(node.values())
        if isinstance(node, list):
            for child in node:
                found = walk(child)
                if found:
                    return found
        return None
    return walk(json.loads(data))


def run(name, calls):
    outcomes = collections.Counter()
    for _ in range(REPEAT):
        battle_id = new_battle()
        barrier = threading.Barrier(len(calls))
        responses = [None] * len(calls)

        def call(i, cookie, path):
            responses[i] = request("GET", path.format(id=battle_id), cookie=cookie, barrier=barrier)

        threads = [threading.Thread(target=call, args=(i, *c)) for i, c in enumerate(calls)]
        [t.start() for t in threads]
        [t.join() for t in threads]
        # 상세 응답에는 승패가 없어 "-"로 표시한다
        shown = ",".join(f"{r[0]}:{shown_result(r[1], battle_id) or '-'}" if r else "연결 실패" for r in responses)
        outcomes[f"승자 {rewards(WINNER)} 패자 {rewards(LOSER)} | 응답 {shown}"] += 1
    print(f"[{name}] 반복 {REPEAT} (쿠키/이력)")
    for outcome, count in outcomes.most_common():
        print(f"  {count:3d}번  {outcome}")


sql(f"""
    CREATE EXTENSION IF NOT EXISTS pgcrypto;
    DELETE FROM battles WHERE fk_applicant_id IN (SELECT id FROM users WHERE username = '{WINNER}');
    DELETE FROM rivals WHERE fk_first_user_id IN (SELECT id FROM users WHERE username = '{WINNER}');
    DELETE FROM users WHERE username IN ('{WINNER}', '{LOSER}');
    INSERT INTO users (created_at, updated_at, username, email, name, password, role, total_exp, total_cookie, user_status)
    SELECT now(), now(), n, n || '@loadtest.local', n, crypt(:'pw', gen_salt('bf', 10)), 'USER', 0, 0, 'ACTIVE'
    FROM unnest(ARRAY['{WINNER}', '{LOSER}']) n;
    INSERT INTO rivals (fk_first_user_id, fk_second_user_id, rival_linking_status, created_at, updated_at)
    SELECT w.id, l.id, 'ACCEPTED', now(), now() FROM users w, users l WHERE w.username = '{WINNER}' AND l.username = '{LOSER}';
    INSERT INTO user_exp_history (fk_user_id, date, earn_exp, acting_category, created_at)
    SELECT id, ((now() - interval '2 days') AT TIME ZONE 'Asia/Seoul')::date, 100, 'STUDY_TIME', now()
    FROM users WHERE username = '{WINNER}';""")
winner, loser = login(WINNER), login(LOSER)

run("두 참가자가 목록을 동시에 조회", [(winner, LIST), (loser, LIST)])
run("한 명은 목록, 한 명은 상세를 동시에 조회", [(winner, LIST), (loser, LIST + "/{id}")])
