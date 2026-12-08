# 07. 아이디어 주차장 (Ideas Parking Lot)

> 이 문서는 **결정이 아니라 기억**이다. 여기 적힌 것은 약속이 아니며, 갱신 의무도 없다.
> 규칙: append-only. 떠오르면 한 줄이라도 적는다. 정리는 주간 회고 때 한다.
> 기획서(01~21)로 승격되기 전까지 모든 미확정 아이디어는 여기 산다.
> 상태 표기: `검토 전` / `n차 이후 검토` / `보류` / `기각(사유)` / `승격(문서명)`

---

## 지출계획 AI 추천 (2026-07-05, 대화)

- 입력 방식은 **상담형이 아니라 기록형**. 근거: 사람은 자기 지출을 부정확하게 기억함(실제보다 30~40% 과소 보고). 상담형은 부정확한 기억이 입력이라 추천 퀄리티 상한이 낮음.
- 콜드 스타트는 온보딩 고정 질문 3~4개로 해결: 월 수입(대략) / 고정비 / 이번 달 큰 지출 예정. 1차 계획 골격은 AI 없이 규칙 기반으로 충분.
- 흐름: 온보딩(1회) → 지출 퀵로그 누적(15초 예산) → 월말 "지출계획 후보 받기"(사용자 트리거) → AI 후보 → 확인 → 수정 → 적용 → 실적이 다음 달 후보에 반영(15장 피드백 루프).
- 기존 설계에 새 개념 불필요: `ai_suggestions.suggestion_type = SPENDING_PLAN` 추가 수준.
- 토큰 비용 전략: **서버가 집계하고 AI는 해석만**. 원본 거래내역을 프롬프트에 넣지 않음(비싸고, 산수 틀리고, 개인정보 원칙 위반). 요청당 2~3천 토큰 수준 → 1인당 월 비용 원 단위. 안전장치 4종: 사용자 트리거 전용 / 결과 캐싱(ai_suggestions.content 저장, 같은 달 재요청 시 저장본) / 모델 티어링(집계 해석은 경량 모델) / 월 주기 기능이라 설계 자체가 rate limit.
- "토큰을 더 사서 감당"은 답이 아님. 비용은 설계 단계에서 해결. 비용이 문제 될 규모 = 수익화 시점.
- 상담형 채팅은 도입하더라도 "후보를 받은 뒤 조정하는 대화"로 축소. 장기.
- 상태: **3차(지출 기록) 이후 검토**

## 틈새 타깃 후보 (2026-07-05, 시장 분석 대화)

- 정면승부 금지: 가계부=토스/뱅크샐러드, AI 스케줄링=Motion/Reclaim, 올인원=히로/Notion, AI 일기=40+개. "생산성 앱 시장"이 아니라 틈새로 진입.
- 쐐기 후보 1: **한국 수험생/대학생 갓생 문화** — 열품타 계보. "무너져도 다시 잡는 앱" 메시지가 번아웃 담론과 부합.
- 쐐기 후보 2: **ADHD/실행기능 어려움 커뮤니티** — Motion조차 ADHD를 추천 대상으로 명시할 만큼 수요 검증됨. 이 앱의 설계(재배치 버튼, 자기비난 방지 언어, 초저마찰 입력, LIGHT 강도)가 우연히 이 집단에 정확히 부합.
- 공개 경로: 본인 30일 → 주변 5~10명(대학생) → 반응 시 틈새 커뮤니티 공개. 각 단계가 다음의 전제.
- 상태: **보류 (본인 30일 검증 통과 전에는 착수 금지)**

## 차별점 보호 원칙 (2026-07-05, 시장 분석 대화)

- 시장 경쟁 앱들의 공통 전제 = "더 생산적이 되고 싶다"(최적화). 이 앱의 전제 = "계획은 무너지고, 그건 실패가 아니다"(조정/회복). 같은 시장의 다른 앱이 아니라 다른 질문.
- 경쟁 앱이 안 하는 것 3개 = 이 앱의 존재 이유:
  1. **조정 이력의 1급 데이터화** (plan_item_events — 밀린 일이 빨간 뱃지가 아니라 분석 원천)
  2. **컨디션이 계획에 선행** (intensity + conditionTags)
  3. **도메인 교차** (수면 × 감정 × 이월 × 지출 — 한 그릇에 담긴 앱만 가능)
- 원칙: 구현 우선순위에서 이 3개는 절대 밀리지 않는다. 기능 추가 제안이 오면 "3개 중 무엇을 강화하는가"로 심사.
- 리스크 인지: 차별점이 전부 "써봐야 느껴지는" 종류라 스크린샷 마케팅이 어렵고 복사 가능. 해자는 기능이 아니라 축적된 개인 데이터와 루프.
- 상태: **원칙으로 상시 적용**

## 과거 계획 스냅샷 (2026-07-05, 이동 정책 논의)

- MVP는 이동 시 블록 레코드를 복제하지 않음(이력은 이벤트로 충분). "그날 원래 계획했던 것"의 정확한 복원이 필요해지면 복제(b) 방식 재검토.
- 상태: **필요 확인 전 보류**

## BehaviorPattern 엔티티화 (v2에서 이월)

