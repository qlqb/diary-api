#!/usr/bin/env python3
"""
긴 상담 대화에서 사용자 의도 보존(2026-11-19, docs/handoff/consult-intent-2026-11-19.md) — 대화 2170과 같은 흐름을 실모델로 돌린다.

합성 계정에 두 과목(웹서버프로그래밍·센서활용프로그래밍)과 합성 자료를 만들고, 그 대화에서 사용자가 실제로 보낸 문장을 같은 순서로
보낸다: 범위를 말하고("웹서버는 jstl부터 역순으로, 센서활용은 적외선 센서 활용하는 것부터") → 시간·강도 → 계획 만들기 버튼 →
"계획 초안 다시 생성해줘" → 버튼 → 다시 한 번. 예전에는 세 번째 초안이 범위를 잃고 각 과목의 맨 앞 단원으로 나왔다.

완료 기준:
  1. 세 번째 초안의 지시문에 범위를 말한 발언이 남고, 버튼 자리표시 문구는 없다
  2. 세 번째 초안의 범위 추출·자료 선택 입력에 그 발언이 실렸다(plan_generation_traces)
  3. 세 번째 초안의 항목이 JSTL·적외선 센서를 다룬다(맨 앞 단원만이 아니다)
  4. 버튼 메시지는 ACTION_ONLY로, 사용자가 쓴 글은 USER_TEXT로 저장됐다
  5. (관찰) 제안 카드의 전제와 버튼 승인 기록, 초안의 의도 경고 — 모델이 전제 번호를 내는지에 달려 있어 통과·실패로 세지 않는다

합성 계정·합성 자료만 쓴다. 격리 DB에 붙은 서버에만 돌린다. 비밀번호는 출력하지 않는다.

사용:
  python scripts/ai-baseline/verify-consult-intent-2026-11-19.py --base http://localhost:8086 --db memo_cintent_verify \\
      --out build/verify-consult-intent.json
"""
import argparse
import codecs
import datetime
import importlib.util
import json
import pathlib
import secrets
import sys
import time
import urllib.error
import urllib.request
import uuid

HERE = pathlib.Path(__file__).resolve().parent
spec = importlib.util.spec_from_file_location("intent_base", HERE / "verify-intent-preservation-2026-10-18.py")
base = importlib.util.module_from_spec(spec)
spec.loader.exec_module(base)
log, record, call, REPORT = base.log, base.record, base.call, base.REPORT

SCOPE = ("책으로 오늘 배운 부분부터 역순으로 한번 보려고 시간 나는데까지 센서활용프로그래밍이랑 웹서버는 jstl부터 역순으로 "
         "센서활용은 적외선 센서 활용하는 것부터 시작하려고")
BUTTON_PLACEHOLDER = "(기간 계획 초안 생성 요청)"

