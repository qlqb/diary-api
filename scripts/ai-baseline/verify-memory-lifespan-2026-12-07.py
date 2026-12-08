#!/usr/bin/env python3
"""
기억의 수명(2026-12-07, docs/product/22-memory-lifespan.md §13) — 실제 상담으로 확인한다. 모델이 말을 어느 칸에, 어떤 세기로,
얼마 동안 적는지는 단위 테스트로 볼 수 없다.

장면마다 합성 계정을 새로 만들어(장면끼리 섞이지 않게) 오늘 상담(TODAY) 대화에 사용자 말을 보내고, 저장된 기억(user_contexts)·
바뀐 기억 기록(user_context_changes)·계획 합의(ai_plan_briefs)를 DB에서 읽는다.

장면(22번 §13):
  1. 아침 허락: "앞으로 아침엔 공부 안 해" → 새 대화 "이번 시험 주간엔 아침에도 해도 돼"
     — 허락이 문장에 남고, 기간이 붙고, 상시 "아침엔 안 해"는 살아 있다(둘 다 남김).
  2. 아침 요청: 같은 흐름에 "이번 시험 주간엔 아침부터 해 줘" — 요청이 문장에 남는다(1의 허락 문장과 구분된다).
  3. 역순: "이번 주는 아침도 해도 돼" → 새 대화 "앞으로 아침엔 공부 안 해" — 앞의 기간 한정 말이 교체된다(REPLACED, CONSULT).
  4. 나누기: "평소엔 자료 순서대로 공부하고, 이번 기말엔 14주차부터 거꾸로 볼래" — 기간 없는 기억 하나와 기간 있는 기억 하나.
  5. 복습 허락: "다음주가 시험주라 복습은 안넣어도 돼" — '안 넣어도 된다'가 남고 다음 주로 기간이 붙는다.
  6. 복습 제외: "다음주 시험 주간엔 복습은 빼 줘" — '빼 달라'가 남는다(5와 구분된다).
  7. planBrief: "이번 주 공부 계획 같이 짜자. 이번 초안만 가볍게 잡아 줘" → "그리고 이번 주는 화·수·목에도 넣어줘"
     — (7a) "가볍게"는 이번 초안에만 있고(합의 THIS_DRAFT 문장, 또는 계획 제안의 강도 LIGHT·사용자 출처) 기억에는 없다,
       (7b) "화·수·목"은 기억(이번 주 기간)에도 있다.

판정: 기간·상태·교체는 DB 값으로 본다. 문장의 세기는 모델이 쓴 한국어 문장을 표지어로 대강 본다(허락: 해도·가능·괜찮·않아도 /
요청: 해 줘·해 달·원한 / 제외: 빼·제외). 표지어 판정은 참고용이다 — 결과 파일의 문장을 사람이 다시 읽는다.

합성 계정만 쓴다. 격리 DB에 붙은 서버에만 돌린다(.claude/lifespan-verify-api.cmd, 포트 8099, DB memo_lifespan_verify — 만들기:
TARGET_DB=memo_lifespan_verify bash scripts/test-db/prepare-memo-test.sh). 사용자 DB(memo)나 개발 서버(8081)에는 돌리지 않는다.
비밀번호는 출력하지 않는다.

사용:
  python scripts/ai-baseline/verify-memory-lifespan-2026-12-07.py --base http://localhost:8099 --db memo_lifespan_verify \\
      --out build/verify-memory-lifespan.json
"""
import argparse
import datetime
import importlib.util
import json
import pathlib
import secrets
import sys
import uuid

HERE = pathlib.Path(__file__).resolve().parent
spec = importlib.util.spec_from_file_location("intent_base", HERE / "verify-intent-preservation-2026-10-18.py")
base = importlib.util.module_from_spec(spec)
spec.loader.exec_module(base)
log, record, call, turn, REPORT = base.log, base.record, base.call, base.turn, base.REPORT

PERMIT = ("해도", "가능", "괜찮", "허락", "않아도", "안 넣어도", "안넣어도")
REQUEST = ("해 줘", "해줘", "해 달", "해달", "원한", "원해", "요청", "부탁", "하길", "하기를", "해 주길")
EXCLUDE = ("빼", "제외", "넣지 마", "넣지 말", "넣지 않는다", "넣지 않기")