- "알바 다음 날", "시험 전날" 같은 상황별 운영 규칙. conditionTags + plan_item_events 데이터가 쌓여 반복 사용이 확인되면 분리.
- 상태: **데이터 확인 후 (장기)**

## 소셜 템플릿 공유 (v2에서 이월)

- 개인 기록 없는 템플릿(루틴/계획 방식)만. 익명화·신고·운영 비용 때문에 별도 프로젝트 취급.
- 상태: **별도 프로젝트**

---

## 운영 메모 (프로세스)

- 진실의 원천 = `docs/product` 마크다운. docx는 마일스톤 스냅샷(현재 최신: v2.1, 2026-07-05 — 저장소에는 없다).
- 캡처는 초저마찰(폰 메모/GitHub 이슈 한 줄), 정리는 주 1회 이 파일로. 이 앱의 철학과 동일: 기록은 가볍게, 정리는 나중에.
- AI 병행 운영: 발산(브레인스토밍, 초안, 설명)은 GPT / 수렴(설계 확정, 트레이드오프 판정, 구현, 문서 생성)은 Claude. GPT에 물을 때는 docs/product 핵심 + changelog를 컨텍스트로 제공하고 "확정 설계와 충돌하는 제안 금지" 명시.
- (2026-10-25) 지금 실제 관행: 설계·구현 계획·코드는 Codex 리뷰(REVISE → 재리뷰 → APPROVED)를 거친다. 계획·작업 기록은 `docs/handoff/`에 남긴다.
- 대화에서 결정이 나오면 세션 끝에 changelog/ideas 형식으로 추출해 저장소에 커밋. docx 재발행은 v3급 마일스톤에서만.

## Pending 알림 정책 / 설정 (2026-07-08, 대화)

- pending은 이전 운영일의 미정리 ScheduleBlock이며, 실패가 아니라 정리 대상이다.
- 기본 방향은 다음 날 아침 pending 요약 알림이다.
- 사용자를 즉시 압박하지 않는 것이 기본값이다.
- 선택 설정으로 TIME_FIXED 블록의 end_time이 지난 뒤 즉시 알림을 제공할 수 있다.
- 즉시 알림은 TASK에는 적용하지 않는다. TASK는 start_time/end_time이 없기 때문이다.
- 설정 후보:
  - 알림 끄기
  - 다음 날 아침 요약
  - 시간이 지난 TIME_FIXED 즉시 알림
  - 둘 다
- 세부 설정 후보:
  - morningReminderTime
  - immediateReminderDelayMinutes
  - quietHours
- 실제 PWA notification / push notification 구현은 MVP 제외이며, 1차-D 이후 또는 별도 릴리스에서 검토한다.
- 상태: **1차-D 이후 검토**

## 완료/완료취소 반복 호출 장기 보안 전략 (2026-07-09, 보류)

- Redis 기반 rate limiting은 외부 사용자 공개 전 검토한다.
- Bucket4j 또는 Filter/Interceptor 기반 사용자별 요청 제한은 1차 MVP 이후 검토한다.
- AOP 커스텀 어노테이션 기반 초단기 중복 요청 차단은 필요성이 확인된 뒤 검토한다.
- 프론트 debounce/pending은 UX용이며 보안 대책이 아니다.
- 상태: **1차 MVP 이후 / 외부 사용자 공개 전 검토**

## ScheduleBlock scale-up / rescale 장기 검토 (2026-07-09, 보류)

- 현재 1차-A는 "못 한 것을 실패 처리하지 않고 재배치/축소/보류하는 루프"에 집중한다.
- reduce는 작게 줄이기 의미를 유지한다.
- 사용자가 컨디션이 좋거나 시간이 남을 때 기존 항목을 더 크게 확장하고 싶을 수 있다.
- 예:
  - "영어 단어 5개" -> "예문까지 10개 정리"
  - "자료구조 30분 보기" -> "연결 리스트 문제 3개 풀기"
  - "20:00-20:30" -> "20:00-21:00"
- UX 후보:
  - 항목 메뉴에 "더 해보기" 또는 "늘리기" 액션 추가
  - 시간 있는 항목에 "+30분" 퀵 버튼 제공
  - 모바일에서는 모달보다 빠른 퀵 액션 우선 검토
- 도메인 후보:
  - reduce와 통합한 rescale보다는 별도 expand/extend 액션 우선 검토
  - 이벤트 타입 후보: EXPANDED 또는 EXTENDED
  - SCALE_UP / SCALE_DOWN으로 일반화할지는 실제 사용 데이터 확인 후 판단
- 보류 이유:
  - 현재 1차-A 범위를 넘는다.
  - scale-up은 아직 실제 사용 필요성이 검증되지 않았다.
  - rescale로 미리 추상화하면 reduce/move/hold처럼 선명한 도메인 액션 경계가 흐려질 수 있다.
- 상태: **1차-A 완료 후 30일 자가사용 중 필요성 확인**

## plan_item_events 이력 시스템 고도화 후보 (2026-07-09, 보류)

- 조정 이벤트의 before/after blockType 및 start/end time 컬럼 활용
- Snapshot 방식
- Versioning 방식
- JSON `change_log` 방식
- 상태: **장기 이력 시스템 고도화 시 검토**

## 운영일과 달력 날짜 분리 (2026-08-03, 보류)