MATERIALS = {
    "웹서버프로그래밍": [
        ("웹서버프로그래밍.pdf", "SYLLABUS", [["웹서버프로그래밍 강의계획서(합성)", "2주차 JSP 기초와 스크립트 태그", "4주차 액션 태그",
                                           "6주차 쿠키와 세션", "8주차 JSTL", "9주차 중간고사"]]),
        ("2주차_JSP기초.pdf", "PROFESSOR_SLIDE", base.pages("2주차 JSP 기초와 스크립트 태그", [
            ("정적·동적 웹 서비스", ["웹 서버와 JSP 엔진의 역할", "요청과 응답의 흐름"]),
            ("스크립트 태그", ["선언문 <%! %>", "스크립틀릿 <% %>", "표현식 <%= %>", "연습: 1부터 100까지 합 출력"]),
            ("지시자", ["page 지시자", "include 지시자", "taglib 지시자"])])),
        ("4주차_액션태그.pdf", "PROFESSOR_SLIDE", base.pages("4주차 액션 태그", [
            ("include 액션", ["jsp:include page 속성", "include 지시자와의 차이", "연습: 머리말 파일 포함하기"]),
            ("forward 액션", ["jsp:forward", "주소창이 바뀌지 않는다", "redirect와의 차이"]),
            ("param 액션", ["jsp:param name value", "연습: 포함 페이지에 값 넘기기"])])),
        ("6주차_쿠키세션.pdf", "PROFESSOR_SLIDE", base.pages("6주차 쿠키와 세션", [
            ("쿠키", ["Cookie 객체 만들기", "setMaxAge", "연습: 방문 횟수 세기"]),
            ("세션", ["session.setAttribute", "session.invalidate", "연습: 로그인 상태 유지"])])),
        ("8주차_JSTL.pdf", "PROFESSOR_SLIDE", base.pages("8주차 JSTL", [
            ("JSTL 개요와 설정", ["taglib prefix c uri", "EL 표현식 ${ }"]),
            ("core 태그", ["c:set, c:out, c:remove", "c:if test", "c:choose c:when c:otherwise"]),
            ("반복 태그", ["c:forEach var items", "varStatus", "연습: 목록을 표로 출력하기"])])),
    ],
    "센서활용프로그래밍": [
        ("센서활용프로그래밍.pdf", "SYLLABUS", [["센서활용프로그래밍 강의계획서(합성)", "1주차 아두이노 기초", "3주차 초음파 센서",
                                             "5주차 서보 모터", "7주차 적외선 센서 활용", "9주차 중간고사"]]),
        ("1주차_아두이노기초.pdf", "PROFESSOR_SLIDE", base.pages("1주차 아두이노 기초", [
            ("아두이노 보드 구조", ["디지털 핀과 아날로그 핀", "전원 핀"]),
            ("스케치 기본", ["setup과 loop", "pinMode, digitalWrite", "연습: LED 깜빡이기"])])),
        ("3주차_초음파센서.pdf", "PROFESSOR_SLIDE", base.pages("3주차 초음파 센서", [
            ("초음파 센서 원리", ["Trig와 Echo", "pulseIn으로 거리 구하기"]),
            ("거리 측정 실습", ["거리 = 시간 * 0.034 / 2", "연습: 20cm 이내면 LED 켜기"])])),
        ("5주차_서보모터.pdf", "PROFESSOR_SLIDE", base.pages("5주차 서보 모터", [
            ("서보 모터 제어", ["Servo.h, attach, write", "각도 0~180"]),
            ("실습", ["가변저항으로 각도 조절", "연습: 초음파 거리에 따라 각도 바꾸기"])])),
        ("7주차_적외선센서.pdf", "PROFESSOR_SLIDE", base.pages("7주차 적외선 센서 활용", [
            ("적외선 통신 원리", ["IR 송신과 수신 모듈", "38kHz 반송파"]),
            ("IR 리모컨 값 읽기", ["IRremote 라이브러리", "IrReceiver.decode", "연습: 버튼마다 코드 출력하기"]),
            ("리모컨으로 제어하기", ["버튼 코드로 LED 켜고 끄기", "연습: 리모컨으로 서보 모터 각도 바꾸기"])])),
    ],
}


