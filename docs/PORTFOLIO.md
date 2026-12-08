# 포트폴리오: 오늘조각 백엔드(diary-api)

제품 소개와 실행 방법은 [README](../README.md)에 있습니다. 이 문서는 이 저장소에서 무엇을 정했고 어떤 문제를 어떻게 풀었는지를 적습니다.

## 내 역할

개인 프로젝트입니다. 저는 무엇을 만들지와 어떤 방향으로 갈지를 정했고, 설계·구현·리뷰·검증은 AI를 써서 했습니다. 그래서 병합 커밋을 뺀 커밋 대부분에 Claude 공동 작성 표기가 있습니다(아래 「규모」). 아래 문제와 해결은 커밋 메시지·테스트·작업 기록에 남은 내용으로 적었고, 문제마다 확인할 수 있는 코드 경로와 커밋을 붙였습니다.

## 겪은 문제와 해결

### 1. 통합 테스트가 사용자 DB에 흔적을 남겼다 (2026-09-21)

- **상황**: `@SpringBootTest` 테스트가 사용자 DB(`memo`)에 직접 붙어 있었다. 테스트가 만든 합성 표본 8건이 `material_analysis_timings`에 남아 사용자의 예상 분석 시간 계산에 섞일 뻔했고, DB 테스트 9개는 실제 계정(user_id=1) 이름으로 행을 쓰고 지우고 있었다.
- **원인**: 테스트와 개발 서버가 같은 DB를 썼다. 테스트 프로세스의 백그라운드 작업자를 끄는 것만으로는 IDE에 떠 있는 개발 서버가 같은 행을 처리하는 것을 막지 못했다.
- **해결**: 테스트가 붙는 DB를 스키마만 복제한 `memo_test`로 갈랐다(`build.gradle`의 `spring.datasource.url`). 복제와 합성 사용자 생성은 `scripts/test-db/prepare-memo-test.sh`가 하고, 남아 있던 합성 행은 지웠다.
- **확인**: `src/test/.../support/TestDatabaseIsolationTest.java`가 매 실행마다 붙은 스키마가 `memo`가 아니고 표가 갖춰져 있는지 본다. 당시 전체 1,253건이 통과했고 실행 전후 `memo`의 관련 표 13개 행 수가 같았다.