- 최신 `ExecutionItem.scheduledDate`는 실제 달력 배치 날짜로 사용하고 `TIME_FIXED` 시작 시각의 날짜와 일치시킨다.
- 자정 이후 활동을 전날 생활로 묶는 기능이 실제로 필요하면 `operationalDate` 또는 사용자별 하루 경계 설정을 별도 필드/정책으로 추가한다.
- `scheduledDate` 하나에 달력 날짜와 생활 운영일 두 의미를 다시 섞지 않는다.
- 상태: **자가사용 중 자정 이후 일정이 반복될 때 검토**

## ContextItem 교체·유효 기간 고도화 (2026-08-03, 승격)

- `valid_from`, `valid_to`, `supersedes_context_item_id`, `withdrawn_at`, 철회 상태를 목표 DB 계약에 포함한다.
- 다음 상황에서 기존 컨텍스트를 덮어쓰지 않고 교체·철회 이력을 사용한다.
  - 학기와 방학처럼 같은 제약의 유효 기간이 명확히 바뀜
  - 알바 일정·선호·목표가 이전 내용과 자주 충돌함
  - 왜 과거 컨텍스트가 더 이상 적용되지 않는지 설명해야 함
- 상태: **승격 (`03-planning-system.md`, `04-requirements.md`, `05-database.md`)** → (2026-10-25) ContextItem은 만들지 않았고, 같은 생각(교체·철회·적용 범위)은 `user_contexts`의 SUPERSEDED·WITHDRAWN·scope 열로 구현됐다(13번 §12.1, 18번) → (2026-12-07) 상담의 교체(`replaces`)·기간 한정 저장·변경 이력·되돌리기·백그라운드 정리까지 구현됐다(22번)

## 외부 ChatGPT 대화 가져오기 (2026-08-03, 승격)

- 외부 대화 텍스트를 붙여넣거나 파일로 가져와 목표·결정·제약·계획 후보로 변환하는 진입점을 검토한다.
- 가져온 내용도 자동으로 공식 PlanItem/ContextItem에 저장하지 않고 AIProposal 검토 흐름을 거친다.
- 원문 전체를 장기 컨텍스트로 취급하지 않고 사용자가 확정한 항목만 재사용한다.
- 상태: **문서 승격(`04-requirements.md` REQ-AI-011/012), 미구현** (2026-10-25 확인: 코드 0건)

## 전체 캘린더 보기 (2026-08-03, 보류)

- 캘린더는 별도 실행 원본을 만들지 않고 `ExecutionItem`을 읽는 세 번째 표현 방식으로만 구현한다.
- 리스트의 ghost/diff와 주간 시간표 동기화가 안정되기 전에는 새 캘린더 화면을 만들지 않는다.
- 상태: **리스트 → 시간표 검증 후** (2026-10-25: 일정 탭의 주간 보기까지 있음, 캘린더 없음)

## AI 응답 계약 경량화 (2026-08-06, 대화)

- 문제: 사용자 답변과 큰 구조화 데이터를 한 번에 생성하면 같은 내용이 중복되고, 기존 계획에서 일부만 바꾸는 요청에도 전체 계획을 다시 출력하게 된다. 출력 한도에 걸리면 JSON 전체가 불완전해질 수 있다.
- 현재 `max-completion-tokens=1200`은 자연어 답변과 구조화 JSON이 함께 쓰는 상한이다. reasoning 모델이 내부 추론에 큰 몫을 쓰면 사용자에게 보이는 답변이나 뒤쪽 JSON이 짧아질 수 있으므로, 파서나 스키마 기술만으로 해결됐다고 보지 않는다.
- AI는 편한 상담을 우선하며, 사용자가 계획 생성·조정을 명시적으로 요청하거나 동의했을 때만 계획 후보를 만든다.
- 현재 구현된 최상위 계약 `CHAT / OFFER / PROPOSAL`은 유지한다. `CHAT` 안에서 추가 질문을 할 수 있으므로 `ASK`를 당장 별도 타입으로 늘리지 않는다.
- 일반 상담과 추가 질문은 `CHAT`, 계획 정보는 충분하지만 사용자가 요청하지 않은 경우는 `OFFER`, 명시적 요청이나 동의가 있는 경우만 `PROPOSAL`을 사용한다.
- 계획 기능이 기존 계획 조정까지 확장될 때 `PROPOSAL`의 내용 또는 하위 종류를 다음처럼 나누는 방안을 검토한다.
  - `PLAN_DRAFT`: 새 계획을 처음 만들 때 새 항목 후보 전체를 반환
  - `PATCH`: 기존 계획을 조정할 때 바뀌는 내용만 반환