def turn(token, conversation_id, message=None, action="AUTO", period_plan=None, source_message_id=None,
         offer_message_id=None):
    body = {"requestedAction": action, "idempotencyKey": str(uuid.uuid4())}
    if message is not None:
        body["message"] = message
    if period_plan is not None:
        body["periodPlan"] = period_plan
    if source_message_id is not None:
        body["sourceMessageId"] = source_message_id
    if offer_message_id is not None:
        body["offerMessageId"] = offer_message_id
    result = {"action": action, "message": message, "responseType": None, "reply": "", "offer": None, "error": None,
              "draft": None, "userMessageId": None, "assistantMessageId": None}
    started = time.time()
    req = urllib.request.Request(base.BASE + "/api/ai/conversations/%s/messages" % conversation_id,
                                 data=json.dumps(body, ensure_ascii=False).encode("utf-8"), method="POST",
                                 headers={"Accept": "text/event-stream", "Content-Type": "application/json; charset=utf-8",
                                          "Authorization": "Bearer " + token})
    try:
        resp = urllib.request.urlopen(req, timeout=600)
    except urllib.error.HTTPError as e:
        result["error"] = "HTTP %s %s" % (e.code, e.read().decode("utf-8", errors="replace")[:300])
        return result
    decoder = codecs.getincrementaldecoder("utf-8")(errors="replace")
    buffer = ""
    with resp:
        while True:
            chunk = resp.read(1)
            if not chunk:
                break
            buffer += decoder.decode(chunk)
            while "\n\n" in buffer:
                frame, buffer = buffer.split("\n\n", 1)
                name, payload = base.parse_frame(frame)
                if name is None:
                    continue
                if name == "message.completed":
                    result["responseType"] = payload.get("responseType")
                    result["reply"] = payload.get("reply") or result["reply"]
                    result["offer"] = payload.get("offerAction") or result["offer"]
                    result["userMessageId"] = payload.get("userMessageId")
                    result["assistantMessageId"] = payload.get("assistantMessageId")
                    if payload.get("periodPlanDraft"):
                        result["draft"] = payload["periodPlanDraft"]
                elif name == "message.delta":
                    result["reply"] += payload.get("text") or ""
                elif name == "offer.ready":
                    result["offer"] = payload.get("offerAction")
                elif name == "period_plan.ready":
                    result["draft"] = payload
                elif name == "message.error":
                    result["error"] = "%s %s" % (payload.get("code"), payload.get("message"))
    result["seconds"] = round(time.time() - started, 1)
    premises = (result["offer"] or {}).get("premises") or []
    log("--- [%s] %ss type=%s offer=%s premises=%d error=%s" % (action, result["seconds"], result["responseType"],
                                                               (result["offer"] or {}).get("type"), len(premises),
                                                               result["error"]))
    if message:
        log("    나: " + message[:120])
    log("    AI: " + (result["reply"] or "")[:400].replace("\n", " / "))
    for p in premises:
        log("    전제 #%s: %s" % (p.get("id"), p.get("text")))
    return result


def offer_of(token, cid, last, turns):
    """기간 계획 제안이 나올 때까지 짧게 재촉한다(새 정보는 더하지 않는다)."""
    for _ in range(3):
        if (last.get("offer") or {}).get("type") == "CREATE_PERIOD_PLAN" or last.get("error"):
            break
        last = turn(token, cid, "이대로 오늘 계획 만들어줘")
        turns.append(last)
    return last


def press(token, cid, offer_turn, today):
    offer = offer_turn.get("offer") or {}
    period = {"periodStartDate": offer.get("periodStartDate") or today.isoformat(),
              "periodEndDate": offer.get("periodEndDate") or today.isoformat(),
              "intensity": offer.get("intensity") or "NORMAL", "courseIds": offer.get("courseIds") or []}
    return turn(token, cid, None, "CREATE_PERIOD_PLAN", period, offer_turn.get("userMessageId"),
                offer_turn.get("assistantMessageId"))


def items_of(draft):
    return ((draft or {}).get("proposal") or {}).get("items") or []