커밋: [905ae72](https://github.com/qlqb/diary-api/commit/905ae72) · [e680334](https://github.com/qlqb/diary-api/commit/e680334) · [aace644](https://github.com/qlqb/diary-api/commit/aace644)

### 2. 늦게 끝난 요청이 상태를 덮어썼다 (2026-11-02)

- **상황**: 같은 요청이 두 번 오거나 두 요청이 겹치면 늦게 끝난 쪽이 상태를 덮었다. ZIP 가져오기는 사용자가 취소해도, 작업자가 남은 항목을 처리한 뒤 `CANCELLED`를 완료 상태로 바꿨다(겹치지 않아도 매번).
- **원인**: 서비스가 상태를 메모리에서 확인하고, UPDATE 문의 WHERE에는 현재 상태 조건이 없었다.
- **해결**: 상태 열을 바꾸는 매퍼 문장 24곳을 호출 경로별로 판정해 기록했고(`docs/handoff/state-transition-audit-2026-11-02.md`), 급한 세 곳(옛 초안 재생성, 자료 분석 적용·버리기, ZIP 가져오기)을 행 잠금(`FOR UPDATE`)과 상태 조건 UPDATE(`WHERE status IN (…)`)로 바꿔 바뀐 행이 0이면 409를 돌려주게 했다.
- **확인**: 전이 조건별 단위 테스트(`ZipImportTxServiceTest`, `MaterialAnalysisServiceTest`, `PlanDraftServiceTest`). 이 수정에는 동시 요청을 실제로 재현한 테스트가 없다. 같은 종류의 경합(정리안 적용·버리기)은 9월에 InnoDB 잠금 대기를 관찰해 재현하는 테스트로 확인했다(`ProjectTidyResolveRaceDbTest`).

커밋: [370c683](https://github.com/qlqb/diary-api/commit/370c683)(감사) · [e2e12a2](https://github.com/qlqb/diary-api/commit/e2e12a2) · [fd9cb15](https://github.com/qlqb/diary-api/commit/fd9cb15) · [15c1da9](https://github.com/qlqb/diary-api/commit/15c1da9) · [905ae72](https://github.com/qlqb/diary-api/commit/905ae72)(9월 재현 테스트)

### 3. AI 응답이 비었는데 성공으로 저장됐다 (2026-08-06~07, 09-05 재발)

- **상황**: 계획 초안 요청에서 OpenAI 호출은 성공했는데(출력 2,400토큰 = 설정 상한) 답이 비어 있었고, 서버는 이를 일반 대화로 바꿔 빈 메시지를 성공으로 저장했다.
- **원인**: reasoning 모델은 `max_completion_tokens` 안에서 내부 추론 토큰까지 쓴다. 추론이 상한을 다 쓰면 사용자에게 보일 글이 남지 않는다.
- **해결**: 응답이 계약(답·구조화 JSON·항목 1개 이상)을 어기거나 `finishReason=LENGTH`면 실패(503)로 처리하고, `reasoning-effort=low`와 상한 6,000을 넣었다. 9월에 항목 상한을 15→30개로 올리면서 토큰 상한(2,000)을 그대로 둬 계획 생성기에서 같은 원인으로 다시 실패했고, 상한을 8,000으로 올리고 JSON 파싱 전에 `finishReason`을 먼저 보게 했다(`AiChatResponseUtils.extractFinishReason`, `PeriodPlanDraftGenerator`).
- **확인**: `AiConversationServiceTest`에 빈 응답·JSON 파싱 실패·토큰 상한 종료와, 정상 종료인데 토큰 수가 상한과 우연히 같은 경우까지 10개, `PlanDraftServiceTest`에 출력이 상한에서 잘린 경우.

커밋: [1f8d248](https://github.com/qlqb/diary-api/commit/1f8d248) · [cb0b36a](https://github.com/qlqb/diary-api/commit/cb0b36a)

## AI 활용 방식

- 설계·구현·리뷰·검증에 모두 AI를 썼습니다. 제 몫은 무엇을 어떤 방향으로 할지 정하는 것이었습니다.
- 커밋: 병합을 뺀 커밋 329개 중 275개에 Claude 공동 작성 표기가 있습니다(첫 표기 2026-08-04). 이 중 13개 커밋 메시지에는 Codex로 받은 설계·계획·코드 리뷰를 반영했다고 적혀 있습니다.
- 정한 내용과 그 이유는 [99-changelog.md](product/99-changelog.md)와 [docs/product/](product/README.md) 설계 문서에 날짜별로 남아 있습니다.

## 규모

수치는 커밋 f15dc92(2026-12-08) 기준으로 직접 셌습니다. 줄 수는 빈 줄과 주석을 포함합니다(`git grep -c '' HEAD -- '<경로>'`의 합).

| 항목 | 수치 |
|---|---|
| 기간 | 2026-01-21 첫 커밋 ~ 2026-12-08 |
| 서버 코드 (`src/main/java`) | Java 776개 파일, 103,254줄 |
| 테스트 코드 (`src/test/java`) | Java 227개 파일, 56,507줄, `@Test`·`@ParameterizedTest` 2,049개 |
| SQL | MyBatis 매퍼 XML 62개(7,525줄), 마이그레이션 SQL 48개 |
| API | `@RestController` 45개, 메서드 매핑 209개 |
| DB | 표 79개(`memo_test` 스키마) |
| 커밋 | 351개(병합 제외 329개), 그중 Claude 공동 작성 표기 275개 |
| 화면(별도 저장소 [diary-ui](https://github.com/qlqb/diary-ui)) | `src`의 JS·JSX·CSS 60,235줄 |