- `PATCH`의 동작 후보는 `CREATE`, `MOVE`, `REDUCE`, `HOLD` 등 현재 실행 조각 액션과 맞춘다. 여기서 `PATCH`는 HTTP 메서드가 아니라 AI 변경 제안 형식이다.
- 서버는 기존 데이터와 변경 명령을 결합해 변경 전후 미리보기를 만들고, 소유권·날짜·시간·상태 불변조건을 검사한다.
- AI 응답을 바로 공식 데이터에 반영하지 않는다. `AIProposal → 사용자 수정·선택 → 적용` 원칙을 그대로 유지한다.
- 제안 이후 사용자가 원본 계획을 수정한 경우를 막기 위해 `baseVersion` 또는 동일 목적의 버전 검사가 필요하다. 사용자가 직접 수정한 필드는 AI 재조정 시 기본 보호한다.
- 현재의 1회 호출 스트리밍은 자연어 답변 뒤 구분자와 JSON을 붙이고 서버가 파싱·검증하는 구조다. Spring AI에서 스트리밍과 `.entity()` 기반 구조화 출력을 같은 호출로 쓰기 어려워 채택한 현행 계약을 이 아이디어 때문에 바로 교체하지 않는다.
- Structured Outputs는 응답 형식을 고정하는 장기 후보지만 출력 한도 초과, 의미상 잘못된 값, 일정 충돌까지 해결하지는 않는다. 도입하더라도 작은 응답 계약과 서버 검증이 필요하다.
- 확장 판단: 기존 계획 조정은 변경점 `PATCH`, 새 계획 생성은 제한적으로 `PLAN_DRAFT`를 사용한다. 전체 기존 계획을 매번 재출력하는 방식은 기본값으로 삼지 않는다.
- 상태: **일반 AI 상담·계획 조정 계약을 확장할 때 승격 검토**
- (2026-10-25 메모) 위 본문의 전제(`max-completion-tokens=1200`, 한 응답 안의 CHAT/OFFER/PROPOSAL)는 그 뒤 바뀌었다: 진행 중 요청(`ai_conversation_drafts`, 09-08),
  기간 계획 공통 경로(`PlanDraftService`, 09-16), 기존 조각 변경 제안(`EXECUTION_CHANGE`, `CREATE/REDUCE/MOVE/DROP`). 상담이 기존 일정·조각을 id로 바꾸는
  공백은 2026-10-26 상담 도구 단계와 변경 묶음으로 구현됐다(99-changelog 2026-10-26).

## 일정 계산·자연어 날짜 기술 후보 (2026-08-06, 기술 탐색)

- 장기 역할 분리 후보:
  - GPT: 사용자의 목표·제약·선호·변경 의도 해석
  - Spring 서버: 데이터 검증, 변경 전후 미리보기, 승인 적용
  - 일정 계산 엔진: 일정 충돌, 마감, 하루 상한, 기존 배치 유지 등을 계산
- `Timefold Solver`는 Java/Spring 환경에서 강한 규칙과 선호 규칙을 함께 다루는 일정 최적화 후보다. 실행이 밀렸을 때 완료된 조각은 고정하고 남은 조각만 다시 계산하는 방향과 잘 맞는다.
- `OR-Tools CP-SAT`도 복잡한 일정 최적화가 가능하지만 직접 제약 모델을 더 낮은 수준에서 구성해야 하므로 우선 후보는 Timefold다.
- `Natty`는 영어 자연어 날짜 표현을 실제 날짜·시간으로 바꾸는 보조 파서다. 한국어 중심 서비스에서 신뢰할 만한 핵심 날짜 엔진으로 사용하지 않는다.
- 한국어 날짜는 당분간 `java.time` 기반의 자주 쓰는 규칙과 GPT의 ISO 날짜 후보 추출을 조합하고, 서버가 `Asia/Seoul` 기준으로 검증한다. 모호한 표현은 자동 확정하지 않고 사용자에게 후보를 확인받는다.
- `Duckling`은 한국어 시간 규칙 후보지만 별도 실행 환경의 운영 부담이 있어 현재는 보류한다.
- `BAML`은 구조화 출력·테스트·모델 교체를 체계화하는 후보, `LangGraph`·`Temporal`은 장시간 AI 작업의 중단·재개와 장애 복구 후보로만 기록한다.
- Kafka·Redis·벡터 DB는 현재의 JSON 형식, 출력 토큰, 일정 계산 문제를 직접 해결하지 않으므로 이 문제의 해결책으로 도입하지 않는다.
- 상태: **승격(`03-planning-system.md`, `04-requirements.md`, `05-database.md`, `06-mvp-roadmap.md`) — 2026-08-06, Timefold Solver 2.4.0을 새 PROPOSAL 항목의 7일 범위 후보 배치 한 바퀴에 한해 도입했다.** 범위는 새 후보 배치 계산 하나로 좁게 유지했다: 기존 ExecutionItem을 옮기거나 줄이거나 보류하는 PATCH 재계획, ContextItem 기반 장기 자동 학습, 상시 자동 재계획(daemon/SolverManager), 실시간 ProblemChange 스트리밍은 이번에도 만들지 않았다 — 여전히 후속 범위다. `Natty`·`Duckling`·`BAML`·`LangGraph`·`Temporal`·Kafka·Redis·벡터 DB는 이 결정과 무관하게 계속 현재 구현 제외다.

## 설계 과밀화 방지 판정 (2026-08-06, 대화)