def text_of(item):
    return " ".join(str(item.get(k) or "") for k in ("title", "description", "doneCriteria", "learningGoal"))


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--base", default="http://localhost:8086")
    ap.add_argument("--db", default="memo_cintent_verify")
    ap.add_argument("--out", default="build/verify-consult-intent.json")
    args = ap.parse_args()
    base.BASE = args.base.rstrip("/")
    base.DB = args.db
    today = datetime.date.today()

    email = "cintent-%s@memo-test.invalid" % uuid.uuid4().hex[:8]
    password = secrets.token_urlsafe(16)
    call("POST", "/auth/signup", body={"email": email, "password": password, "nickname": "의도검증2"})
    status, body = call("POST", "/auth/login", body={"email": email, "password": password})
    token = body["token"]
    record("합성 계정", status == 200, email=email)

    material_ids = []
    for title, files in MATERIALS.items():
        status, course = call("POST", "/courses", token, {"title": title})
        for filename, mtype, content in files:
            raw, ctype = base.multipart([("file", filename, "application/pdf", base.pdf(content))])
            status, res = call("POST", "/courses/%s/materials?materialType=%s" % (course["courseId"], mtype), token,
                               raw=raw, content_type=ctype)
            material_ids.append((res or {}).get("materialId"))
            record("업로드 " + filename, status in (200, 201), materialId=(res or {}).get("materialId"))

    def statuses():
        return [call("GET", "/materials/%s/analysis-status" % m, token)[1] or {} for m in material_ids]
    done = ("DONE", "PARTIAL", "FAILED", "NO_TEXT", "UNAVAILABLE")
    states, took = base.wait_for(statuses, lambda ss: all(s.get("state") in done for s in ss), 1800, "자료 분석")
    record("자동 분석 종료", all(s.get("state") in ("DONE", "PARTIAL") for s in states), seconds=round(took),
           states=sorted({str(s.get("state")) for s in states}))

    status, conv = call("POST", "/ai/conversations", token, {"scope": "TODAY"})
    cid = conv["conversationId"]
    turns = []
    REPORT["turns"] = turns
    last = None
    for said in ["요즘 뭐부터 정리하면 좋을까?", "여러 과목이 비슷하게 막막해", "딱히 하나는 없어요", "웹서버프로그래밍", SCOPE,
                 "3시간정도", "집중으로 하면 뭐가 바뀌어?", "보통으로 해줘"]:
        last = turn(token, cid, said)
        turns.append(last)
        if last.get("error"):
            record("상담 턴", False, error=last["error"])
            return finish(args)

    drafts = []
    for round_no in (1, 2, 3):
        if round_no > 1:
            last = turn(token, cid, "계획 초안 다시 생성해줘")
            turns.append(last)
        offered = offer_of(token, cid, last, turns)
        made = press(token, cid, offered, today)
        turns.append(made)
        draft = made.get("draft") or {}
        record("초안 %d 생성" % round_no, bool(draft.get("proposalId")), proposalId=draft.get("proposalId"),
               premises=len((offered.get("offer") or {}).get("premises") or []), error=made.get("error"))
        if not draft.get("proposalId"):
            return finish(args)
        status, full = call("GET", "/plans/proposals/%s/draft" % draft["proposalId"], token)
        drafts.append(full or draft)
        last = made

    third = drafts[2]
    pid = third["proposalId"]

    # ===== 기준 1: 지시문 =====
    request = json.loads(base.mysql("SELECT plan_request_json FROM ai_proposals WHERE proposal_id=%d" % pid)[0][0])
    instruction = request.get("instruction") or ""
    lines = [l[2:] for l in instruction.splitlines() if l.startswith("- ")]
    REPORT["criteria"]["1_instruction"] = lines
    record("기준 1 세 번째 초안의 지시문에 범위 발언이 남는다", SCOPE in lines and BUTTON_PLACEHOLDER not in instruction,
           utterances=len(lines), hasScope=SCOPE in lines, hasPlaceholder=BUTTON_PLACEHOLDER in instruction)

    # ===== 기준 2: 단계별 입력 =====
    rows = base.mysql("SELECT call_kind, user_prompt LIKE '%%jstl부터 역순%%', CHAR_LENGTH(user_prompt) "
                      "FROM plan_generation_traces WHERE generation_id=(SELECT generation_id FROM plan_generation_traces "
                      "WHERE user_id=(SELECT user_id FROM ai_proposals WHERE proposal_id=%d) ORDER BY trace_id DESC LIMIT 1) "
                      "ORDER BY call_order" % pid)
    stages = {r[0]: r[1] == "1" for r in rows}
    REPORT["criteria"]["2_stage_inputs"] = rows
    record("기준 2 범위 추출·자료 선택·계획 호출 입력에 범위 발언이 실렸다",
           bool(stages) and all(stages.get(k, True) for k in ("SCOPE", "SELECTION", "PLAN")), stages=stages)

    # ===== 기준 3: 항목 =====
    summary = []
    for n, d in enumerate(drafts, 1):
        its = items_of(d)
        joined = " ".join(text_of(i) for i in its)
        summary.append({"draft": n, "proposalId": d.get("proposalId"), "items": [(i.get("title"), i.get("expectedMinutes")) for i in its],
                        "jstl": "JSTL" in joined.upper(), "ir": ("적외선" in joined or "IR" in joined.upper()),
                        "warnings": [(w.get("code")) for w in ((d.get("scopeReport") or {}).get("intentWarnings") or [])],
                        "scopes": [(s.get("courseTitle"), s.get("boundary"), s.get("verified"))
                                   for s in ((d.get("scopeReport") or {}).get("scopes") or [])]})
    REPORT["criteria"]["3_items"] = summary
    record("기준 3 세 번째 초안이 JSTL과 적외선 센서를 다룬다", summary[2]["jstl"] and summary[2]["ir"],
           jstl=summary[2]["jstl"], ir=summary[2]["ir"], scopes=summary[2]["scopes"])
    for s in summary:
        log("  초안 %d (#%s) JSTL=%s 적외선=%s 경고=%s" % (s["draft"], s["proposalId"], s["jstl"], s["ir"], s["warnings"]))
        for title, minutes in s["items"]:
            log("     - %s (%s분)" % (title, minutes))

    # ===== 기준 4: 메시지 종류 =====
    kinds = base.mysql("SELECT IFNULL(message_kind,'NULL'), role, COUNT(*), SUM(content='%s') FROM ai_messages "
                       "WHERE conversation_id=%d GROUP BY message_kind, role" % (BUTTON_PLACEHOLDER, cid))
    REPORT["criteria"]["4_message_kinds"] = kinds
    action_only = [k for k in kinds if k[0] == "ACTION_ONLY"]
    typed_placeholder = [k for k in kinds if k[0] == "USER_TEXT" and k[3] != "0"]
    record("기준 4 버튼 메시지는 ACTION_ONLY, 쓴 글은 USER_TEXT", bool(action_only) and int(action_only[0][2]) == 3
           and not typed_placeholder, kinds=kinds)

    # ===== 관찰 5: 전제·버튼 승인 =====
    brief_rows = base.mysql("SELECT items FROM ai_plan_briefs WHERE conversation_id=%d" % cid)
    brief = json.loads(brief_rows[0][0]) if brief_rows else []
    REPORT["criteria"]["5_brief"] = [
        {"id": b.get("id"), "kind": b.get("kind"), "speaker": b.get("speaker"), "accepted": bool(b.get("accepted")),
         "grounded": bool(b.get("basisMessageId")), "removed": bool(b.get("removed")), "flow": b.get("flowProposalId"),
         "offers": len(b.get("offers") or []), "implicitApprovals": len(b.get("implicitApprovals") or []),
         "text": b.get("text")} for b in brief]
    offered_turns = [t for t in turns if ((t.get("offer") or {}).get("premises"))]
    approved = [b for b in brief if b.get("implicitApprovals")]
    log("\n합의 항목:")
    for b in REPORT["criteria"]["5_brief"]:
        log("  #%(id)s %(kind)s %(speaker)s 수락=%(accepted)s 근거=%(grounded)s 삭제=%(removed)s 흐름=%(flow)s "
            "제안표시=%(offers)s 버튼승인=%(implicitApprovals)s | %(text)s" % b)
    record("관찰 5 제안 카드의 전제와 버튼 승인(모델이 전제 번호를 낼 때만 생긴다)", True,
           offersWithPremises=len(offered_turns), itemsWithImplicitApproval=len(approved))
    finish(args)


def finish(args):
    out = pathlib.Path(args.out)
    out.parent.mkdir(parents=True, exist_ok=True)
    out.write_text(json.dumps(REPORT, ensure_ascii=False, indent=1, default=str), encoding="utf-8")
    failed = [s for s in REPORT["steps"] if not s["ok"]]
    log("\n결과: %d개 중 %d개 통과 → %s" % (len(REPORT["steps"]), len(REPORT["steps"]) - len(failed), out))
    sys.exit(1 if failed else 0)


if __name__ == "__main__":
    main()