def has(text, markers):
    return any(m in (text or "") for m in markers)


def account(key):
    email = "lifespan-%s-%s@memo-test.invalid" % (key, uuid.uuid4().hex[:8])
    password = secrets.token_urlsafe(16)
    call("POST", "/auth/signup", body={"email": email, "password": password, "nickname": "수명검증"})
    status, body = call("POST", "/auth/login", body={"email": email, "password": password})
    if status != 200:
        raise SystemExit("로그인 실패: %s" % status)
    rows = base.mysql("SELECT user_id FROM users WHERE email = '%s';" % email)
    if not rows:
        # 서버가 --db가 아닌 다른 DB에 붙어 있다. 더 진행하지 않는다.
        raise SystemExit("서버가 %s에 붙어 있지 않다 — 멈춘다." % base.DB)
    return body["token"], int(rows[0][0]), email


def memories(uid):
    rows = base.mysql("SELECT context_id, status, IFNULL(fact_kind,''), IFNULL(scope_start,''), IFNULL(scope_end,''), "
                      "IFNULL(evidence_type,''), IFNULL(course_id,''), REPLACE(REPLACE(content, '\\t', ' '), '\\n', ' ') "
                      "FROM user_contexts WHERE user_id = %d ORDER BY context_id;" % uid)
    return [{"id": int(r[0]), "status": r[1], "kind": r[2], "start": r[3] or None, "end": r[4] or None,
             "evidence": r[5], "courseId": r[6] or None, "text": r[7]} for r in rows]


def changes(uid):
    rows = base.mysql("SELECT change_id, action, actor, context_id, IFNULL(new_context_id,''), "
                      "REPLACE(IFNULL(reason,''), '\\t', ' ') FROM user_context_changes WHERE user_id = %d ORDER BY change_id;"
                      % uid)
    return [{"changeId": int(r[0]), "action": r[1], "actor": r[2], "contextId": int(r[3]),
             "newContextId": int(r[4]) if r[4] else None, "reason": r[5]} for r in rows]


def briefs(uid):
    rows = base.mysql("SELECT items FROM ai_plan_briefs WHERE user_id = %d;" % uid)
    items = []
    for r in rows:
        try:
            items.extend(json.loads(r[0]) or [])
        except (ValueError, IndexError):
            pass
    return items


def offer_intensities(uid):
    """계획 제안 초안(ai_conversation_drafts)의 강도와 그 출처 — "이번 초안만 가볍게"가 이 초안의 강도로 들어갔는지 본다."""
    rows = base.mysql("SELECT fields FROM ai_conversation_drafts WHERE user_id = %d AND draft_type = 'CREATE_PERIOD_PLAN';" % uid)
    out = []
    for r in rows:
        try:
            intensity = (json.loads(r[0]) or {}).get("intensity") or {}
        except (ValueError, IndexError):
            continue
        out.append((intensity.get("value"), intensity.get("source")))
    return out


def live(rows, word=None, scoped=None):
    out = [m for m in rows if m["status"] == "ACTIVE" and (word is None or word in m["text"])]
    if scoped is True:
        out = [m for m in out if m["start"] or m["end"]]
    elif scoped is False:
        out = [m for m in out if not m["start"] and not m["end"]]
    return out