- 제품 비전과 `PlanItem → ExecutionItem → ExecutionRecord → ExecutionItemEvent` 분리는 과설계가 아니다. 계획, 실행 예정 조각, 실제 수행, 조정 사건은 제품의 핵심 질문에 각각 필요하다.
- `AI 제안 → 수정 → 승인 → 저장`, 오늘·계획·실행·기록의 책임 분리, 이동·축소·보류 이벤트 기록도 유지한다.
- 과설계가 되는 지점은 핵심 흐름을 실제로 끝까지 사용하기 전에 Timefold, Natty, BAML, LangGraph, Temporal, Kafka, Redis, 벡터 DB와 월간·연간 분석까지 동시에 구현하는 것이다.
- 지금 검증할 한 바퀴는 `상담 → 계획 초안/변경점 → 미리보기 수정 → 승인 → 계획·실행 반영 → 완료·부분 수행·미수행 기록 → 다음 상담 반영`이다.
- 현재 가장 큰 위험은 기능 부족보다 서로 다른 시기의 문서와 구현 범위를 한꺼번에 최신 설계로 오해하는 것이다. 장기 후보는 이 문서에 보관하고, 현재 구현 명세로 승격하기 전에는 필수 요구사항처럼 취급하지 않는다.
- 상태: **현재 구현 범위 판단 원칙으로 적용**

## AI 입력 컨텍스트 장기 고도화 후보 (2026-08-08, 대화)

- 현재 기준선은 `c13c19d`의 입력 예산 구조다. 현재 사용자 메시지를 별도로 보존하고, 남은 컨텍스트 예산을 최근 대화 50% / 장기 Context 35% / 이전 요약 15%로 기본 배분한 뒤 남는 공간을 최근 대화 → 장기 Context → 요약 순으로 재분배한다. 최근 메시지와 장기 Context는 중간에서 자르지 않고 온전한 단위로 포함·제외한다.
- **장기 Context 관련성 검색**: Context가 많이 쌓이면 단순히 최근 갱신된 ACTIVE/STALE 최대 30개를 보내는 방식은 현재 상담과 무관한 정보를 낭비할 수 있다. 실제 누적 데이터가 충분해진 뒤 현재 질문과 관련 있는 Context를 우선 선택하는 방식을 검토한다. 처음에는 단순 키워드·종류·연결 정보 같은 가벼운 기준부터 검토하고, 그것으로 부족하다는 근거가 생길 때만 의미 검색(embedding/vector 검색)을 후보로 올린다.
- **전체 프롬프트 기준 입력 예산**: 현재 `ai.context.max-input-tokens` 계산은 주로 현재 사용자 메시지와 Context 블록에 집중되어 있고, 긴 SYSTEM_PROMPT·현재 시간 블록·요청 모드·고정 안내문까지 모두 같은 예산에서 정밀하게 차감하지 않는다. 입력량이나 모델 한도가 실제 문제가 되면 고정 프롬프트까지 포함한 전체 입력 기준으로 예산을 계산한다. 정확한 tokenizer 라이브러리 도입은 모델 교체나 한도 문제가 실제로 나타날 때 판단하고, 그 전에는 현행 근사 계산을 유지한다.
- **오래된 대화 요약 생성**: `summary` 필드는 존재하지만 오래된 대화를 자동으로 요약해 갱신하는 흐름은 아직 없다. 대화가 길어져 최근 메시지만으로 맥락 유지가 어려워질 때 검토한다. 사용자 메시지마다 두 번째 AI 호출을 추가하는 방식은 기본값으로 삼지 않고, 일정 임계치 이후의 비동기/주기적 갱신이나 명시적 정리 시점 등 비용과 실패 복구를 함께 고려한다. 요약은 장기 Context의 확정 사실을 대신하지 않는 보조 정보로 유지한다.
- **질문별 예산 비율 조정**: 현재 50/35/15는 최적값으로 확정한 것이 아니라 안전한 기본값이다. "아까 말한 것"처럼 최근 대화가 중요한 질문과 "내 생활 패턴을 반영해줘"처럼 장기 Context가 중요한 질문을 구분해 비율을 바꾸는 방식은 실제 사용 데이터가 쌓인 뒤 검토한다. 예산 비율 결정만을 위해 OpenAI 호출을 한 번 더 추가하지 않는다.
- 위 항목들은 현재 상담 흐름의 정확성을 위해 바로 필요한 작은 보완과 구분한다. 현재 요청 메시지를 최근 과거 대화에서 제외하는 것, 최근 대화를 USER↔ASSISTANT 대화 턴 단위로 보존하는 것은 별도 후속 수정 대상으로 보고 이 장기 아이디어 때문에 미루지 않는다.
- 상태: **자가사용으로 Context 누적·긴 대화·입력 예산 문제가 실제로 관찰된 뒤 검토**

## 로컬 ObjectMapper를 공용 빈으로 정리 (2026-09-07, 후속 작업)

- (2026-10-25 갱신) 지금은 `new ObjectMapper()`가 src/main의 **29개 파일**에 있다(`grep -rl "new ObjectMapper()" src/main/java`). 처음 적을 때(2026-09-07)는 11곳이었다:
- 서비스 11곳이 `new ObjectMapper().findAndRegisterModules()`로 매퍼를 직접 만든다:
  `AiConversationService`, `AiProposalPersistenceService`, `AiProposalService`,
  `ScheduleImageVisionClient`, `ExecutionItemService`, `PeriodPlanDraftGenerator`,
  `PlanItemService`, `PlanJudgmentService`, `PlanSnapshotCodec`, `PlanStrategyCodec`,
  `SchedulePreviewService`. `JacksonConfig`가 등록한 공용 빈이 있는데도 그렇다.
- 문제는 설정이 갈라진다는 것이다. 실제로 공용 빈은 `WRITE_DATES_AS_TIMESTAMPS`가 켜져
  있었고(`Jackson2ObjectMapperBuilder.json()`이 Boot 커스터마이저를 안 거친다), 그 사실이
  일정 후보 payload가 `[2026,9,7,17,0]`으로 저장되는 것으로 드러날 때까지 아무도 몰랐다.
  빈은 2026-09-07에 고쳤다.
- **일괄 치환하지 않는다.** 로컬 매퍼는 `FAIL_ON_UNKNOWN_PROPERTIES`가 **켜져** 있고
  공용 빈은 꺼져 있다. 그냥 바꾸면 모르는 필드를 조용히 버리게 되고, 그 필드가 사라지는
  것은 Bean Validation이 보지 못한다. 같은 함정을 11번 반복하는 셈이다.
- **한 곳씩, 그 경로가 엄격함에 기대는지 확인한 뒤 교체한다.** 기대고 있으면
  `ScheduleSuggestionService.readAndValidatePayload`처럼 그 읽기에만
  `objectMapper.readerFor(...).with(FAIL_ON_UNKNOWN_PROPERTIES)`를 건다.
- 특히 조심할 곳: `PlanJudgmentService`, `PeriodPlanDraftGenerator`. 모델 출력의
  과다생성 방지 검증이 걸려 있어 모르는 필드가 조용히 통과하면 그 검증이 헐거워진다.
- 상태: **후속 작업. 한 곳씩 확인 후 교체하며, 일괄 치환은 하지 않는다**

## 통합 기획서 v6.2 대조에서 보류한 것 (2026-11-01, 대화)

결정은 99번 2026-11-01 절. 여기는 다시 꺼낼 때의 메모다.

- **diff 층** — 변경을 원래 자리에 겹쳐 보이기(떠나는 자리 흐리게, 오는 자리 점선). 판단(`getDiffFor(executionItemId)`)은 뷰를 모른다. 렌더러는 리스트 → 주간 표 → 월간 순. 필요하다고 판단, 착수 시점 미정. 상태: **보류**
- **flexibility** — 수업·알바는 routines·약속으로 분리돼 있고 마감은 `deadline_at`이 있어 지금은 불필요. 다시 꺼내면 5종 enum이 아니라 독립 제약(시각 고정·길이 조절·날짜 이동 범위·마감·횟수), 아마 "고정" 잠금 하나부터. 상태: **보류**
- **Quick** — 데이터를 소유하지 않는 입구. 순서 안: 기존 경로 묶기(조각 추가·방금 한 것 기록·AI 패널) → 오늘 상태 3단계(수면·감정·컨디션, v2.1 `quick_logs`) → 지출(위 「지출계획 AI 추천」). 상태: **보류(다른 기능이 안정된 뒤)**
- **롤링 배치 미배치 이유 저장** — 지금은 `place` 응답에만 있어 새로고침하면 사라진다. 상태: **보류**
- **시간 겹침 재검증** — 상담 변경 묶음·일반 AI 제안 적용에는 계획 확정(`PlanConfirmScheduleGuard`)의 겹침 검사가 없다. 막을지 경고만 할지 미정. 상태: **검토 전**
  - 근거 보탬(2026-11-02 조사 A6): `PlanConfirmScheduleGuard`는 그대로 못 쓴다 — 무조건 잠금 조회(`*ForUpdate`), 반환값 없이 `ConflictException`, 입력이 `EditedProposalItem` 전용이라 변경 뒤 가정 상태를 모른다. 잠금 없이 가정 상태로 막힌 시간을 만드는 `AvailabilityEstimateService`가 재사용 대상. `basis_fingerprint` 범위(`ChangeBundleService.range`, op 날짜 최소~최대 + 1일) 밖으로 나가는 두 경우: 반복 일정 생성·수정의 이후 회차(`affectedDates`가 `effectiveFrom`뿐), 전날 시작해 자정을 넘는 실행 조각(조회가 `scheduled_date` 기준).

## 확인된 결함·후속 작업 (2026-11-02, 문서 현행화 조사)

아이디어가 아니라 코드에서 확인한 사실이다(로컬 ObjectMapper 항목과 같은 "후속 작업" 성격). 고치면 이 절에서 지우지 말고 상태만 바꾼다.