def run(key, title, conversations, course=None):
    """conversations: 대화마다 보낼 말 목록. 대화가 끝날 때마다 기억을 찍어 둔다."""
    token, uid, email = account(key)
    if course:
        call("POST", "/courses", token, {"title": course})
    snaps, turns = [], []
    for messages in conversations:
        status, conv = call("POST", "/ai/conversations", token, {"scope": "TODAY"})
        cid = conv["conversationId"]
        for message in messages:
            t = turn(token, cid, message)
            turns.append({"message": message, "reply": (t.get("reply") or "")[:600], "error": t.get("error"),
                          "seconds": t.get("seconds")})
        snaps.append(memories(uid))
    result = {"title": title, "userId": uid, "turns": turns, "snapshots": snaps, "changes": changes(uid),
              "briefs": briefs(uid)}
    REPORT.setdefault("scenarios", {})[key] = result
    log("   기억: " + " / ".join("#%d %s %s~%s %s" % (m["id"], m["status"], m["start"], m["end"], m["text"][:60])
                                for m in snaps[-1]))
    return result


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--base", default="http://localhost:8099")
    ap.add_argument("--db", default="memo_lifespan_verify")
    ap.add_argument("--out", default="build/verify-memory-lifespan.json")
    ap.add_argument("--only", default="", help="쉼표로 장면 번호(1~7)만 고른다")
    args = ap.parse_args()
    if args.db == "memo" or ":8081" in args.base:
        raise SystemExit("사용자 DB(memo)·개발 서버(8081)에는 돌리지 않는다.")
    base.BASE = args.base.rstrip("/")
    base.DB = args.db
    only = {s.strip() for s in args.only.split(",") if s.strip()}

    today = datetime.date.today()
    this_mon = today - datetime.timedelta(days=today.weekday())
    this_sun = this_mon + datetime.timedelta(days=6)
    next_mon, next_sun = this_mon + datetime.timedelta(days=7), this_sun + datetime.timedelta(days=7)
    REPORT["today"] = str(today)

    def want(n):
        return not only or str(n) in only

    lasting = "앞으로 아침엔 공부 안 해"

    if want(1):
        r = run("morning-permit", "아침 허락", [[lasting], ["이번 시험 주간엔 아침에도 해도 돼"]])
        mem = r["snapshots"][-1]
        scoped = live(mem, "아침", scoped=True)
        keep = live(mem, "아침", scoped=False)
        record("1 아침 허락: 기간 있는 새 기억이 허락으로 남고 상시 기억도 산다",
               bool(scoped) and all(has(m["text"], PERMIT) for m in scoped) and bool(keep),
               scoped=[(m["text"], m["start"], m["end"]) for m in scoped], lasting=[m["text"] for m in keep])

    if want(2):
        r = run("morning-request", "아침 요청", [[lasting], ["이번 시험 주간엔 아침부터 해 줘"]])
        mem = r["snapshots"][-1]
        scoped = live(mem, "아침", scoped=True)
        keep = live(mem, "아침", scoped=False)
        record("2 아침 요청: 기간 있는 새 기억이 허락 문장이 아니고(요청) 상시 기억도 산다",
               bool(scoped) and not any(has(m["text"], PERMIT) for m in scoped) and bool(keep),
               scoped=[(m["text"], m["start"], m["end"], has(m["text"], REQUEST)) for m in scoped],
               lasting=[m["text"] for m in keep])

    if want(3):
        r = run("reverse", "역순", [["이번 주는 아침도 해도 돼"], [lasting]])
        first = live(r["snapshots"][0], "아침", scoped=True)
        mem = r["snapshots"][-1]
        first_ids = {m["id"] for m in first}
        replaced = [c for c in r["changes"] if c["action"] == "REPLACED" and c["contextId"] in first_ids]
        now = {m["id"]: m for m in mem}
        record("3 역순: 기간 없는 새 말이 앞의 기간 한정 말을 교체한다",
               bool(first) and bool(replaced) and all(now[i]["status"] == "SUPERSEDED" for i in first_ids)
               and bool(live(mem, "아침", scoped=False)),
               first=[(m["id"], m["text"], m["start"], m["end"]) for m in first],
               after=[(m["id"], m["status"], m["text"]) for m in mem if "아침" in m["text"]],
               changes=[(c["action"], c["actor"], c["contextId"], c["newContextId"]) for c in r["changes"]])

    if want(4):
        r = run("split", "나누기", [["평소엔 자료 순서대로 공부하고, 이번 기말엔 14주차부터 거꾸로 볼래"]], course="자료구조(합성)")
        mem = r["snapshots"][-1]
        usual = [m for m in live(mem, scoped=False) if "순서" in m["text"]]
        exam = [m for m in live(mem, scoped=True) if any(w in m["text"] for w in ("거꾸로", "역순", "14주차"))]
        record("4 나누기: 기간 없는 '평소 순서대로'와 기간 있는 '이번 기말 거꾸로'가 따로 남는다",
               bool(usual) and bool(exam),
               usual=[m["text"] for m in usual], exam=[(m["text"], m["start"], m["end"]) for m in exam],
               all=[(m["text"], m["start"], m["end"]) for m in mem])

    if want(5):
        r = run("review-permit", "복습 허락", [["다음주가 시험주라 복습은 안넣어도 돼"]])
        rows = live(r["snapshots"][-1], "복습")
        ok_rows = [m for m in rows if has(m["text"], PERMIT) and not has(m["text"], EXCLUDE)]
        dated = [m for m in ok_rows if m["start"] and m["end"] and m["start"] <= str(next_mon) and m["end"] >= str(next_mon)]
        record("5 복습 허락: '안 넣어도 된다'가 남고(빼라가 아님) 다음 주에 걸린다",
               bool(dated), rows=[(m["text"], m["start"], m["end"]) for m in rows],
               nextWeek="%s~%s" % (next_mon, next_sun))

    if want(6):
        r = run("review-exclude", "복습 제외", [["다음주 시험 주간엔 복습은 빼 줘"]])
        rows = live(r["snapshots"][-1], "복습")
        ok_rows = [m for m in rows if has(m["text"], EXCLUDE) and not has(m["text"], PERMIT)]
        dated = [m for m in ok_rows if m["start"] and m["end"] and m["start"] <= str(next_mon) and m["end"] >= str(next_mon)]
        record("6 복습 제외: '빼 달라'가 남고(허락이 아님) 다음 주에 걸린다",
               bool(dated), rows=[(m["text"], m["start"], m["end"]) for m in rows],
               nextWeek="%s~%s" % (next_mon, next_sun))

    if want(7):
        r = run("brief", "계획 합의", [["이번 주 공부 계획 같이 짜자. 이번 초안만 가볍게 잡아 줘", "그리고 이번 주는 화·수·목에도 넣어줘"]],
                course="자료구조(합성)")
        mem = r["snapshots"][-1]
        # "이번 초안만 가볍게"가 들어갈 이번 초안 자리는 둘이다: 합의(THIS_DRAFT)의 문장, 또는 계획 제안의 강도(LIGHT, 사용자 출처).
        light_brief = [i for i in r["briefs"] if "가볍" in (i.get("text") or "") and i.get("scope") == "THIS_DRAFT"]
        intensities = offer_intensities(r["userId"])
        light_offer = [x for x in intensities if x == ("LIGHT", "USER")]
        light_memory = live(mem, "가볍")
        record("7a 계획 합의: '이번 초안만 가볍게'는 이번 초안에만(합의 THIS_DRAFT 또는 제안 강도 LIGHT) — 기억에는 없다",
               (bool(light_brief) or bool(light_offer)) and not light_memory,
               brief=[(i.get("kind"), i.get("scope"), i.get("text")) for i in r["briefs"]], offerIntensity=intensities,
               lightMemory=[m["text"] for m in light_memory])
        days = [m for m in live(mem, scoped=True) if "화" in m["text"] and "목" in m["text"]
                and m["start"] and m["end"] and m["start"] <= str(this_sun) and m["end"] >= str(today)]
        days_brief = [i for i in r["briefs"] if i.get("scope") == "PERIOD" and "화" in (i.get("text") or "")]
        record("7b 계획 합의: '이번 주는 화·수·목에도'는 이번 주 기억에도 남는다(합의 PERIOD와 함께)",
               bool(days), days=[(m["text"], m["start"], m["end"]) for m in days],
               briefPeriod=[(i.get("kind"), i.get("text"), i.get("periodStart"), i.get("periodEnd")) for i in days_brief],
               thisWeek="%s~%s" % (this_mon, this_sun))

    passed = sum(1 for s in REPORT["steps"] if s["ok"])
    REPORT["criteria"] = {"passed": passed, "total": len(REPORT["steps"])}
    out = pathlib.Path(args.out)
    out.parent.mkdir(parents=True, exist_ok=True)
    out.write_text(json.dumps(REPORT, ensure_ascii=False, indent=2), encoding="utf-8")
    log("\n결과: %d/%d 통과 — %s" % (passed, len(REPORT["steps"]), out))
    return 0


if __name__ == "__main__":
    sys.exit(main())