- **조건 없는 상태 전이** — 자료 분석 apply·dismiss: `CourseMaterialAnalysisMapper.xml:68-72` `WHERE analysis_id = #{analysisId}`뿐(status·user_id 조건 없음. version 열이 없는 단방향 상태 표라 status 조건이 맞는 방법), 매퍼 반환형 `void`(`CourseMaterialAnalysisMapper.java:57`), 행 잠금 없음. 같은 모양: 학습 추천 `StudyRecommendationMapper.xml:45-53`(`updateStatus`·`attachProposal`), 읽기는 `FOR UPDATE` 없는 `findByIdAndUserId`(`:34-36`)이고 상태 확인은 메모리에서(`PlanningAgentService.java:113`). 고치는 모양: `AND user_id = … AND status = …` + 반환형 `int` + 0행 409, 또는 맨 앞 `lock*`(`FOR UPDATE`) — CONVENTIONS.md 「상태 전이」 규칙. 동시 apply 재현 테스트를 같이 둔다. 2026-11-02 전수 확인으로 대체됐다 — 아래 「상태 전이 보호 없음」 항목들과 감사 표 `docs/handoff/state-transition-audit-2026-11-02.md`. 학습 추천 **적용**은 제안 행 잠금으로 보호돼 있었다. 상태: **후속 작업**
- **`FindAssignmentsTool` 설명의 `ESTIMATED`** — `FindAssignmentsTool.java:33`이 마감 출처로 `ESTIMATED 추정`을 알려 주지만 그 값을 쓰는 코드가 없고(쓰기는 `DueSource.SOURCE`·`USER`뿐: `CourseAssignmentService.java:123, 284, 330`) DB 0건이다. 설명에서 뺄지, 서버가 추정 마감을 쓰기 시작할지 정한다. 상태: **검토 전**
- **`FindTasksTool` 설명** — `PLANNED 할 일, DONE 완료, HOLD 보류` 세 값만 적지만 결과는 그 행의 상태를 그대로 보낸다(`FindTasksTool.java:69`). `ExecutionStatus.PARTIAL`·`CANCELLED`를 쓰기 시작하면 설명도 같이 고친다. 상태: **조건부**
- **`TopicChangeProposalService.java:43` 클래스 주석** — "트리 버전이 맞지 않으면 CONFLICT로 남기고 409"라고 적지만 그 서비스는 `TopicChangeProposalStatus.CONFLICT`를 쓰지 않는다(쓰는 값: PROPOSED·APPLIED·DISMISSED·EMPTY·STALE·SUPERSEDED). 주석을 코드에 맞춘다. 상태: **후속 작업**
- **CI `test` 잡 빨간불** — api·ui 모두 dev-playground에서도 실패한다(2026-11-02 B3 게이트에서 확인). ui는 lint(`PlanScopeReport.jsx` fast-refresh, `PlanDraftOverview.test.jsx:241` 정규식 제어 문자), api는 실패 테스트 미확인(CI 로그는 로그인 필요 — 로컬 `./gradlew test -PexcludeDbTests`로 확인). 이게 남아 있으면 `context-layer` 잡이 빨개져도 구분되지 않는다. 상태: **해결(2026-11-11, 원격 CI api·ui 모두 통과 — api run 42964194546, ui run 42964225372)**. api 원인은 실패 테스트가 아니라 DB 이름이었다: 테스트는 `build.gradle`의 `spring.datasource.url` systemProperty(기본 `memo_test`, 2026-09-21 격리)로 붙는데 CI MySQL은 `memo`만 만들어 컨텍스트를 띄우는 테스트가 전부 실패했다 → `ci.yml`이 `memo_test`를 만들고 `-PtestDbUrl=$DB_URL`을 넘긴다. 같이 빈 DB에서 실패하는 `UserContextPlanQueryDbTest`(10-18 추가)를 `excludeDbTests`에 넣었다. ui는 lint 두 건과, 전체 병렬 실행에서만 1초 `findBy` 대기를 넘기던 `ProjectWorkspaceMaterialWeeks.test.jsx`(`setupTests.js` `asyncUtilTimeout` 5초).
- **추천·planning·orchestration 경로 유지 여부** — 서버는 컨트롤러까지 이어진다(`PlanningController.java:34`, `OrchestrationController.java:24`, `LearningRecommendationController.java:23`). 화면은 부르지 않는다(diary-ui `api.js:1264·1282·1301` 정의뿐, UI-CONTRACT.md 「쓰지 않는 객체」). 그래서 `study_recommendations`는 0행이다. 상태: **결정 필요(사람)**
- **실행 조각의 학습 항목 연결에 소유 확인 없음 (2026-11-11)** — `ExecutionItemService.linkTopic` → `updateTopicId`는 실행 조각의 `user_id`만 보고 `topic_id`가 이 사용자 것인지 보지 않는다. 부르는 곳은 AI 제안 적용(`AiProposalService.java` 「학습 항목도 같은 방식으로 잇는다」)이고 값은 모델 출력에서 올 수 있다. 같은 날 과목 쪽(`linkCourse`·`create`)은 `requireOwnedCourse`로 막았다(10-07 브랜치 `fix/execution-course-ownership` 합침). 과목과 같은 모양(없거나 남의 것이면 404)으로 막을지, 연결만 건너뛸지 정한다. 상태: **해결(2026-11-11, 연결만 건너뛰고 경고 로그 — 적용 전체는 실패시키지 않는다)**
- **`*.java`도 LF로 받을지** — 2026-09에 `PeriodPlanDraftGenerator.java`가 `
`으로 손상된 일이 있었다. 저장소 안은 전부 LF(`git ls-files --eol`)라 `.gitattributes`에 넣어도 커밋 diff는 없지만, 모든 로컬 체크아웃의 Java 줄바꿈이 바뀐다. 상태: **검토 전**
- **대조 스크립트와 스냅샷** — `docs/sql/2026-11-02-existing-tables-snapshot.sql`이 CREATE 집합에 들어가, ※ 표 8개는 코드가 더 이상 쓰지 않게 돼도 "DDL도 코드 참조도 없는 표" 검사에 걸리지 않는다. 다른 두 검사(CREATE ⊆ 문서, 코드 참조 ⊆ 문서)는 그대로다. 스냅샷을 CREATE 집계에서 빼면(`--exclude='*-snapshot.sql'`) 이전 의미로 돌아간다. 상태: **검토 전**

- **상태 전이 보호 없음 (2026-11-02 전수 확인)** — 근거·판정은 감사 표 `docs/handoff/state-transition-audit-2026-11-02.md`. 급한 순서:
  1. 옛 초안 조각 재생성(`PlanDraftService.regenerateItems` → `:494`): 잠금 없이 PROPOSED 확인 → 모델 호출 → 옛 초안을 조건 없이 DISMISSED. 그 사이 확정하면 APPLIED가 DISMISSED로 덮인다. 같은 파일 `persistSuperseding`(`:363-367`)처럼 `FOR UPDATE` 후 PROPOSED 확인으로 맞춘다. 상태: **해결(2026-11-02, 재생성도 `persistSuperseding`으로 저장)**
  2. 자료 분석 apply·dismiss(`CourseMaterialAnalysisMapper.xml:68`): 위 「조건 없는 상태 전이」 항목. 상태: **해결(2026-11-02, 행 잠금 + 조건부 갱신·0행 409)**
  3. ZIP 가져오기 상태(`ZipImportMapper.xml:48`): 스케줄러 `finishIfDone`이 취소한 가져오기를 완료로 뒤집을 수 있고, `confirm`·`retryEntry`·`cancel`·`expire`가 서로 덮는다. 상태: **해결(2026-11-02, `updateStatus`에 전이 조건 `from`)**. 남은 것: 만료 정리가 파일을 먼저 지운 뒤 상태를 바꾸므로, 조회와 삭제 사이에 확정하면 가져오기가 "원본 없음"으로 실패할 수 있다(상태는 IMPORTING 그대로).
  4. 학습 추천 초안 생성(`StudyRecommendationMapper.xml:49`, `PlanningAgentService.createDraft`): 두 번이면 제안이 둘. 화면 미사용이라 우선순위 낮음. 상태: **후속 작업**
  5. 학습 진행 수동 변경(`TopicService.updateProgressStatus`)의 이력 중복, 업로드 묶음 `touch`의 STAGED → UPLOADING 덮어쓰기: 영향 작음. 상태: **후속 작업**
  - 표시만: 토픽 변경안 생성(`TopicChangeProposalService.create`)은 상태 꼬임이지만 **기본 꺼짐**(`link-jobs.enabled=false`) — 켜기 전에 고친다. `markSentToPlanning`은 **도달 없음**.
  - 알려진 공백: INSERT 중복, 읽고-통째로-쓰기 패턴은 전수로 보지 않았다.

## 기억의 수명에서 남긴 것 (2026-12-07, 22번)

결정과 구현은 22번(`22-memory-lifespan.md`)과 99번 2026-12-07 절. 여기는 다시 꺼낼 때의 목록이다.

- **AI가 종합한 해석을 계획 기준으로 쓰기** — 경험·현재 이해·이번 결정의 세 층, 시작할 신호(같은 블록을 매번 미루는데 다음 계획이 같은 자리에 또 잡음), 지금 하지 않는 이유는 22번 §14.1. 상태: **보류(신호가 보이면)**
- **말과 실행이 어긋날 때** — 허락한 아침을 한 번도 안 씀, 같은 블록을 계속 미룸. 22번 §14.2. 상태: **보류(14.1과 함께)**
- **원문 구절 저장** — 저장 문장이 사용자 원문과 어긋나는 일(세기가 바뀜)이 다시 보이면. 22번 §14.3. 상태: **실패 사례가 생기면**
- **기억 화면 3단계** — 주제별 요약, 상담 카드의 "앞으로 기억해요"/"이번 계획에만" 분리, 쓰지 않는 승인 카드(contextChanges) 코드 정리. 22번 §14.4. 상태: **보류(시안 먼저)**
- **자료 원문 턴의 기억 문장** — 인용은 맞는데 문장이 원문의 영향을 받은 기억이 "사용자가 한 말"로 저장될 수 있다. 고르는 안 셋은 22번 §14.7. 상태: **결정 필요(사람)**
- **"복습은 안넣어도 돼" 기억의 문장** — 기간은 붙었지만 "시험이 끝난 과목" 조건이 문장에 없다. 기억 화면에서 고칠 수 있다. 22번 §14.5. 상태: **결정 필요(사람)**
- **시간 조건 해석기의 AI 항목** — "화·수·목에도 넣어줘"에서 `PlanBriefService.recordTimeCondition`이 원문을 TIME_BUDGET·THIS_DRAFT 항목으로 더 만들고 VERIFY_FAILED로 둔다. 22번 §14.6. 상태: **관찰(계획이 틀어지면 고침)**
- **프로젝트 작업 공간의 [지우기]** — 기억 화면은 [지우기](보관)·[다시 기억하지 않기]로 나눴지만, 과목 사실 패널(`StudyStatePanel`)의 [지우기]는 예전 그대로 다시 기억하지 않기다. 잘못 들은 진도를 지운 뒤 같은 말을 다시 해도 저장되지 않는 일이 생기면 나눈다. 22번 §7. 상태: **관찰**
