# Diary API Specification

Base URL: `http://localhost:8081` (`server.port=${SERVER_PORT:8081}`)

Content-Type: `application/json`

대부분의 API는 JWT 인증이 필요합니다. 회원가입과 로그인으로 받은 토큰을 다음 헤더에 넣어 호출합니다.

```http
Authorization: Bearer {token}
```

인증 없이 호출 가능한 API는 `/api/auth/signup`, `/api/auth/login`입니다.

이 문서는 손으로 쓰는 명세입니다. 앞부분은 Auth / Users / Diaries 전체를, 뒷부분은 기능별(자료·정리·계획·교재·학습 이벤트 등)로
날짜마다 추가·변경된 엔드포인트와 필드의 **의미**(오류 코드, 버전 충돌, 필드 뜻)를 적습니다. 모든 엔드포인트를 빠짐없이 싣지는 않습니다.
전체 엔드포인트 목록은 서버를 띄운 뒤 springdoc이 만드는 `/v3/api-docs.yaml`(또는 `/swagger-ui.html`)이 기준입니다.
`docs/openapi.yaml`은 그 출력을 저장한 스냅샷입니다(마지막 갱신 2026-10-25, 경로 163개). 엔드포인트를 바꾸면 서버를 띄우고 다시 받아 덮어씁니다:

```bash
curl -s http://localhost:8081/v3/api-docs.yaml -o docs/openapi.yaml
```

2026-08-23에 `/api/todos`와 `/api/schedule-blocks` 절을 삭제했습니다. 해당 기능은
`execution_items`로 이관 완료 후 제거되었습니다 —
`docs/sql/2026-08-23-remove-legacy-tables.sql` 참고.

## 공통 오류 응답

```json
{
  "code": "E400_001",
  "message": "입력값이 올바르지 않습니다",
  "errors": [],
  "timestamp": "2026-06-28T12:34:56"
}
```

주요 상태 코드는 `400 Bad Request`, `401 Unauthorized`, `403 Forbidden`, `404 Not Found`, `409 Conflict`, `500 Internal Server Error`입니다.

## Auth

### 회원가입

`POST /api/auth/signup`

Request:

```json
{
  "email": "test@example.com",
  "password": "password123",
  "nickname": "tester"
}
```

Response `201 Created`:

```json
{
  "token": "jwt-token",
  "user": {
    "userId": 1,
    "email": "test@example.com",
    "nickname": "tester",
    "role": "USER"
  }
}
```

### 로그인

`POST /api/auth/login`

Request:

```json
{
  "email": "test@example.com",
  "password": "password123"
}
```

Response `200 OK`: 회원가입 응답과 동일한 `AuthResponse`를 반환합니다.

## Users

### 현재 사용자 기본 정보

`GET /api/users/me`

Response `200 OK`:

```json
{
  "userId": 1,
  "email": "test@example.com",
  "nickname": "tester",
  "role": "USER"
}
```

### 현재 사용자 상세 정보

`GET /api/users/me/detail`

Response `200 OK`:

```json
{
  "userId": 1,
  "email": "test@example.com",
  "nickname": "tester",
  "role": "USER",
  "status": "ACTIVE",
  "createdAt": "2026-06-28T10:00:00",
  "updatedAt": "2026-06-28T10:00:00"
}
```

## Diaries

### 일기 목록

`GET /api/diaries?page=1&size=10&mood=HAPPY&favorite=true&keyword=검색어`

Query:

- `page`: 기본값 `1`
- `size`: 기본값 `10`
- `mood`: 선택
- `favorite`: 선택
- `keyword`: 선택

Response `200 OK`:

```json
{
  "content": [
    {
      "diaryId": 10,
      "userId": 1,
      "writtenDate": "2026-06-28",
      "title": "오늘",
      "content": "내용",
      "mood": "HAPPY",
      "visibility": "PRIVATE",
      "weather": "SUNNY",
      "isFavorite": false,
      "createdAt": "2026-06-28T10:00:00",
      "updatedAt": "2026-06-28T10:00:00"
    }
  ],
  "page": 1,
  "size": 10,
  "totalElements": 1,
  "totalPages": 1,
  "first": true,
  "last": true
}
```

### 일기 검색

`GET /api/diaries/search?keyword=검색어&page=1&size=10`

Response `200 OK`: 일기 목록과 같은 `PageResponse<DiaryResponse>`를 반환합니다.

### 일기 상세

`GET /api/diaries/{diaryId}`

Response `200 OK`: `DiaryResponse`를 반환합니다.

### 일기 작성

`POST /api/diaries`

Request:

```json
{
  "writtenDate": "2026-06-28",
  "title": "오늘",
  "content": "내용",
  "mood": "HAPPY",
  "visibility": "PRIVATE",
  "weather": "SUNNY"
}
```

Response `201 Created`: 생성된 `DiaryResponse`를 반환합니다.

### 일기 수정

`PUT /api/diaries/{diaryId}`

Request:

```json
{
  "writtenDate": "2026-06-28",
  "title": "수정된 제목",
  "content": "수정된 내용",
  "mood": "NEUTRAL",
  "visibility": "PRIVATE",
  "weather": "CLOUDY",
  "isFavorite": true
}
```

Response `200 OK`: 수정된 `DiaryResponse`를 반환합니다.

### 일기 삭제

`DELETE /api/diaries/{diaryId}`

Response `204 No Content`

### 즐겨찾기 토글

`PATCH /api/diaries/{diaryId}/favorite`

Response `200 OK`: 변경된 `DiaryResponse`를 반환합니다.

### 수정 이력 조회

`GET /api/diaries/{diaryId}/revisions`

Response `200 OK`:

```json
{
  "current": {
    "diaryId": 10,
    "userId": 1,
    "writtenDate": "2026-06-28",
    "title": "현재 제목",
    "content": "현재 내용",
    "mood": "HAPPY",
    "visibility": "PRIVATE",
    "weather": "SUNNY",
    "isFavorite": false,
    "createdAt": "2026-06-28T10:00:00",
    "updatedAt": "2026-06-28T11:00:00"
  },
  "revisions": [],
  "totalRevisions": 0
}
```

### 수정 이력 복원

`POST /api/diaries/{diaryId}/revisions/{revisionId}/restore`

Response `200 OK`: 복원된 `DiaryResponse`를 반환합니다.

### 일기 통계

- `GET /api/diaries/statistics/summary`
- `GET /api/diaries/statistics/mood`
- `GET /api/diaries/statistics/monthly?year=2026`
- `GET /api/diaries/statistics/streak`

Response examples:

```json
{
  "totalCount": 12,
  "thisMonthCount": 3,
  "favoriteCount": 2
}
```

```json
{
  "moodCounts": {
    "HAPPY": 5,
    "SAD": 2
  },
  "totalCount": 7
}
```

```json
{
  "year": 2026,
  "monthlyCounts": [0, 0, 0, 0, 0, 3, 0, 0, 0, 0, 0, 0],
  "totalCount": 3
}
```

```json
{
  "currentStreak": 4,
  "longestStreak": 12
}
```


## Materials (자료 형식·본문 재추출) — 2026-09-16

자료로 저장할 수 있는 형식은 PDF·PPTX·HWP(5.0)·HWPX·IPYNB(nbformat 4)다. 검증은 확장자 + 파일 앞머리 시그니처이고,
브라우저가 보낸 content type은 쓰지 않는다(형식마다 제각각이라 정상 파일이 막힌다). 저장되는 content type은 형식별 대표 값이다.
ZIP은 자료가 아니라 아래의 가져오기 경로로 간다.

| 메서드 | 경로 | 설명 |
|---|---|---|
| POST | `/api/materials/{id}/extraction/retry` | 저장된 원본으로 본문만 다시 읽는다. 응답은 자료 단건. 이미 읽은 자료면 409 `E409_023`. 분석 재시도(`/analysis-status/retry`)와 다른 일이다 |

자료 응답에 `extractionWarning`이 추가됐다 — 읽긴 했지만 상한에 걸려 일부를 못 읽은 경우의 안내이고, `extractionStatus`는
SUCCESS다. 실패(`FAILED`/`FAILED_NO_TEXT`)는 `extractionError`에 이유가 들어간다(암호·손상·미지원 판·시간 초과).

## Material ZIP Imports (압축 파일 가져오기) — 2026-09-16

압축 자체는 자료가 되지 않는다. 올리면 내부 목록이 오고, 사용자가 고른 파일만 각각 자료가 된다. 실제 생성은 서버가 뒤에서 하므로
화면을 닫아도 계속된다. 모든 경로가 소유권을 확인한다(남의 importId·entryId는 404).

| 메서드 | 경로 | 설명 |
|---|---|---|
| POST | `/api/materials/zip-imports` | multipart `file`(+ `courseId`, `materialType`). 201 + 가져오기 한 건. 자료는 아직 만들어지지 않는다 |
| GET | `/api/materials/zip-imports` | 최근 가져오기 10건(새로고침·재접속 복구용) |
| GET | `/api/materials/zip-imports/{id}` | 한 건의 상태와 항목별 결과 |
| POST | `/api/materials/zip-imports/{id}/confirm` | `{entryIds:[...]}`. 고른 항목을 대기열에 넣는다. 여러 번 눌러도 결과가 같다. 409 `E409_024`(상태), 400(선택 없음·상한 초과) |
| POST | `/api/materials/zip-imports/{id}/entries/{entryId}/retry` | 실패한 항목 하나만 다시. 409 `E409_025`(재시도 대상 아님), `E409_026`(보관 기한 지나 원본 없음) |
| DELETE | `/api/materials/zip-imports/{id}` | 아직 시작 안 한 것만 취소. 이미 만들어진 자료는 남는다 |

응답: `{importId, originalFilename, sizeBytes, courseId, materialType, status(PREPARING|READY|IMPORTING|COMPLETED|PARTIAL|FAILED|CANCELLED|EXPIRED),
entryCount, selectableCount, doneCount, failedCount, remainingCount, archiveAvailable, expiresAt, errorCode, message, createdAt,
entries[{entryId, entryPath, displayName, extension, sizeBytes, supported, skipReason, status(PENDING|QUEUED|IMPORTING|DONE|FAILED|UNSUPPORTED), materialId, errorMessage}]}`

## Material Analysis (자동 분석 상태) — 2026-09-13

업로드된 자료는 서버가 뒤에서 자동으로 읽는다. 여기는 그 상태 조회와 제어다. 설계는 `docs/product/15-material-auto-analysis.md`.

| 메서드 | 경로 | 설명 |
|---|---|---|
| GET | `/api/materials/analysis/overview` | `{paused, serviceAvailable, queued, running, partial, done, failed, unavailable, materials[]}` |
| POST | `/api/materials/analysis/pause` · `/resume` | 내 자동 분석 일시중지/재개(QUEUED↔PAUSED). 응답은 overview |
| GET | `/api/materials/{id}/analysis-status` | `{materialId, state(NONE|QUEUED|RUNNING|PARTIAL|DONE|FAILED|UNAVAILABLE|PAUSED|NO_TEXT), totalChunks, completedChunks, errorCode, message, sectionCount, assignmentCandidateCount, pageCount, linkStates[{courseId,state,proposalId}]}` |
| POST | `/api/materials/{id}/analysis-status/retry` | 다시 시도(작업을 앞으로 당긴다) |
| GET | `/api/materials/{id}/sections` | 분석된 구간(`unitType`에 `NOTEBOOK_CELL` 추가 — 위치는 "셀 8~12") `[{sectionId, locator, unitStart, unitEnd, unitType, printedPageStart, printedPageEnd, label, title, roles[], roleLabels[], taskText, excerpt, assignmentCue, assignmentQuote, dates[]}]` |
| GET | `/api/material-sections/{sectionId}` | 구간 단건 |

## Topic Change Proposals (자료 정리 변경안) — **2026-09-21 이후 이력 전용**

> 자료 하나마다 만들던 변경안이다. **더 이상 새로 만들지 않는다** — 프로젝트에 연결된 자료를
> 함께 보고 하나로 만드는 [Project Tidy](#project-tidy-프로젝트-단위-자료-정리--2026-09-21)로 옮겼다.
> 아래 경로는 남아 있지만 열린(PROPOSED) 행이 없으므로 목록은 비어 있고, 지난 행은
> `SUPERSEDED`(원래 상태는 `superseded_from`)로 이력에 남는다.
> 되살리려면 `material.analysis.link-jobs.enabled=true`.

| 메서드 | 경로 | 설명 |
|---|---|---|
| GET | `/api/courses/{courseId}/topic-change-proposals?includeResolved=false` | 열린 변경안. `{proposalId, materialId, materialFilename, status, baseTreeVersion, currentTreeVersion, stale, summary{link,add,rename,move,merge,split,structural}, ops[], topicTitles{}, sections[]}` |
| GET | `/api/topic-change-proposals/{id}` | 단건 |
| POST | `/api/topic-change-proposals/{id}/apply` | `{selectedOpIndexes?: number[], titleOverrides?: {index: title}}`. 한 트랜잭션, 전부 아니면 전무. 409 `E409_017`(구조가 바뀜) · `E409_018`(이미 처리됨) · 400 `E400_030`(적용 불가) |
| POST | `/api/topic-change-proposals/{id}/dismiss` | 제외 |

ops: `LINK(topicId, sectionIds, role)` · `ADD(tempId, parentTopicId|parentTempId, title, sourceType, locator, sectionIds, children)` ·
`RENAME(topicId, title)` · `MOVE(topicId, parentTopicId|null)` · `MERGE(survivingTopicId, absorbedTopicIds)` · `SPLIT(topicId, children)`.

`GET /api/courses/{courseId}/topics` 응답의 각 항목에 `linkedMaterials[{linkId, materialId, filename, materialDeleted, sectionId,
sectionTitle, locator, role, roleLabel, taskText}]`와 `reviewNote`가 추가됐다.

## Project Tidy (프로젝트 단위 자료 정리) — 2026-09-21

프로젝트에 연결된 **분석 완료 자료 전부**를 함께 보고 학습 구조 정리안 하나를 만든다. 자료별
변경안을 대신한다 — 같은 개념을 여러 자료가 다른 이름으로 다룰 때 자료별로는 각자 옳은 제안이
나오고 적용하면 중복만 남기 때문이다. 설계는 `docs/product/15-material-auto-analysis.md §9`.

**정리는 사용자가 누를 때만 시작된다.** 자료 분석이 끝나도 정리안이 생기지 않는다.

| 메서드 | 경로 | 설명 |
|---|---|---|
| GET | `/api/courses/{courseId}/tidy` | 지금 상태. 정리안이 없어도 이 모양으로 온다 |
| POST | `/api/courses/{courseId}/tidy?refresh=false` | [이 프로젝트 자료 정리]. 작업을 만들고 바로 돌아온다(생성은 비동기). **요청 시점의 입력을 스냅샷으로 고정한다**(아래). `refresh=true`면 새 자료까지 넣어 다시 만든다 — 성공할 때까지 기존 안과 편집은 그대로. 409 `E409_033`(쓸 수 있는 자료 없음) |
| POST | `/api/courses/{courseId}/tidy/retry` | *(2026-09-21 검토 후속)* 실패한 정리를 **요청 때의 입력 그대로** 다시 한다(실패한 작업의 스냅샷을 복사한 새 작업). 그 사이 끝난 자료는 섞지 않는다 — 그건 `refresh=true`. 실패한 작업이 없거나 `needsNewRequest` 실패면 409 `E409_035` |
| PUT | `/api/project-tidy/{proposalId}/edits` | 검토 중 고친 것 저장(자동 저장). `{editRevision, edits{changeId:{excluded,title}}, resolveCarried?{changeId: KEEP\|DROP}, revision?}`. **트리는 바뀌지 않는다.** `needsConfirm`·`carriedFrom`은 서버가 정한 값이라 요청으로 풀리지 않는다 — 풀려면 `resolveCarried`와 지금 정리안 `revision`을 함께 보낸다(판이 다르면 확인을 받지 않는다). `DROP`은 그 편집을 없앤다(새 제안 그대로). 409 `E409_029`(다른 곳에서 먼저 고침), `E409_028`(이미 끝난 정리안) |
| POST | `/api/project-tidy/{proposalId}/apply` | `{revision, editRevision, baseTreeVersion, selectedChangeIds[], titleOverrides{}}`. 한 트랜잭션, 전부 아니면 전무. 확인하지 않은 승계 편집이 하나라도 있으면 409 `E409_034`(어떤 항목인지 `details`에 이름으로) |
| POST | `/api/courses/{courseId}/tidy/dismiss` | [버리기]. 도는 작업도 무효화한다 — 되살아나지 않는다. **적용과 같은 전이 규칙**(행 잠금 + 상태 조건)이라 그 사이 적용이 끝났으면 덮지 않고 `alreadyResolved: true`로 돌려준다 |
| GET | `/api/courses/{courseId}/tidy/history` | 지난 정리안(적용·폐기·대체) |

`GET /api/courses/{id}/tidy` 응답:

```
{ courseId, proposalId, status(PROPOSED|APPLIED|DISMISSED|SUPERSEDED|EMPTY), revision,
  baseTreeVersion, currentTreeVersion, treeChanged,
  alreadyResolved,   // 폐기 응답에서만. 그 사이 이미 처리돼 있었다
  job{jobId, status(QUEUED|RUNNING|DONE|FAILED|UNAVAILABLE|CANCELLED), errorCode, message, retryable,
      needsNewRequest},  // STALE_INPUT·SNAPSHOT_INVALID·SNAPSHOT_OUTDATED — 같은 입력으로는 또 멈춘다
  summary{headline, link, add, rename, move, merge, split, total, structural,
          reviewedMaterialCount, excludedMaterialCount},
  groups[{key, kind(EXISTING|NEW), topicId, title, parentTitle, changeIds[]}],
  changes[{changeId, op, label, text, reason, titleEditable, title, structural,
           dependsOn[], caution, sections[{sectionId, materialId, materialFilename, locator,
           title, roles[], taskText, excerpt,
           availability(OK|OUTDATED|MATERIAL_DELETED|MISSING), page}]}],
  dependsOn{changeId: [changeId]},
  edits{changeId:{excluded, title, needsConfirm, carriedFrom{changeId, text, reason}}}, editRevision,
  scope{treeVersion, topicCount, treeLinesShown, reviewed[{materialId, filename, fileHash,
        analysisVersion, sectionCount, reviewedCount, listedCount}], excluded[{materialId, filename, reason,
        reasonLabel}], truncated, sectionsTotal, sectionsReviewed, sectionsListed, modelCalls},
  newMaterialCount, readyMaterialCount, analyzingMaterialCount, firstTime, legacyProposalCount }
```

- **변경은 영향을 받는 항목으로 묶인다**(`groups`). 파일별 카드가 아니다.
- `changeId`는 "무엇을 어떻게 바꾸는가"에서 나온 안정적인 이름이다. 제목을 고쳐도, 정리안이 새 판으로
  바뀌어도 같은 뜻이면 같다 — 사용자 편집을 새 판으로 옮길 수 있는 이유다. 배열 순번을 쓰지 않는다.
- `dependsOn`은 함께 골라야 하는 변경이다(새 항목 아래 새 항목). 빠뜨리면 적용이 409 `E409_030`이고
  무엇을 함께 골라야 하는지 `details`에 이름으로 온다.
- **목록으로 본 것과 자세히 읽은 것을 따로 센다**(2026-09-21 검토 후속). 모든 구간이 먼저 목록 수준
  (`sectionsListed`)으로 판단 호출에 실리고, 그중 모델이 고른 구간만 발췌까지 상세(`sectionsReviewed`)로 실린다.
  `modelCalls` = 고르기 호출 + 판단 호출 1(기본 최대 4). 자세히 읽은 것이 일부여도 전부 목록으로 봤으면
  부분 정리가 아니다.
- `scope.truncated`면 **목록 수준에서도 보지 못한 것**이 있는 부분 정리다(고르기 호출 한도 초과 → 그 자료는
  `excluded`에 `OVER_BUDGET`). 화면이 그 말을 해야 한다. `sectionsListed`가 0이면 목록/상세를 나눠 세기
  전(2026-09-21 판)의 정리안이다.
- `edits[].needsConfirm`: 판이 바뀌며 옮겨 온 편집 중 같은 변경이라고 단정할 수 없는 것. `carriedFrom`에
  예전 제안과 무엇이 달라졌는지(`reason`: "제안한 이름·근거 구간이(가) 달라졌어요" 등)가 있다.
  `changeId`가 같아도 내용(이름·근거·위치·분할 구성·합칠 대상)이 다르면 확인 필요로 옮긴다. 후보가 여럿이면
  옮기지 않는다.
- `sections[].availability`: `OK`면 지금 파일의 구간이고 PDF 쪽 단위면 `page`가 있다(원본을 그 쪽에서 연다).
  `OUTDATED`는 발췌가 예전 파일·예전 분석의 것 — 원본을 열면 지금 파일이 열리고 `page`는 없다.
  `MATERIAL_DELETED`·`MISSING`은 열 수 없다. 원본은 `GET /api/materials/{materialId}/file`(인증 필요).
- **입력 스냅샷**(요청 시점, `project_tidy_jobs.input_snapshot_json` v2): 트리 판, 대상 자료마다 파일 해시·분석
  판·근거 구간 id, 요청 때 제외와 사유. 실행할 때 지금 상태가 이것과 다르면 **모델을 부르지 않고** 작업을
  `FAILED`·`errorCode=STALE_INPUT`으로 끝내고 무엇이 바뀌었는지 `message`에 이름으로 적는다. 스냅샷을 읽지
  못하면 `SNAPSHOT_INVALID`, 판이 없는 옛 기록이면 `SNAPSHOT_OUTDATED`. 셋 다 `needsNewRequest=true`.
- `newMaterialCount > 0`이면 정리안을 만든 뒤 분석이 끝난 자료가 있다. **섞지 않는다** — 사용자가
  [새 자료 반영해 다시 정리]를 누를 때만 새 판을 만든다.
- 적용 오류: 409 `E409_017`(트리가 바뀜) · `E409_028`(이미 처리됨) · `E409_029`(판 불일치) ·
  `E409_030`(딸린 변경 누락) · `E409_031`(근거 자료가 바뀜 — 삭제·연결 해제·파일 해시·**분석 판**·인용 구간) ·
  `E409_034`(확인하지 않은 승계 편집). 404 `E404_032`.
- **상태 전이는 한 규칙**: 적용·폐기·교체 모두 정리안 행을 `FOR UPDATE`로 잡고 `status='PROPOSED'` 조건이 붙은
  UPDATE만 쓴다. 끝난 상태(APPLIED·DISMISSED·SUPERSEDED)를 다른 끝난 상태로 덮지 않는다. 잠금 순서는
  정리안 → 작업 → 자료.
- 구체적인 사유는 응답 `details`에 문장으로 온다("「교재.pdf」이(가) 이 프로젝트에서 연결이 끊겼어요").

## Material Analysis Batches (업로드·분석 묶음) — 2026-09-21

자료 여러 개를 올릴 때 **시작 전에 예상 시간**을 보고, 시작 뒤 진행률을 본다. 진행 상태의 원본은
서버다 — 탭을 옮기거나 새로고침해도 복원된다.

| 메서드 | 경로 | 설명 |
|---|---|---|
| POST | `/api/materials/analysis/estimate` | `{files:[{filename,sizeBytes}]}` → 예상만(저장 없음) |
| POST | `/api/materials/analysis/batches` | `{courseId?, files:[{filename,sizeBytes}]}` → 묶음 + 자리 목록. **여기서 구성원이 고정된다** |
| GET | `/api/materials/analysis/batches/{id}` | 진행 상태 |
| GET | `/api/materials/analysis/batches/open?courseId=&cursor=&limit=` | *(2026-09-21 검토 후속)* 아직 도는 묶음 한 쪽. `{batches[], nextCursor, totalOpen}`. **`nextCursor`가 null이 될 때까지 넘겨야 전부다.** `limit` 기본 20, 최대 50 |
| GET | `/api/materials/analysis/batches?courseId=` | **옛 경로 — 최대 5개에서 잘린다.** 옛 화면 호환용. 새 화면은 쓰지 않는다 |

업로드는 기존 경로에 `batchItemId`만 더 실어 보낸다:
`POST /api/materials?batchItemId=` · `POST /api/courses/{id}/materials?materialType=..&batchItemId=`.

묶음 응답:

```
{ batchId, courseId, zipImportId, sourceArchiveName, status(STAGED|UPLOADING|ANALYZING|FINISHED|ABANDONED), itemCount,
  processedPercent, doneCount, runningCount, waitingCount, failedCount, skippedCount,
  currentStage, remainingMinSeconds, remainingMaxSeconds, estimateBasis, uploadTimeExcluded,
  waitingReason(DAILY_LIMIT|PAUSED|SERVICE_UNAVAILABLE), resumesAt,
  finishedAt,
  items[{itemId, filename, sourcePath, sizeBytes, extension, materialId, uploadState, stage, stageLabel,
         totalChunks, completedChunks, estMinSeconds, estMaxSeconds, message, settled, retryable}] }
```

- **`processedPercent`는 처리 진행률이지 성공률이 아니다.** 실패·본문 없음으로 끝난 자리도 더 할 일이
  없으므로 센다. 100%는 "처리 종료"이고, 성공/실패/제외는 따로 센다.
- 산식: 자리 하나가 1, 분석 중인 자리는 청크 진행분만큼(최대 0.95). **분모는 묶음을 만들 때 고정된
  자리 수**라 분석 중에 다른 파일을 올려도 움직이지 않는다(그때는 새 묶음이 생긴다).
- 예상 시간은 보장이 아니라 범위다. `estimateBasis`가 `DEFAULT`·`PARTIAL_HISTORY`면 표본이 적다는
  뜻이고 화면이 "초기 추정"이라고 말한다. **업로드 전송 시간은 포함하지 않는다**(`uploadTimeExcluded`).
- 산식과 한계는 `AnalysisEstimator` 클래스 주석에 그대로 적혀 있다.
- **목록에 없다는 것은 끝났다는 증거가 아니다.** 화면은 열린 목록에서 빠진 묶음을 `GET /batches/{id}`로 하나씩
  물어 그 답을 쓴다.
- **상태는 양쪽으로 움직인다**(2026-09-21 검토 후속). 끝난 묶음의 실패 자료를 다시 돌리면(`POST /api/materials/{id}/analysis-status/retry`,
  본문 재추출 성공) 그 자료가 든 묶음이 `ANALYZING`으로 돌아가고 `finishedAt`이 비워진다. 다시 끝나면 새 종료 시각을 받는다.
- 올릴 때 본문을 못 읽은 자리(`NO_TEXT`)는 자료의 지금 상태를 따른다 — 재추출에 성공하면 더 이상 제외가 아니다.
- 파일을 고른 탭이 떠나 30분이 지나도 올라오지 않은 자리는 `ABANDONED`("다시 골라 올려야 해요")로 거둔다.
  서버가 이미 받은 자료의 분석은 이어진다. 압축 자리는 이 규칙을 받지 않는다(가져오기 작업자가 끝낸다).
- **압축 가져오기**: `POST /api/materials/zip-imports/{id}/confirm` 순간 확정한 항목으로 묶음이 열린다(`zipImportId`).
  탐색 중(`PREPARING`)에는 묶음이 없다. 자리는 압축 항목 id로 이어지고 `sourcePath`에 압축 안 경로가 있다 —
  이름이 같은 파일("과제1/run.sh", "과제2/run.sh")을 구분한다. 같은 압축에서 나중에 더 확정하면 새 묶음이다.
  항목 다시 가져오기는 자리를 `STAGED`로 되돌리고 묶음을 다시 연다. 가져오기 취소는 남은 자리를 `ABANDONED`로.

## Material Weeks (자료 주차 추천·확인) — 2026-09-22

설계 15번 §14, DB 05번 §21. **추천은 저장하지 않고 요청마다 계산한다. 확정은 아래 PUT·POST로 사용자가 한 것만 저장된다.**
재분석·자동 분석·정리는 확정 자리를 바꾸지 않는다.

| 메서드 | 경로 | 설명 |
|---|---|---|
| GET | `/api/courses/{courseId}/material-weeks` | 확인 화면. 속성 제목을 아직 안 읽은 옛 PDF·PPTX는 이때 한 번 읽어 채운다 |
| PUT | `/api/courses/{courseId}/material-weeks/{materialId}` | 자료 하나의 자리를 통째로 정한다 → 확인 화면 |
| POST | `/api/courses/{courseId}/material-weeks/apply-suggestions` | 화면에 보인 추천 일괄 적용 → `{applied, skipped[{materialId, reason}], review}` |

GET 응답 `{courseId, courseTitle, weekCount, needsReview, items[]}`
- `weekCount`: 기본 15. 확정·추천에 더 뒤 주차가 있으면 거기까지(최대 30).
- `needsReview`: 아직 어디에도 놓이지 않은 자료 수. 분석이 도는 중(QUEUED·RUNNING)인 자료는 세지 않는다.
- `items[]`: `{materialId, filename, materialType, analysisState, assignment, suggestion, suggestionDiffers}`
  - `assignment`: `{placement: WEEK|COURSE_WIDE|UNASSIGNED, weeks[], source: SUGGESTION|USER}` 또는 null.
    SUGGESTION = 추천을 사용자가 적용함(화면 "확인됨"), USER = 직접 지정. UNASSIGNED = 사용자가 "주차 없음"으로 확인함.
  - `suggestion`: `{placement: WEEK|COURSE_WIDE|null, week, confidence: HIGH|MEDIUM|LOW|CONFLICT, bulkApplicable, options[{placement, week}], evidence[{kind, detail}]}` 또는 null.
    CONFLICT면 `placement=null`이고 `options`에서 고른다. `bulkApplicable` = HIGH·MEDIUM.
    `evidence.kind`: FILENAME_WEEK · DOCUMENT_TITLE_WEEK · CONTENT_WEEK(강함) / FILENAME_NUMBER · FIRST_WEEK_NAME · NEXT_LECTURE · PRACTICE_OF(약함) / COURSE_PLAN(전체 참고).
    `detail`은 신호 그 자체를 적은 짧은 문장이다(모델의 자유 서술이 아니다).
  - `suggestionDiffers`: 확정 자리가 있는데 HIGH·MEDIUM·CONFLICT 추천이 다른 곳을 가리킨다. 알리기만 한다.

PUT 요청 `{placement, weeks[], source}`
- WEEK는 `weeks` 하나 이상(1~30, 여러 주차 가능). COURSE_WIDE·UNASSIGNED는 `weeks`를 비운다. 어기면 400 `E400_035`.
- `source=SUGGESTION`은 "화면에 보인 추천을 그대로 확인했다"는 뜻이다. 지금 추천(충돌이면 후보 중 하나)과 다르면 409 `E409_036`.
  `source=USER`(기본)는 대조하지 않는다.
- 이 프로젝트에 연결되지 않았거나 지워진 자료면 404 `E404_017`. 남의 프로젝트면 404 `E404_011`.

POST 요청 `{items:[{materialId, placement, week}]}` — 화면에 보인 추천 그대로. 서버는 적용을 시작하기 전에 계산한 추천과
대조해, 지금도 같고 `bulkApplicable`이고 아직 확인 전인 것만 적용한다. 건너뛴 이유: `ALREADY_PLACED`(이미 확인함),
`CHANGED`(그 사이 추천이 바뀜), `NOT_BULK`(충돌·약한 추천·추천 없음), `NOT_FOUND`(연결 없음).

## Learning Flow (계획 이해·학습 실행·교재·학습 구조 조정) — 2026-09-29

설계 16번, DB 05번 §22. 아래 조회는 모델을 부르지 않는다. 모델을 부르는 것은 표시한 POST뿐이다.

### 계획·실행

| 메서드 | 경로 | 설명 |
|---|---|---|
| (응답 추가) | `POST /api/plans/draft` 등 초안 응답 | 항목에 `startSource{materialId, sectionId, filename, contentType, sectionTitle, locator, task, page, state}` — 인용 첫 구간을 지금 자료와 대조. state AVAILABLE/CHANGED/DELETED, page는 PDF이고 AVAILABLE일 때만. 새로고침한 초안의 `goalSummary`를 전략 목표로 채운다 |
| (응답 추가) | `GET /api/plans/{planVersionId}` | `strategy`(확정 당시 판단) |
| GET | `/api/execution-items/{id}/workspace` | `{item, doneCriteria, courseTitle, topicTitle, proposalItemId, leftoverOfId, changedSinceDraft, startSource, guidanceState(CURRENT/STALE/NOT_YET/NO_SOURCE/NO_ORIGIN), guidance, startHelp, records[]}`. 부분 수행으로 남은 조각은 원래 조각의 제안 항목·기록을 잇는다 |
| POST | `/api/execution-items/{id}/start-help` | **모델 1회.** `{kind: WHERE_TO_START/TOO_BIG/OTHER, text?}` → `{helpId, requestKind, requestText, firstAction, starter{title, minutes, steps[]}\|null, where, scopeChangeRequested, grounded, stale, createdAt}`. 범위·시간 불변 |
| GET / POST | `/api/plans/drafts/items/{proposalItemId}/start-help` | 초안 항목의 시작 도움(없으면 204) / 만들기(**모델 1회**) |
| PUT | `/api/plans/items/{executionItemId}/memo`, `/api/plans/drafts/items/{proposalItemId}/memo` | `{userText}` → PlanItemDetailResponse. 안내 단계가 없어도 된다 |
| (요청 추가) | `POST /api/execution-items/{id}/complete`, `/partial` | `supportLevel?: SOLO/GUIDED`, `stuckStep?: string(300)`. 모르는 값은 버린다 |
| PATCH | `/api/execution-items/records/{recordId}` | `{supportLevel, stuckStep, blockerKind, note}` 전체 교체. 결과·분량은 그대로 → ExecutionRecordResponse |
| (응답 추가) | `GET /api/execution-items/records` | `supportLevel`, `stuckStep` |

`PlanItemDetailResponse.available`은 이제 "단계가 있다"이다(메모만 있는 행은 false, `userText`는 채워짐).

### 교재

| 메서드 | 경로 | 설명 |
|---|---|---|
| GET | `/api/courses/{courseId}/textbook` | `{courseId, current{title, author, publisher, isbn, edition, source, materialId}, candidates[{materialId, filename, materialType, fields[{field, value, unit, quote, current, same}]}], toc{status FOUND/NOT_FOUND, materialId, filename, entryCount, fromUnit, toUnit, entries[{level, number, title, page, unit}]}, state NONE/TITLE_ONLY/TOC_FOUND, nextAction, topicCount, pending}`. 연결 자료 중 아직 안 읽은 파일을 이때 읽는다(규칙 추출) |
| POST | `/api/courses/{courseId}/textbook/apply` | `{materialId, values{field: 후보값}, expected{field: 화면이 본 지금 값}}` → 교재 확인 응답. 지금 값이 다르면 409 `E409_037`, 후보가 바뀌었으면 409 `E409_038`, 연결 없음 404 `E404_017` |
| (요청 추가) | `PATCH /api/courses/{courseId}` | `textbookEdition`. 교재 칸이 바뀌었을 때만 출처를 USER로 적는다 |
| (응답 추가) | `GET /api/courses/{courseId}` | `textbookEdition`, `textbookInfoSource`, `textbookInfoMaterialId` |

### 학습 구조 조정

| 메서드 | 경로 | 설명 |
|---|---|---|
| POST | `/api/courses/{courseId}/structure/manual` | `{ops[], note?}` 직접 조작 → `{tidy, summary, question, dropped[], added}`. 검증은 엄격(하나라도 나쁘면 400 `E400_…` TOPIC_CHANGE_INVALID) |
| POST | `/api/courses/{courseId}/structure/requests` | **모델 1회.** `{text, focusTopicIds?}` → 같은 모양. 모호하면 `added=0`·`question`. 근거 없는 분할·병합, 연결 안 된 자료는 `dropped` |
| GET | `/api/courses/{courseId}/corrections` | `{courseId, classProgress[{topicId, title, classSeq, weekNo}], exclusions[{exclusionId, topicId, title, label}]}` |
| DELETE | `/api/courses/{courseId}/scope-exclusions/{exclusionId}` | 범위 제외 풀기(즉시) → corrections |
| (요청 추가) | `POST /api/courses/{courseId}/tidy` | 본문(선택) `{instruction, focusTopicIds}` — 지시가 있으면 refresh로 취급한다 |

두 POST 모두 열린 정리안에 더하거나(판 +1) 새 정리안(origin USER/REQUEST)을 만든다. 열린 안의 기준 트리 판이 지금과 다르면
409 `E409_039`. 동시에 다른 탭이 판을 올렸으면 409 `E409_029`.

**작업(ops) 추가** — `TopicChangeOp`에 `afterTopicId`·`week`·`materialId`·`label`·`by`:
- `CLASS {topicId, week?(1~30), afterTopicId?(0=가장 먼저)}` — 실제 수업. 트리 불변
- `MATERIAL_WEEK {materialId, week}` — 자료 주차 확인과 같은 저장(USER)
- `SCOPE_EXCLUDE {topicId, label?}` — 시험·계획 범위 제외
- `MOVE`의 `afterTopicId`(없으면 맨 뒤 — 예전 동작, 0이면 맨 앞, 있으면 그 형제 뒤). `LINK`의 `topicId`가 없고 `tempId`가
  있으면 같은 정리안의 새 항목에 연결(그 ADD에 딸린다). `ADD.materialId` — 구간 없이 만드는 항목의 출처 자료
- 실행 순서: 이름 → 이동 → 추가 → 분할 → 연결 → 병합 → 실제 수업 → 자료 주차 → 범위 제외

**정리안 응답 추가** — `origin`, `userRequest`, `tree[{topicId, parentTopicId, title, orderIndex}]`, 변경마다 `by`
(null/USER/REQUEST/TOC)·`treeOp`·`payload`(작업 원본)·`impact[{topicId, title, openItems, doneItems, contexts, progress}]`.
적용 결과(applied_result_json)에 `corrections{class, materialWeek, scope}`.

**학습 지도 응답 추가** — 토픽마다 `classWeek`·`classSeq`·`scopeLabel`·`mergedDoneItems`. `weeks[]`에 실제 수업 정정으로만 생긴
주차(`basis: "CONFIRMED_CLASS"`)가 더해진다.

**계획 후보** — 범위 제외 항목(하위 포함)이 빠지고 `materialSelection.excludedTopics[].reason = "SCOPE:이름"`(이름 없으면 `SCOPE`).

## Assignments (과제)

| 메서드 | 경로 | 설명 |
|---|---|---|
| GET | `/api/courses/{courseId}/assignments` | 프로젝트의 과제 전부(후보·확정·완료). `{assignmentId, courseId, materialId, materialFilename, materialDeleted, sectionId, sectionLocator, topicId, title, sourceQuote, confirmStatus(CANDIDATE|CONFIRMED|NOT_ASSIGNMENT|LATER|DUPLICATE), dueKind(UNKNOWN|NONE|DATE|DATETIME), dueDate, dueAt, dueSource(SOURCE|ESTIMATED|USER), dueQuote, dueEstimates[], completedAt, completed, overdue, titleEdited, dueEdited, duplicateOfAssignmentId, duplicateOfTitle, version}` |
| GET | `/api/assignments` | 확정·미완료 과제 전부(마감 순). 오늘 화면용 |
| POST | `/api/assignments` | 직접 추가 `{courseId?, title, dueKind?, dueDate?, dueAt?}` |
| PATCH | `/api/assignments/{id}/answer` | `{answer, duplicateOfAssignmentId?, version}` |
| PATCH | `/api/assignments/{id}/due` | `{dueKind, dueDate?, dueAt?, version}`. 「이 날짜 맞아요」도 이 요청이다 |
| PATCH | `/api/assignments/{id}/title` | `{title, version}` |
| PATCH | `/api/assignments/{id}/completed` | `{completed, version}` |

모든 변경은 `version` 대조. 어긋나면 409 `E409_004`. 마감 입력 오류는 400 `E400_031`.

## Plan Item Detail (「자세히」)

| 메서드 | 경로 | 설명 |
|---|---|---|
| GET | `/api/plans/drafts/items/{proposalItemId}/detail` | 있으면 그대로. 없으면 `available=false, canGenerate` |
| POST | `/api/plans/drafts/items/{proposalItemId}/detail` | 지금 근거판이 없을 때만 만든다(모델 1회). 이전 판이 오래됐으면(stale) 새 판을 만들고 `userText`를 옮긴다. 같은 판이 있으면 그대로 돌려준다. 항목·시간·마감은 그대로 |
| GET / POST | `/api/plans/items/{executionItemId}/detail` | 확정된 조각(만든 제안 항목 기준) |
| PATCH | `/api/plans/item-details/{detailId}` | `{userText}` |

응답 `{detailId, proposalItemId, evidenceVersion, steps[{text, refIds, sectionIds}], userText, stale, available, canGenerate,
sections[{sectionId, materialId, title, locator}]}`. 인용한 구간이 없으면 400 `E400_032`.

`POST /api/plans/draft`에 `excludeTopicIds`(이번 요청에서만 제외)가 추가됐고, 응답에 `pendingMaterials[{materialId, filename,
state, courseId}]`가 추가됐다.

## Plan Draft — AI 자료 선택과 같은 조건으로 다시 만들기 (2026-09-15)

설계는 `docs/product/15-material-auto-analysis.md` §7. 기본 AI 경로(`plan.draft.generator=AI`)에서 초안 1회는 모델 2~3회다
(선택 1, 후보가 커 접혔으면 펼친 묶음 선택 1, 계획 1).

| 메서드 | 경로 | 설명 |
|---|---|---|
| POST | `/api/plans/draft` | 요청에 `requestedMaterialIds?: number[]`, `requestedSectionIds?: number[]`(이번 요청의 지정 자료 — 영구 연결 아님)가 추가됐다 |
| POST | `/api/plans/proposals/{proposalId}/redraft` | `{excludeTopicIds?: number[], requestedMaterialIds?: number[]}`. 초안을 만든 요청(기간·강도·제목·지시·범위·지정 자료·대화)을 그대로 쓰고, 보낸 필드만 바꾼다(null이면 저장된 값 유지, 빈 배열이면 비움). 새 초안을 저장(상담 초안이면 같은 대화)하고 옛 초안을 DISMISSED로 바꾼다. 응답은 `PlanDraftResponse` |
| POST | `/api/plans/proposals/{proposalId}/redraft` | (2026-11-29) 본문에 `intensity?: LIGHT\|NORMAL\|HIGH\|FOCUSED`. 주면 그 강도로 다시 짜고 새 초안의 요청 맥락에 남긴다(이후 다시 만들기도 이어 씀). null이면 저장된 강도 유지 |
| POST | `/api/plans/proposals/{proposalId}/reinstate` | (2026-11-29) 「이전 초안으로」. 본문 `{replacingProposalId: number}`. 다시 만들기가 대체한 초안(`proposalId`, DISMISSED·미만료)을 PROPOSED로 되살리고, 그것을 대체한 초안(`replacingProposalId`, PROPOSED이고 `plan_request_json.previousProposalId`가 `proposalId`)을 DISMISSED로 바꾼다. 한 트랜잭션·두 행 잠금. 조건이 안 맞으면 409 `E409_055`, 남의 초안·없는 초안은 404. 응답은 `GET /proposals/{id}/draft`와 같은 `PlanDraftResponse` |

응답 `PlanDraftResponse`에 추가된 필드:

```text
materialSelection: {
  status: SELECTED | EMPTY | NO_CANDIDATES, mode: NONE | FULL | FOLDED_GROUPS | FOLDED_COURSES,
  selectionCalls: 1..2, expanded, candidateTotal, candidateShown,
  sections[{sectionId, materialId, courseId, topicId, title, locator, filename, reason,
            outcome: FULL|PARTIAL|EXCERPT_ONLY|DROPPED_DELETED|DROPPED_CHANGED|DROPPED_SCOPE|NOT_RETRIEVED_BUDGET,
            retrievedRange, retrievedChars, refId}],
  topics[{topicId, courseId, title, reason}],
  unreviewed[{courseTitle, title, topics, sections, summarized}],   // 이번에 하나씩 보지 못한 범위
  insufficientEvidence, note, unknownIds, overLimit,
  requestedMaterials[{materialId, filename, courseId, source: EXPLICIT|INSTRUCTION}],
  ambiguities[{mention, candidates[{materialId, filename, courseId, source}]}],
  excludedTopics[{topicId, title, reason}],
  selectionInputTokens: number[], planInputTokens, perSectionChars
}
requestContext: { source: PLAN_SCREEN | CONVERSATION, courseIds, excludedTopics[{topicId, title}],
                  requestedMaterials[…], redraftable }
```

근거 스냅샷(`GET /api/plans/drafts/{id}/provenance`): 원문을 실은 구간은 `MATERIAL_SECTION`의 providedValue에 `retrievedRange`·
`retrievedChars`·`retrieval`·`selectionReason`이 붙고 `parentSourceId`는 학습 항목이다. 서버 계산에 `MATERIAL_SELECTION`이 추가됐다.

오류:

| 코드 | 상태 | 뜻 |
|---|---|---|
| `E400_033` | 400 | 지정 자료가 없거나 다른 사용자·요청 범위 밖 |
| `E400_034` | 400 | 판단 사실만으로 입력 상한을 넘음 — 기간·프로젝트 범위를 좁혀 달라 |
| `E409_019` | 409 | 요청이 저장되지 않은 옛 초안이라 같은 조건으로 다시 만들 수 없음 |
| `E409_020` | 409 | 이미 확정했거나 다른 초안으로 바뀐 초안 |
| `E503_003` | 503 | 자료 선택 호출 실패·시간 초과(기존 초안 유지, 서버 순위로 대체하지 않음) |
| `E503_004` | 503 | 자료 선택 응답을 읽지 못함(구조 없음, 보여 주지 않은 id뿐) |
| `E503_005` | 503 | 계획 호출은 성공했지만 쓸 항목이 없음(빈 초안 저장 없음) |

## Plan Draft — 상담·계획·실행 연결 (2026-09-17)

설계는 `docs/product/11-period-plan.md` §5-1-3, `13-plan-judgment.md` §10.6·§11, DB는 `05-database.md` §10.8. 초안 1회는 모델 최대
4회(선택 ≤2 · 판단 1 · 추가 읽기 뒤 판단 1, 복구 1회 포함 전체 4)이고 상한은 설정(`plan.draft.max-*`)이다.

| 메서드 | 경로 | 설명 |
|---|---|---|
| POST | `/api/plans/draft` | 요청에 `requestKey?: string`. 같은 키의 PROPOSED 초안이 있으면 모델 호출 없이 그것을 돌려준다. 같은 키가 진행 중이면 409 `E409_021` |
| POST | `/api/plans/proposals/{proposalId}/redraft` | 요청에 `requestKey?`. 이전 초안의 근거 스냅샷과 지금 값을 비교해 같으면 자료 선택을 생략(`generation.selectionReused`)하고, 다르면 `previousDraft.changes`에 달라진 점을 적는다 |
| GET | `/api/plans/draft/progress?requestKey=` | `{known, stage, label, proposalId?, errorCode?}`. stage: COLLECTING / SELECTING / RETRIEVING / PLANNING / READING_MORE / SAVING / DONE / FAILED. 모르는 키는 `{known:false}` |
| GET | `/api/plans/proposals/{proposalId}/draft` | 저장된 초안을 `PlanDraftResponse`로 다시 읽는다(새로고침·탭 이동 복구, 모델 호출 없음) |
| POST | `/api/ai/conversations/{id}/messages` | SSE에 `period_plan.progress {stage, label}`가 추가됐다(CREATE_PERIOD_PLAN 턴). `message.completed`의 `periodPlanDraft`는 아래 응답과 같다 |

`PlanDraftResponse`에 추가된 필드:

```text
strategy: {                      // 새 초안에서 null이 아니다
  goal, reach, strategySummary, keptDecisions[], courses[{courseId, rank, focus, reason}],
  topics[{topicId, topicTitle, treatment, reason}], deferred[{title, reason, topicId}], assumptions[],
  openQuestions[] (최대 1), unreadNotes[], changes[{what, why}],
  existingDecisions[{executionItemId, title, action KEEP|REDUCE|MOVE|DROP, reason, expectedMinutes?, toDate?}]
}
proposal.items[]: + deadlineSource: CLASS | ASSIGNMENT | AI_PROPOSED | null, doneCriteria, actionType, topicId,
                  조정 항목은 operation REDUCE|MOVE|DROP + targetExecutionItemId + beforeTitle/beforeExpectedMinutes/beforeScheduledDate
generation: { normalCalls, recoveryCalls, maxNormalCalls, maxTotalCalls, retrievalRounds, maxRetrievalRounds,
              inputTokens, outputTokens, elapsedMs, selectionReused, calls[] }
previousDraft: { proposalId, changes[] } | null
briefId, briefVersion            // 그때 읽은 상담 합의
```

근거 스냅샷(`GET /api/plans/drafts/{id}/provenance`)의 sourceType에 `CONVERSATION_MESSAGE`·`PLAN_BRIEF`·`EXECUTION_HISTORY`·
`NEXT_CLASS`, 서버 계산에 `GENERATION_CALLS`가 추가됐다.

계획 회고(`GET /api/plans/{planVersionId}/review`): `measuredMinutes`(실측 합) · `estimatedMinutes`(시간 미기록 완료 항목의 예정 합) ·
`unmeasuredDoneCount`, 항목마다 `actualMinutesSource: MEASURED | ESTIMATED | NONE`. `completedMinutes`는 둘의 합이다.

오류:

| 코드 | 상태 | 뜻 |
|---|---|---|
| `E409_021` | 409 | 같은 요청 키의 초안 생성이 진행 중 — 진행 상태를 조회해 기다린다 |
| `E503_003` | 503 | 계획 호출이 실패했거나, 읽을 수 없는 응답이 복구 호출(1회) 뒤에도 이어짐. 이전 초안 유지 |

## Plan Draft — 후속 수정 (2026-09-18)

설계는 `docs/product/11-period-plan.md` §5-1-4, `13-plan-judgment.md` §11.1, DB는 `05-database.md` §10.8.1.

| 메서드 | 경로 | 설명 |
|---|---|---|
| POST | `/api/plans/proposals/{proposalId}/confirm` | 초안에 기존 항목 결정(REDUCE/MOVE/DROP, 전략의 KEEP)이 있으면 같은 `planKey`의 다음 `version`을 만든다. 기존 항목의 생성 출처는 그대로, 새 항목만 새 판. 조정 전용 초안도 확정된다. 응답 `PlanResponse.planKey`/`version`. (2026-12-06) 요청의 `addedItems`(직접 만들기 요청 모양: title·scheduledDate·scheduledStartAt·scheduledEndAt·expectedMinutes)는 사용자가 초안에 직접 더한 항목 — 같은 트랜잭션에서 MANUAL 항목으로 만들어 같은 판에 넣는다(겹침 검사 없음, AI 항목을 전부 빼면 여전히 400) |
| PUT | `/api/plans/proposals/{proposalId}/review-state` | 검토 상태 저장 `{version, title?, excludedProposalItemIds[], editedItems[], answers{}}`. 응답은 저장된 상태(version+1). 열린 초안만, version이 낡았으면 409 `E409_022`. 실행 데이터는 바뀌지 않는다 |
| GET | `/api/plans/proposals/{proposalId}/draft` | 옛 id가 대체됐으면(다시 만들기·「이미 알아요」) 지금 열린 최신 초안을 돌려준다. `reviewState`를 함께 준다 |
| POST | `/api/plans/drafts/{proposalId}/items:regenerate` | 요청이 저장된 초안(`requestContext.redraftable`)이면 같은 조건으로 다시 만들기로 간다(응답에 `previousDraft`) |
| POST | `/api/plans/{planVersionId}/place` | 날짜가 정해진(DATE_ONLY) 항목도 그 날 안에서 시각을 정한다. `unplaced[]`에 `scheduledDate`·`reason`("9/18에 남는 시간이 없어요") |
| GET | `/api/plans?date=` | 같은 `planKey`의 판이 여럿이면 최신 판만 |

`PlanDraftResponse.reviewState`: 위 저장 상태. `previousDraft.changes`의 일정 변경 문구는 "일정(수업·약속·시각이 정해진 항목)이
달라져 남는 시간이 바뀌었다" / "날짜가 …에서 …로 바뀌어 오늘 이후의 일정·마감을 다시 확인했다"다.

상담 SSE의 `planBrief` ops에 `periodStart`/`periodEnd`(PERIOD 합의의 실제 날짜)와 kind `FREQUENCY`가 더해졌다.

| 코드 | 상태 | 뜻 |
|---|---|---|
| `E409_022` | 409 | 검토 상태가 다른 곳에서 먼저 저장됨 — 최신 상태를 다시 읽는다 |

## 프로젝트 상담·계획·실행 통합 (2026-09-19)

설계는 11번 §5-1-5, 13번 §12, 15번 §4-3·§7.2·§7.3, DB는 05번 §18. 모든 추가 필드는 예전 초안·예전 대화에서 null/빈 목록이다.

### 계획 초안 `PlanDraftResponse` 추가 필드

| 필드 | 뜻 |
|---|---|
| `proposedMinutes` | 빼지 않은 항목의 예상 시간 합. 첫 화면의 분량 |
| `availabilityBasis` | `ALL_ASSUMED` / `PARTLY_ASSUMED` / `CONFIRMED` / `NONE` |
| `strategy.projects[]` | `{courseId, courseTitle, disposition, reason, decidedBy(MODEL|SERVER), materialState, candidates, shown(null=선택 재사용), selected, delivered, itemCount, itemMinutes, sectionIds[], nextAction}` — 대상 프로젝트가 모두 정확히 한 번 |
| `proposal.items[].selectionReason` / `.origin` | 선정 이유(모델의 한 문장) / `SOURCE_TASK`·`AI_PRACTICE`·`USER_REQUEST`·null. 근거 기록에서 서버가 읽어 붙인다 |
| `freshness` | `{state: CURRENT|STALE, reasons[]}` — 재조회(`GET /plans/proposals/{id}/draft`)에서 계산 |
| `carriedEdits[]`, `editConflicts[]` | 다시 만들기 응답에만. `{title, fields[]}`, `{title, field, yours, suggested}` |
| `generation.maxInputTokens`·`maxElapsedMs`·`refusals[]` | 한 회차 예산과, 선택적 호출을 하지 않은 이유 |

`disposition`: `INCLUDED` / `EXCLUDED_BY_CHOICE` / `UNDECIDED` / `NOT_REVIEWED`.
`materialState`: `NO_MATERIAL` / `ANALYSIS_PENDING` / `NO_RELEVANT_CONTENT` / `NOT_LISTED` / `OUTLINE_ONLY` / `RETRIEVAL_FAILED` / `TEXT_DELIVERED`.
`nextAction`: `ANSWER_QUESTION` / `UPLOAD_MATERIAL` / `WAIT_ANALYSIS` / `RETRY_ANALYSIS` / `NARROW_SCOPE` / `REVIEW_LATER` / null.

### `GET /api/plans/drafts/{proposalId}/trace?includeText=false`

이 초안을 만든 회차에 모델 호출마다 실제로 보낸 것(개발 검증용, 소유자만).

```json
{ "recorded": true, "generationId": "gen-…",
  "calls": [ { "callKind": "SELECTION|SELECTION_EXPAND|PLAN|PLAN_MORE_EVIDENCE|PLAN_RECOVERY", "callOrder": 1,
               "apiCommit": "5acf4ab…", "modelName": "…", "estimatedTokens": 3333, "promptSha256": "…",
               "shown": { "sectionIds": [], "topicIds": [], "deliveredSectionIds": [],
                          "perCourse": [ { "courseId": 1, "courseTitle": "…", "candidates": 21, "shown": 21, "selected": 3, "delivered": 3 } ] },
               "textPurged": false, "createdAt": "…", "systemPrompt": null, "userPrompt": null } ] }
```

기록이 없으면(이전 초안·보존 기간 경과) `recorded=false`다 — 오류가 아니다. 전문은 `includeText=true`일 때만, 자료를 지웠으면 없다.

### 상담 턴 `POST /api/ai/conversations/{id}/messages`

- 요청: `requestedAction`에 `PLAN_NOW` 추가. `answer: {questionId, choiceIds[], skipped}` — `message`가 비면 서버가 **저장된 질문의
  선택지 라벨**로 사용자 발화를 만든다(그 질문의 선택지가 아니면 400). `skipped=true`면 "이 질문은 건너뛸게요."
- 요청 `focusExecutionItemId`(선택): 같이 공부 중인 실행 항목 id. AUTO 턴에서 서버가 그 항목의 할 일·완료 기준·시작 자료 위치를 컨텍스트에 싣는다. 내 항목이 아니거나, 지웠거나, 프로젝트 대화인데 그 프로젝트 항목이 아니면 오류 없이 무시한다. 응답은 달라지지 않는다.
- 요청 `selectedExecutionItemIds`(선택, 배열)·`replanUntilDate`(선택, `YYYY-MM-DD`): 일정 탭의 일정표에서 사용자가 고른 실행 항목 id들과, 그것을 다시 배치할 기간의 끝(포함). AUTO 턴에서 서버가 그 항목들을 [일정표에서 고른 일정] 블록(항목 줄 + 기간 끝)으로 컨텍스트에 싣는다 — 도구 단계는 그 항목들만 그 기간 안에 다시 놓고 고르지 않은 일정은 건드리지 않는다. 내 항목이 아니거나 지운 것은 오류 없이 빠지고(빠진 개수만 블록에 적힌다), 한 번에 60개까지 싣는다. 응답은 달라지지 않는다.
- 변경 묶음(`change_bundle.ready` 이벤트, `GET /api/ai/conversations/{id}/change-bundles`, `GET /api/ai/change-bundles/{id}`와 그 아래 `PUT …/selection`·`POST …/apply`·`…/refresh`·`…/dismiss`의 응답)의 항목에 `move`(2026-12-05, 옮기기 `EXECUTION_MOVE`일 때만): `{executionItemId, title, courseId?, from:{date, startTime?, endTime?, minutes?}, to:{date, startTime?, endTime?, minutes?}}`. 날짜는 `YYYY-MM-DD`, 시각은 `HH:mm`(자정에 끝나면 `00:00`), 시각 미정이면 시각이 빠진다. `from`은 검토 당시의 자리라 적용한 뒤에도 그대로다. 화면이 날짜별로 묶고 일정표에 겹쳐 그리는 데 쓴다 — 다른 변경에는 없고 `summary`만 있다.
- 도구 단계의 한 턴 상한(2026-12-05 상향): 모델 호출 30회·도구 호출 200회·240초(`ai.consult.tools.*`), 턴 전체 모델 호출 36회·360초(`ai.consultation.turn-timeout-seconds`). 평소 요청은 닿지 않고, 같은 호출을 되풀이하는 이상 동작만 끊는다. 닿으면 그때까지의 결과로 답하고 답에 확인하지 못한 것을 나눠 말한다.
- 응답(`message.completed` payload, 그리고 `GET …/messages`의 ASSISTANT 메시지): `consult`
  ```json
  { "question": { "id": "q-<assistantMessageId>", "text": "…", "why": null,
                  "topic": "SUPPORT_LEVEL|BLOCKER|TIME|SCOPE|DEPTH|SUBMISSION|OTHER",
                  "choices": [ { "id": "c1", "label": "…" } ], "multiSelect": false },
    "understanding": [ { "id": "91", "source": "MEMORY|BRIEF", "text": "…",
                         "evidenceType": "STATED|SELF_REPORT|OBSERVED|INFERRED", "scopeLabel": "파이썬 기초 · 9/19", "isNew": true } ],
    "direction": { "before": "…", "after": "…", "reason": "…", "affectsDraft": true },
    "activity": { "kind": "SELF_CHECK", "courseId": 1, "title": "…", "items": [ { "key": "a1", "label": "…", "topicId": null, "sectionId": null } ] } }
  ```
- 기간 계획 OFFER는 강도 없이도 나온다(`intensity`=NORMAL 가정, 답변 끝에 가정이라고 말한다). 강도 되묻기 고정 문구는 더 나오지 않는다.

#### 자료 근거 (2026-10-03, 추가형 — 예전 클라이언트는 새 칸을 무시하면 된다)

- 요청 `answer.lookup`(선택, 기본 false): "내 자료에서 찾아봐". 서버가 자료 확인을 넓히고 발화를 "이 질문에 필요한 내용은 내
  자료에서 찾아서 확인해 줘."로 남긴다. `answer`에 선택지가 있으면 `message`가 있어도 **저장된 질문의 선택지**로 발화를 다시 만든다.
- 선택지 `choices[].kind`: 없음(=답) / `INPUT`(입력 안내 — 이 선택지 id로 보내면 400 `E400_001`) / `LOOKUP`(자료 찾기).
- SSE `evidence.reading {label}`: 첫 응답이 자료를 더 읽기로 해서 서버가 읽는 중이다. 화면은 그때까지 흘러온 글을 지우고
  label을 보여 준다. 최종 답은 이어지는 `message.delta`다. 한 턴의 모델 호출은 최대 2회(추가 읽기 1회).
- `consult.evidence`(자료를 확인한 턴만, `GET …/messages`에도 같은 값):
  ```json
  { "summary": "자료 4개 중 읽을 수 있는 3개를 검색 · 원문 4곳 확인 · 답변에 3곳 사용 · 확인하지 못한 범위 2건",
    "sources": [ { "ref": "E1", "kind": "MATERIAL_TEXT|MATERIAL_SECTION|APP_FACT", "title": "자료구조_강의계획서.pdf",
                   "courseTitle": "자료구조", "origin": null, "materialId": 11, "locator": "p.4", "page": 4,
                   "readState": "FULL|PARTIAL|EXCERPT_ONLY|METADATA", "used": true, "round": 1 } ],
    "gaps": [ { "label": "대학영어 · 영어_계획서_스캔.pdf",
                "reason": "NOT_FOUND|NO_TEXT|EXTRACTION_FAILED|EXTRACTING|NOT_READ_LIMIT|CHANGED|NO_MATERIAL|UNKNOWN_REF|LOOKUP_FAILED",
                "detail": "…" } ],
    "rounds": 1 }
  ```
  `page`는 PDF 쪽으로 열 수 있을 때만 있다(한글 문서의 "구간 N"·슬라이드는 locator만). `used`는 모델이 밝힌 번호 중 그 턴에
  실제로 실은 것만. 재생(같은 idempotencyKey)도 `consult`를 그대로 돌려준다.

### `POST /api/ai/proposals/{proposalId}/dismiss`

이 제안을 버린다 → 204. 상태를 `DISMISSED`로만 바꾸고 내용은 지우지 않는다(다음 상담의 근거다).
이미 버렸으면 그대로 204(멱등), 이미 적용했으면 409 `E409_005`, 남의 것·없는 것이면 404 `E404_009`.

화면의 [초안 버리기]는 이 호출 없이 끝내지 않는다 — 열린 초안이 있는지는 서버가 들고 있어서, 화면에서만 지우면
대화를 다시 읽을 때(탭 이동·새로고침) 되살아난다. 되살리기는 `PROPOSED`만 되살린다.

### AI가 이해한 내 상황 `/api/contexts`

| 메서드 | 경로 | 설명 |
|---|---|---|
| GET | `/api/contexts` | `[{contextId, content, status, sourceType, evidenceType, courseId, courseTitle, topicId, scopeStart, scopeEnd, selfLevel, sourceMessageId, confirmedAt, updatedAt}]` |
| PATCH | `/api/contexts/{id}` `{content}` | 고치기. 옛 행 SUPERSEDED, 새 행 STATED/USER_EDITED |
| POST | `/api/contexts/{id}/confirm` | AI 추정을 확인(STATED로) |
| DELETE | `/api/contexts/{id}` | 철회(WITHDRAWN). 같은 내용은 다시 저장되지 않는다. 2026-12-07부터 화면 이름은 "다시 기억하지 않기" — "지우기"는 `POST /archive`(아래 Memory Lifespan) |

변경 셋의 응답은 `{context, staleDraftIds[]}`. 이미 고쳤거나 지운 것이면 409 `E409_027`, 없으면 404 `E404_030`.

### 학습 지도·점검

- `GET /api/courses/{courseId}/learning-map` → `{courseId, title, treeVersion, state{materials, analysisPending, analysisFailed, linkWaiting, openProposals, topics, hasRecords}, topics[], proposed[], unlinked[], weeks[], weekReview}` (15번 §7.3).
  **2026-09-22부터 `weeks`는 사용자가 확인한 자료 ↔ 주차 관계로만 만든다**(15번 §14). 각 주차 `{label, basis:"CONFIRMED_MATERIAL", confirmed:true, weekNo, materialIds[], materials[{materialId, filename}], sectionIds[], topicIds[]}`.
  구간 제목·분석 메타의 "N주차"로 역추론하지 않고, 확인 전 추천도 싣지 않는다. `weekReview{needsReview, placed, courseWide[{materialId, filename}]}`.
- `POST /api/courses/{courseId}/self-checks` `{items:[{key,label,topicId,sectionId,level(KNOW|UNSURE|NEW),note}]}` → 204. 자기평가로만 저장.

### 자료 분석·실행 기록

- `GET /api/materials/analysis/overview`: `limit{contentUsed, contentLimit, linkUsed, linkLimit, reached, resumesAt}`, 자료마다 `waitingReason`·`linkState`.
- 업로드·ZIP 허용 확장자에 `sh`(text/plain으로 저장, 실행하지 않음). 파일 응답에 `X-Content-Type-Options: nosniff`.
- `POST /api/execution-items/{id}/complete|partial`: 선택 필드 `blockerKind`(`TIME|CONCEPT|ENERGY|OTHER`, 모르는 값은 버린다).
  `GET /api/execution-items/records`의 각 행에 `blockerKind`.

## Textbook Web Lookup — 교재 목차 자동 검색 (2026-10-04)

설계 17번, DB 05번 §23. 모든 추가 필드는 예전 응답에서 null/빈 목록이다.

### `GET /api/courses/{courseId}/textbook`

외부 호출을 하지 않는다. 지금 근거에 맞는 조회가 없으면 등록만 한다(서버 worker가 찾는다). 화면은 찾는 중이면 다시 부른다.

| 필드 | 뜻 |
|---|---|
| `current` | 지금 쓰는 교재 `{title, author, publisher, isbn, edition, source USER|MATERIAL|WEB, materialId, version, web{revisionId, site, url, fetchedAt, isbn13, publishedDate}}` |
| `syllabusClues[]` | 강의계획서 등에 적힌 교재(후보) `{materialId, filename, role MAIN|SUPPLEMENT|REFERENCE|UNKNOWN, title, author, publisher, isbn, edition, unit, quote, source RULE|MODEL, sameAsCurrent}` |
| `lookup` | 웹 조회 `{lookupId, status, clueOrigin, query(보낸 단서), searchedWith, editions[], candidates[], failures[], clueOptions[], note, errorCode, createdAt, finishedAt, autoTidy, chosenRevisionId, reused}` — 단서가 없거나 꺼졌으면 null |
| `toc` | 확보한 목차 + `kind MATERIAL|WEB`, `label`, `coverage`, `sourceUrl`, `fetchedAt`, `unread`(웹 목차 원문에서 목차 항목으로 읽지 못한 줄 수, 2026-10-06). `entries[].level`은 깊이(자르지 않음), 웹 목차의 `unit`은 원문 줄 번호(목차 항목 열쇠) |
| `unlinkedTocs[]` | 교재가 정해져 있는데 어느 책인지 적히지 않아 저절로 쓰지 않은 업로드 목차 `{materialId, filename, entryCount}` |
| `webLookupEnabled` | 교재 단서를 외부로 보내 찾는가 |

### 바꾸는 요청(모두 교재 판 대조 — 다르면 409 E409_040)

| 요청 | 본문 | 뜻 |
|---|---|---|
| `POST …/textbook/apply` | `{materialId, values, expected, expectedVersion?}` | 자료 판권면 후보의 고른 칸(기존) |
| `POST …/textbook/clue/apply` | `{materialId, title, expectedVersion}` | 강의계획서 단서 하나를 지금 교재로. 판 필수(400 E400_036) |
| `POST …/textbook/web/choose` | `{lookupId, revisionId, expectedVersion}` | 웹에서 찾은 판을 지금 교재(WEB)로. 그 사용자·과목의 지금 근거 조회이고 허용 후보일 때만(409 E409_042) |
| `POST …/textbook/web/retry` | — | 지금 근거로 다시 찾기(재사용·캐시 건너뜀) |
| `POST …/textbook/web/link` | `{url}` | 사용자가 준 상세 페이지 링크로 찾기. 받을 수 없는 주소 400 E400_037, 검색 꺼짐 409 E409_043 |
| `PUT …/textbook/web/enabled` | `{enabled}` | 외부 조회 켜기·끄기(끄면 열린 조회를 닫는다) |
| `POST …/textbook/toc-link` | `{materialId, expectedVersion}` | 식별 없는 업로드 목차를 지금 교재의 목차로. 판 필수 |
| `PATCH /api/courses/{id}` | 교재 칸 + `expectedTextbookVersion` | **보내지 않은 칸은 그대로, null·빈 값은 지움**. 교재 칸이 바뀌면 판 필수(400 E400_036) |

### 정리(`GET /api/courses/{id}/tidy`) 추가 필드

| 필드 | 뜻 |
|---|---|
| `tocLabel` | 이 안이 쓴 교재 목차의 출처 한 줄 |
| `tocStale` | 이 안을 만든 뒤 교재·목차 근거가 바뀌었다 — 목차에서 온 변경은 적용되지 않는다(E409_041) |
| `newTocAvailable` | 이 안이 쓰지 않은 새 목차가 있다 — [새 목차로 다시 정리] |
| `recordsTextbook` | 목차에서 온 변경을 적용하면 비어 있던 교재 칸에 기록될 책 |

### 그 밖

- `POST /api/plans/draft`에 `purpose`(REVIEW·PREVIEW·EXAM·SELF_STUDY, 선택). 다시 만들기에 보존된다.
- `GET /api/courses/{id}/learning-map`에 `textbook`(지금 교재 한 줄), `topics[].tocOrigin`(WEB·MATERIAL), `topics[].priorTextbook`.
- `CourseResponse.textbookVersion`.
- 정리 요청은 분석된 자료 구간이 없어도 교재 목차가 있으면 받는다(E409_033 완화).

## Study Memory — 학습 기억·목차 기반 목표 (2026-10-05)

설계 18번, 마이그레이션 `docs/sql/2026-10-05-study-memory.sql`.

### `GET /api/courses/{courseId}/study-state`

프로젝트 사실 카드. 상담·계획이 받는 "확인된 상태"와 같은 조회다(읽기 전용, 남의 과목은 404 `E404_011`).

```json
{
  "courseId": 940,
  "textbook": "「NEW English Conversation Arts 1」 · 형설출판사 — 사용자가 정함",
  "facts": [{"contextId": 12, "kind": "DIFFICULTY", "label": null, "text": "have to 의문문이 헷갈린다",
             "topicId": 503, "topicTitle": "Unit 3 …", "topicTocSeq": 3, "evidenceType": "STATED",
             "sourceType": "CONSULT_AUTO", "sourceLabel": "사용자가 말함", "help": null, "saidAt": "2026-10-05T20:01:00"}],
  "classProgress": [{"topicId": 501, "topicTitle": "Unit 1 …", "classSeq": 1, "weekNo": 2}],
  "exclusions": [{"topicId": 512, "topicTitle": "Unit 12 …", "label": "중간고사"}],
  "topics": [{"topicId": 501, "title": "Unit 1 …", "sourceTocSeq": 1}]
}
```

`kind`: PROGRESS / EXAM_SCOPE / DIFFICULTY / RESOLVED / GOAL / PREFERENCE / CONSTRAINT / OTHER. 종류 없는 예전 기억은 여기 없다
(`/api/contexts`에는 있다). 해결은 최근 30일만. `sourceLabel`은 서버 문구 그대로 보인다.

### `/api/contexts` 변경

- 목록 항목에 `factKind`, `factLabel`, `helpLevel`, `saidAt`, `topicTitle`(조회한 곳에서 채움 — 전역 목록은 비어 있을 수 있다).
- `PATCH /api/contexts/{id}` `{content, kind?, topicId?, help?, label?}` — 생략 칸은 그대로, `topicId: 0`은 단원 연결 끊기, 그 과목의
  단원이 아니면 400 `E400_001`. 고친 진도·시험 범위는 같은 과목의 다른 현재 값을 대체한다.
- `POST /api/contexts/{id}/confirm` — 확인한 진도·시험 범위가 현재 값이 된다.

### 상담 턴

- 모델 출력 `consult.memory[]`에 `kind`, `topicId`, `label`(시험 이름), `help`(SOLO·GUIDED), `resolves`(막힘 번호). 검증은 설계 18번 §2.
- 완료 이벤트의 `consult.understanding[]`에 `kind`, `topicTitle`.
- 자료 원문을 실은 턴은 모델 기억을 버리고 사용자 발화만으로 다시 뽑는다(사용 기록 기능 `MEMORY_EXTRACT`, 상담 한도 미포함,
  `ai.memory.daily-extract-limit` 기본 40, `ai.memory.extract-model` 기본 대화 모델, `ai.memory.extract-timeout-seconds` 15).

### 계획 초안

- 항목 응답 `learningGoal`(60자), `learningGoalBasis`(TOC_AI·MATERIAL_AI·USER — 서버 판정). `evidence_json`의 `goal`·`goalBasis`.
- `origin` AI_PRACTICE는 "자료 원문 또는 목차 제목을 바탕으로 만든 연습"이다. 목차 항목만 인용한 연습·회수는 비어 있어도 AI_PRACTICE.
- `plan_request_json.projectStates` — 생성 때 과목별 상태 지문. 지금과 다르면 `freshness`가 STALE("이 초안을 만든 뒤 프로젝트에서
  기억하는 진도·막힌 곳이 바뀌었어요.").
- `GET /api/courses/{id}/topics` 등 학습 항목 응답에 `sourceTocSeq`.

## Consult Photo — 상담 교재 사진 (2026-10-05)

설계 19번. 원본 사진은 30일 뒤 지워지고 읽은 글·단원 연결은 남는다.

### `POST /api/ai/conversations/{id}/photos` (multipart `image`, `uploadKey`)

한 장씩. 과목 대화만(아니면 400 `E400_038`), JPG·PNG·WebP 8MB(앞머리 바이트 확인, 아니면 400 `E400_039`), `uploadKey`는 8~64자
`[A-Za-z0-9_-]`. 하루 30장(`ai.consult-photo.daily-limit`) 넘으면 429 `E429_003`. 같은 키가 처리 중이면 409 `E409_044`, 대화가 보관됐거나
과목이 바뀌었으면 409 `E409_045`. 응답:

```json
{ "photoId": 91, "uploadKey": "k…", "status": "READ", "title": "교재 사진 p.24 · Unit 3 …", "printedPage": 24,
  "headings": ["Unit 3 …"], "text": "읽은 글(손글씨는 [손글씨 — 누가 썼는지 확인되지 않음] 아래)",
  "topic": {"topicId": 503, "title": "Unit 3 …", "sourceTocSeq": 3}, "link": "GUESSED",
  "topics": [{"topicId": 501, "title": "Unit 1 …", "sourceTocSeq": 1}],
  "originalAvailable": true, "originalExpiresAt": "2026-11-04T10:00:00", "createdAt": "…" }
```

`status`: READ / UNREADABLE(글자 없음·교재 아님 — 저장 안 함) / FAILED(읽기 실패 — 저장 안 함). `link`: GUESSED(서버 추정) / CONFIRMED /
NONE(화면이 단원을 묻는다). `topics`는 바꾸기 선택지.

- `GET …/photos?uploadKey=` — 같은 키의 결과(처리 중이면 409, 10분 넘게 처리 중이면 FAILED).
- `GET …/photos` — 이 대화에 올린 사진들.
- `PUT /api/materials/{id}/photo-topic` `{topicId}` — 같은 단원이면 확인, 다른 단원이면 변경, null이면 해제. 그 과목 단원이 아니면 400
  `E400_041`, 상담 사진이 아니면 400 `E400_042`. 그 사진 문맥으로 단원을 채운 기억도 같이 바뀐다.
- `DELETE /api/materials/{id}/original` — 원본만 지운다(읽은 글·연결 유지).
- `GET /api/materials/{id}/file` — 상담 사진은 만료·삭제 뒤 410 `E410_001`. 재추출은 409 `E409_046`.
- 자료함 목록 항목에 `origin`, `originalAvailable`, `originalExpiresAt`.

### 상담 턴

- `POST /api/ai/conversations/{id}/messages` 본문에 `photoIds`(이 대화에 올린 살아 있는 사진, 최대 4). 자유 입력 AUTO 턴만, 메시지가
  비면 400 `E400_040`.
- `GET …/messages`의 사용자 메시지에 `photoIds`.
- 활성 사진(가장 최근에 사진을 붙인 메시지의 사진) 본문이 근거 맨 앞에 실린다. 원문 턴 제한이 그대로 걸리고, 합의 수락·거절은 짧은 명시적
  답이고 기다리던 제안이 하나일 때만.

### 계획 초안

- 근거 기록(provenance)의 자료 구간 값에 `photo`, `photoTopicLink`, `photoTopic`(연결 상태), `focusPhoto`.
- 초안이 읽은 사진의 단원 연결이 바뀌면(생성 도중 포함) `freshness` STALE("이 초안이 참고한 교재 사진의 단원이 바뀌었어요.").
- 상담 사진이 후보에 있으면 `plan_generation_traces.user_prompt`에 전문을 남기지 않는다.

## Learning Events — 학습 이벤트 로그 (2026-10-06, 1단계)

설계 `docs/product/20-learning-events.md`. 1단계는 이벤트가 쌓이는지 확인하는 조회만 둔다.

### `GET /api/courses/{courseId}/learning-events?after=0&limit=50`

과목의 살아 있는 이벤트(origin 현재 판, 철회 제외), event_id 오름차순. 본인 과목만(아니면 404 `COURSE_NOT_FOUND`). limit 1~200.
원천 참조·구조화된 의미만 싣는다 — 자료 제목·본문·기억 글은 없다.

```json
[{"eventId":1,"originKind":"EXECUTION_RECORD","originId":10,"actor":"ME","verb":"ATTEMPTED","objectKind":"SECTION",
  "objectRef":"s:123","objectFrom":null,"objectTo":null,"topicId":7,
  "payload":{"v":1,"outcome":"DONE_UNGRADED","supportLevel":"UNKNOWN","hasStuckStep":false},
  "evidence":"LOGGED","confidence":null,"claimAt":null,"claimSeq":null,"occurredAt":"2026-10-06T10:00:00","recordedAt":"…"}]
```

### `GET /api/courses/{courseId}/class-sessions/pending?days=14`

끝난 수업 중 아직 확인하지 않은 회차(원래 날짜 창, 최대 28일). 시간표에서 쉰 날(SKIP)은 넣지 않는다. 꺼진 과목은 `promptEnabled:false`, 빈 목록.
`options`는 이 과목에 연결된 수업자료의 구간(수업 순서: 확인한 주차 → 파일명 번호 → 연결 시각, 제목·쪽만), `defaults`는 지난 확인 회차의 다음 구간.

```json
{"courseId":1,"promptEnabled":true,
 "sessions":[{"routineId":3,"sourceDate":"2026-10-06","startAt":"2026-10-06T09:00:00","endAt":"2026-10-06T10:30:00",
              "moved":false,"revision":0,"defaults":[{"ref":"s:12","sectionId":12,"materialId":5,"materialName":"ch03.pdf",
              "title":"EC2와 SSH","pageFrom":12,"pageTo":25}]}],
 "options":[ ... ]}
```

### `PUT /api/class-sessions`

수업 확인(수업 후 입력·주간 확인 공용). 요청 전체가 한 트랜잭션 — 하나라도 충돌하면 아무것도 저장하지 않는다. 회차 20개, 회차당 원천 30개까지.

```json
{"courseId":1,"items":[{"routineId":3,"sourceDate":"2026-10-06","expectedRevision":0,
  "action":"COVERED","sources":[{"kind":"SECTION","ref":"s:12"},{"kind":"MATERIAL","ref":"m:5"}]}]}
```

- action: `COVERED`(원천 1개 이상) · `UNKNOWN_CONTENT`(다뤘는데 자료가 아직 없음) · `CANCELLED`(휴강) · `ABSENT`(결석).
- 원천은 이 과목에 연결된 수업자료의 구간(SECTION)·자료 전체(MATERIAL)만. 1단계는 구간·자료 단위로만 고른다 — `from`·`to`(쪽 범위)를 보내면 400. 그 밖·수업이 없는 날 → 400 `INVALID_INPUT_VALUE`.
- 같은 내용을 다시 보내면 성공. 판(`expectedRevision`)이 지금과 다르고 내용도 다르면 409 `VERSION_CONFLICT` — `pending`을 다시 읽는다.
- 응답: `[{"routineId":3,"sourceDate":"2026-10-06","sessionId":40,"revision":1}]`.

### `PATCH /api/courses/{courseId}/class-prompt`

`{"enabled": false}` — 그 과목은 수업 후·주간 확인을 묻지 않는다. 204.

## Plan Intent Preservation — 합의 근거·요청 범위·말한 시간 (2026-10-18~19)

설계 21번. 모든 추가 필드는 예전 저장본·응답에서 null이다.

### 상담 합의 항목 (`planBrief.items[]`)

| 필드 | 뜻 |
|---|---|
| `quote` | 근거가 된 사용자 원문 구절. 서버가 그 사용자 메시지에 실제로 있는지 확인한 것만 남는다 |
| `basisMessageId` | `quote`가 든 USER 메시지 id. 서버가 대화에서 직접 찾은 것이다(모델이 준 id가 아니다) |
| `basisSentence` | `quote`가 든 문장 전체 |

`basisMessageId`가 있으면 근거 있음(유효, 승인과는 별개), `speaker=ASSISTANT`이고 근거·승인이 없으면 아직 답하지 않은 AI 제안이다.
`kind`에 `DEPTH`·`TIME_BUDGET`·`PURPOSE`가 추가됐다.

### 계획 초안 `PlanDraftResponse.scopeReport`

초안 요청 맥락(`plan_request_json.scopeReport`)과 같은 값이다. 범위를 뽑지 않았으면 `status`만 의미가 있다.

```json
{
  "status": "EXTRACTED | NONE | FAILED | SKIPPED",
  "scopes": [{ "scopeId": "S1", "courseId": 12, "courseTitle": "...", "role": "REQUIRED | OPTIONAL", "goal": "...", "boundary": "...",
              "parts": [{ "partId": "S1.P1", "label": "2주차", "materialIds": [31], "noMaterial": false, "userMaterial": false }],
              "quote": "사용자 원문 구절", "basisSentence": "...", "verified": true }],
  "parts": [{ "partId": "S1.P1", "scopeId": "S1",
              "acquisition": "DELIVERED_UNIT | EXCERPT_ONLY | SHOWN_NOT_SELECTED | AVAILABLE_NOT_ACQUIRED | NO_MATERIAL_IN_APP",
              "reflection": "ITEM | PRACTICE_WITH_USER_MATERIAL | DEFERRED | ALREADY_PREPARED | UNHANDLED",
              "items": [0, 3], "note": "미룬 이유 등", "acquisitionNote": "미확보 사유" }],
  "requiredUnmet": false,
  "remaining": ["S2.P1"],
  "needsConfirm": ["S3"],
  "completion": "ALL | REQUIRED_ONLY | NOT_COMPLETE | UNKNOWN",
  "incomplete": false,
  "issues": ["OPTIONAL_OVER_REQUIRED_WITHOUT_REASON"],
  "notice": "화면 맨 위에 보일 서버 문장",
  "studyTime": { "minutes": 180, "perDay": true, "from": "13:00", "until": "16:00", "quote": "...", "sentence": "..." }
}
```

- `items`는 이 부분에 연결된 초안 항목의 순번(0부터)이다.
- `completion`·`notice`가 완료 표시를 정한다. 모델의 목표 문장은 "목표"로만 보인다.
- `studyTime`은 범위 추출에서 확인된 시간을 예산·배치에 썼을 때만 있다. `until`은 `HH:mm` 또는 `24:00`이다.

## Plan Experience — 자리 기록·첫머리 질문 (2026-11-20)

계획 경험 개편(`docs/handoff/plan-experience-plan-2026-11-20.md`)에서 추가했다. 둘 다 읽기만 한다.

### `POST /api/execution-items/slot-history`

"이 과목을 이 시각의 자리에 놓으면, 지난 4주 같은 자리(요일·시간대)에서는 실제로 얼마나 했나." 자리 여러 개를 한 번에 묻느라 POST다.
화면이 지금 보고 있는 배치(끌어 옮긴 자리 포함)를 보낸다 — 서버는 저장된 일정 미리보기를 읽지 않는다.

요청:

```json
{ "slots": [ { "key": "1", "courseId": 14, "startAt": "2026-11-19T19:00:00", "plannedMinutes": 180 } ] }
```

- `slots` 최대 60개, 빈 요소 금지. `key`(필수, 64자 이하)는 응답과 짝짓는 값으로 서버가 해석하지 않는다. `startAt` 필수.
  `plannedMinutes` 0~1440. 어기면 400.
- `courseId`가 없으면 조회하지 않고 빈 기록을 돌려준다.

응답(요청 순서대로):

```json
[ { "key": "1", "courseId": 14, "dayOfWeek": "THURSDAY", "band": "EVENING",
    "from": "2026-10-22", "to": "2026-11-18",
    "weeks": [ { "date": "2026-11-12", "plannedMinutes": 180, "actualMinutes": 120 } ],
    "averageActualMinutes": 100, "underestimateCount": 4, "sizeMinutes": 120, "suggestedMinutes": 120 } ]
```

- `band`: 시작 시각 기준 `NIGHT`(00~06) · `MORNING`(06~12) · `AFTERNOON`(12~18) · `EVENING`(18~24).
- 기간: 오늘(Asia/Seoul)을 뺀 지난 28일. 비교: 같은 과목·같은 요일·같은 시간대, 지운 조각은 뺀다.
- 조각마다 최신 기록 1건(`recorded_at`, 같으면 기록 id 큰 쪽)을 고른 뒤, 실제 시간 있는 COMPLETED/PARTIAL만 쓴다.
  같은 날 같은 자리의 조각은 하루로 합치고, 그중 하나라도 쓸 수 없는 기록이면 그날은 뺀다.
- `underestimateCount`: 실제가 잡은 시간의 80% 미만이었던 날 수. 화면은 3 이상일 때만 관점 문장을 꺼낸다.
- `sizeMinutes`: 자리 크기 = 정확한 평균(반올림 전)을 30분 단위로 올린 값. 평균 0이거나 기록이 없으면 null.
  `suggestedMinutes`: 이번 `plannedMinutes`가 `sizeMinutes`보다 클 때만. 화면은 분량을 고칠 때마다 다시 부르지 않고 `sizeMinutes`로 다시 비교한다.
- 기록이 없으면 `weeks: []`, 평균·크기·제안은 null(첫 주 처리는 미해결이라 빈 사실을 채우지 않는다).

### `GET /api/ai/consult/opening-questions`

계획 상담 첫머리 질문. AI를 부르지 않고 데이터에서 고른다. 다음 7일(오늘 포함)을 보고 아래 순서로 최대 3개.

```json
[ { "id": "overlap:3236:1235", "kind": "OVERLAP",
    "question": "11/19(목) 약속 「치과 정기검진」 14:30~15:30, 반복 일정 「빅데이터분석 …」 13:00~15:45 — 시간이 겹쳐요. 그날은 어떻게 하실 건가요?",
    "choices": [ { "label": "약속 쪽으로 갈게요", "message": "11/19(목) 「치과 정기검진」 약속과 「…」 일정이 겹치는데, 그날은 약속 쪽으로 갈게요." } ] } ]
```

- `OVERLAP`: 약속과 반복 일정이 겹친 구간 중 아직 끝나지 않은 가장 이른 것.
- `DEADLINE`: 7일 안 마감인 미완료 과제 중 가장 이른 것(마감 시각이 있으면 시각까지 보고, 지난 마감은 묻지 않는다).
- `STUDY_TIME`: 다음 7일 비어 있는 시간(초안과 같은 `AvailabilityEstimateService` 계산)이 60분 이상이면. 선택지는 비어 있는 시간의 약 15%·30%와 "직접 말할게요".
- `choices[].message`: 화면이 입력창에 채우는 문장(사용자가 확인하고 보낸다). null이면 "직접 말하기" — 입력창만 연다.
- 한 출처(반복 일정·약속·과제·가용 시간)를 못 읽어도 나머지 질문은 낸다. 질문이 없으면 `[]`.


## Memory Lifespan — 기억의 수명·변경 이력·되살리기 (2026-12-07)

설계 `docs/product/22-memory-lifespan.md`(§5 교체·거두기, §7 이력·되살리기, §11 백그라운드 정리, §12 화면).
마이그레이션 `docs/sql/2026-12-07-memory-lifespan.sql`.

### `/api/contexts` 추가

| 메서드 | 경로 | 설명 |
|---|---|---|
| POST | `/api/contexts/{id}/archive` | 지우기 = 이것만 보관(ARCHIVED). 같은 말을 다시 하면 다시 기억한다. 응답은 다른 변경과 같은 `{context, staleDraftIds[]}` |
| GET | `/api/contexts/changes?days=&limit=` | 있던 기억이 바뀐 일, 새것부터. `days` 기본 14·최대 90, `limit` 기본 50·최대 100 |
| POST | `/api/contexts/changes/{changeId}/restore` | 되살리기. 그 기억의 마지막 변경만(묶음은 함께) |

`GET /changes`의 각 항목:

```json
{ "changeId": 12, "action": "REPLACED", "actor": "CONSULT", "createdAt": "2026-12-07T10:00:00", "undoneAt": null,
  "contextId": 119, "content": "옛 기억 문장", "status": "SUPERSEDED", "courseId": null, "courseTitle": null,
  "newContextId": 120, "newContent": "새 기억 문장", "newStatus": "ACTIVE", "newCreated": true,
  "prevScopeStart": null, "prevScopeEnd": null, "newScopeStart": null, "newScopeEnd": null,
  "reason": null, "runId": null, "restorable": true }
```

- `action`: REPLACED(교체) · SCOPED(정리가 기간을 붙임) · ARCHIVED(보관 — 거두기·정리·지우기) · WITHDRAWN(다시 기억하지 않기).
  `actor`: CONSULT(상담 턴) · CLEANUP(백그라운드 정리) · USER(기억 화면).
- `reason`: 정리는 AI가 쓴 한 문장, 거두기는 사용자 인용. `runId`: 정리 실행 번호. `restorable`: 지금 되살릴 수 있는지(화면의 버튼 표시용 —
  누를 때 서버가 다시 판정한다).

`POST /changes/{changeId}/restore` 응답:

```json
{ "changeId": 12, "context": { "contextId": 119, "...": "되살린 기억(UserContextResponse)" },
  "archivedContextId": 120, "undoneChangeIds": [12, 13] }
```

- `archivedContextId`: 이 교체로 생긴 새 기억을 함께 보관했으면 그 번호, 아니면 null.
- `undoneChangeIds`: 함께 되돌린 이력 번호. 새 기억 하나가 여러 기억을 바꾼 교체(같은 `newContextId`, `newCreated: true`)는 한 묶음으로
  함께 되돌린다. 화면은 이 번호의 줄을 모두 "되돌렸어요"로 바꾼다.
- 남의 것·없는 번호는 404 `E404_035`. 되살릴 수 없으면 409 `E409_056`이고 아무것도 바꾸지 않는다. `details.reason`:
  `UNDONE`(이미 되돌림) · `CHANGED_SINCE`(그 뒤 판·상태가 바뀜) · `LATER_CHANGE`(그 뒤 이력이 있음) · `DUPLICATE`(같은 말이 살아 있음) ·
  `CURRENT_EXISTS`(현재 진도·시험 범위가 있음) · `WITHDRAWN_BLOCK`(다시 기억하지 않기에 막힘) · `UNSUPPORTED`(되살릴 수 없는 이력).

### 상담 턴

- 모델 출력 `consult.memory[]`에 `replaces`(바꾸거나 거둘 [장기 컨텍스트]의 기억 번호, 정수 또는 null). `text`가 null이고 `replaces`·`quote`가
  있으면 거두기다. 서버가 범위·순서·인용 조건을 확인한다(22번 §5). 자료 원문을 실은 턴은 `replaces`를 지우고 거두기 줄을 버린다.
- 모델 출력에서 `consult.contextChanges`(승인 카드 후보)를 뺐다. 이미 떠 있는 후보의 승인·거절 API는 그대로다.
- 완료 이벤트의 `consult.changes[]`: 이번 턴에 있던 기억이 어떻게 됐나(서버가 실제로 한 결과).
  `{kind: REPLACED|KEPT_BOTH|ARCHIVED, changeId, oldContextId, oldText, newContextId, newText, newScopeLabel, quote}` — `changeId`는
  [되돌리기]가 쓰고 둘 다 남김(KEPT_BOTH)이면 없다. `newScopeLabel`은 "12/7~12/13" 같은 기간 표시.

### 설정

- `memory.cleanup.worker.enabled`(기본 true, 환경 변수 `MEMORY_CLEANUP_WORKER_ENABLED`), `memory.cleanup.worker.poll-ms` 60000,
  `memory.cleanup.quiet-minutes` 30, `memory.cleanup.failure-backoff-minutes` 30, `memory.cleanup.daily-limit` 30, `memory.cleanup.lease-seconds` 600.
- `ai.memory.cleanup-model`(기본 gpt-5.6-sol, 비면 대화 모델), `ai.memory.cleanup-max-completion-tokens` 16000,
  `ai.memory.cleanup-timeout-seconds` 300. 사용 기록 기능 `MEMORY_CLEANUP`(상담 한도 미포함).

## Schedule Relations — 일정 관계 (2026-12-08)

설계 `docs/product/23-schedule-relations.md`(1·2·3단계). 마이그레이션 `docs/sql/2026-12-08-schedule-relations.sql`·`docs/sql/2026-12-08-relation-acknowledgements.sql`(3단계),
일회성 정리 `docs/sql/2026-12-08-clear-baseless-deadlines.sql`. 1·2단계는 응답 필드만, 3단계(관계 말풍선)에서 엔드포인트 둘과 범위 조회 파라미터가 더해졌다.

### 관계 하나(`PlanRelation`)

```json
{ "kind": "BEFORE", "targetType": "ROUTINE", "routineId": 85, "sourceDate": "2026-12-08",
  "targetStartAt": "2026-12-08T14:00:00", "targetEndAt": "2026-12-08T17:00:00",
  "targetTitle": "자료구조", "label": "자료구조 시험", "basis": "PLAN_AI" }
```

- `kind`: `BEFORE`(대상 시작 전에 끝) | `AFTER`(대상 끝 뒤에 시작). `targetType`: `ROUTINE` | `COMMITMENT` | `ASSIGNMENT` | `ITEM` | `TIME`.
- 대상 키는 종류별로 하나만 있다 — `routineId`+`sourceDate`(그 회차의 원래 날짜) · `commitmentId` · `assignmentId` · `executionItemId`. `TIME`은 키 없이 시각만.
- `targetStartAt`·`targetEndAt`·`targetTitle`은 저장 당시 스냅숏이다. 서버는 확인·배치 때 대상을 다시 읽는다. `TIME`·`ASSIGNMENT`는 시작 = 끝.
- `basis`: `PLAN_AI` | `USER`. 값이 없는 필드는 빠진다.

### 계획 초안 (`PlanDraftResponse.proposal.items[]`)

- `relations[]`가 더해졌다(새 초안. 관계가 없으면 `[]`, 12/8 전 초안은 필드가 없다).
- `deadlineAt`은 화면 호환용 — 앞 관계 경계 중 가장 이른 것. `deadlineSource`에 `SCHEDULE`·`TIME`이 더해지고, 새 초안에는 `AI_PROPOSED`가 나오지 않는다.
- 계획 AI 출력: 항목의 `deadlineRefId`·`targetCompleteAt` 대신 `relations[{kind, refId?, at?, basisRefId?, label}]`. `refId`는 일정·다음 수업·과제 줄만,
  `at`은 그 시각을 말한 입력 줄(`basisRefId`)이 있을 때만 받는다. 앞 관계의 대상이 이미 시작했으면 버리고, 항목당 4개까지(23번 §4).
- 미리보기 못 넣은 이유에 관계 이름이 들어간다: `"자료구조 시험(12/8 화 14:00) 전에 넣을 시간이 부족함"`,
  `"AI가 정한 시각(12/8 17:00)에 두면 자료구조 시험(12/8 화 14:00)보다 늦게 끝나서 넣지 않았어요"`. AI가 정한 시각은 이미 지났을 때만 뺀다(예전: 지금+30분 안).
- 확정(`POST /api/plans/proposals/{id}/confirm`)은 관계를 요청에서 받지 않는다. 서버가 저장한 초안의 관계를 새 항목마다 저장하고, `deadline_at`은 쓰지 않는다.

### 옮기기 응답 (`POST /api/execution-items/{id}/move`)

옮긴 자리가 관계를 어기면 `relationIssues[]`가 실린다(없으면 필드가 빠진다). 옮기기는 막지 않는다.

```json
"relationIssues": [
  { "code": "LATE", "kind": "BEFORE", "name": "자료구조 시험", "targetAt": "2026-12-08T14:00:00",
    "message": "자료구조 시험(12/8 화 14:00) 뒤예요",
    "relationId": 5, "key": "5@2026-12-08T14:00", "acknowledged": false }
]
```

- (3단계) `relationId`·`key`·`acknowledged`: `key`는 "관계 id@경계(분 단위)"로 [그대로 두기]가 보내는 값이다. `acknowledged`는 그 경계로 이미 그대로 두기를 했다는 뜻 — 화면은 흐린 표시만 하고 말풍선을 띄우지 않는다.
- (3단계) 옮기기 응답에는 항목의 `relations[]`(아래 「항목의 관계」)도 실린다.

| code | 뜻 | message 예 |
|---|---|---|
| `LATE` | 앞 관계인데 대상 시작보다 늦게 끝남 | "자료구조 시험(12/8 화 14:00) 뒤예요" · 이름이 없으면 "정한 시각(12/11 금 18:00)보다 늦게 끝나요" |
| `EARLY` | 뒤 관계인데 대상이 끝나기 전에 시작 | "영어회화 수업(12/10 목 13:00~15:00)이 끝나기 전이에요" |
| `MISSING` | 대상이 없어짐(삭제·휴강 등) | "연결된 일정(자료구조 시험)이 없어졌어요" |

- 이미 지난 앞 관계 대상은 싣지 않는다. 없어진 대상은 저장 당시 경계가 아직 오지 않았을 때만.
- 날짜만 옮기면(시각 없음) 그날 안에서 가장 너그럽게 본다 — 앞 관계는 그날 0시에 시작해도 늦는지, 뒤 관계는 그날 끝에 마쳐도 이른지.
- 0시 경계는 "12/8 화 24:00"으로 적는다.

### 항목의 관계 (3단계, `GET /api/execution-items/range?startDate&endDate&withRelations=true`)

`withRelations`(기본 false)를 켜면 항목마다 `relations[]`가 실린다(관계가 없는 항목은 `[]`). 일정 탭만 켠다.

```json
"relations": [
  { "relationId": 5, "kind": "BEFORE", "targetType": "ROUTINE", "label": "자료구조 시험", "targetTitle": "자료구조",
    "targetStartAt": "2026-12-10T13:00:00", "targetEndAt": "2026-12-10T16:00:00", "state": "RESOLVED", "basis": "PLAN_AI",
    "passed": false,
    "issue": { "code": "LATE", "kind": "BEFORE", "name": "자료구조 시험", "targetAt": "2026-12-10T13:00:00",
               "message": "자료구조 시험(12/10 목 13:00) 뒤예요", "relationId": 5, "key": "5@2026-12-10T13:00", "acknowledged": false } }
]
```

- `targetStartAt`·`targetEndAt`은 다시 읽은 대상의 시각(없어졌으면 저장 당시 스냅숏). `state`: `RESOLVED` | `MISSING`.
- `passed`: 경계가 이미 지났다(지난 시험) — 화면은 「지남」만 적고 알리지 않는다.
- `issue`: 시각이 있는 예정(PLANNED) 항목이 지금 그 관계를 어길 때만(옮기기 응답의 `relationIssues`와 같은 모양). 값이 없는 필드는 빠진다.

### 관계 말풍선 — 다른 자리 (3단계, `POST /api/execution-items/{executionItemId}/relation-alternatives`)

본문 없음. 서버가 관계를 다시 확인하고, 관계를 모두 지키는 빈 곳 후보(최대 16)를 센 뒤, 있으면 AI(추론 없음)가 하나를 고른다. 고른 자리는 서버가 다시 검사한다.

```json
{ "status": "SUGGESTED",
  "slot": { "date": "2026-12-09", "startTime": "09:00", "endTime": "10:00" },
  "sentence": "시험 전 빈 곳: 12/9 수 09:00~10:00(원래 자리). 여기로 옮길까요?",
  "original": true, "message": null,
  "issues": [ { "code": "LATE", "...": "옮기기 응답의 relationIssues와 같은 모양" } ] }
```

| status | 뜻 | 함께 오는 것 |
|---|---|---|
| `SUGGESTED` | 관계를 지키는 자리를 골랐다 | `slot`(옮기기 요청과 같은 모양, 끝 0시는 "00:00"), `sentence`, `original`(옮기기 전 자리면 true) |
| `NO_ROOM` | 빈 곳이 없다(AI를 부르지 않는다) | `message` — "지금부터 자료구조 시험(12/10 목 13:00) 전까지 1시간이 들어갈 빈 곳이 없어요. 하루 09:00~24:00 안에서 찾았어요." |
| `FINE` | 지금 자리가 관계를 지킨다 · 예정 항목이 아니다 | — |
| `NONE` | 대상이 없어진 관계만 어긋났다(지킬 시각이 없다) | `issues` |
| `UNSUPPORTED` | 시각이 없거나 하루가 넘는 일정 | `message` |
| `FAILED` | AI 호출·답 읽기 실패, 고른 자리가 검사에 걸림 | `issues` |

- 남의 항목이면 404(`EXECUTION_ITEM_NOT_FOUND`). 모델은 `ai.relation.alternatives-model` → 비면 `ai.consultation.model`. 사용량 기록 기능 이름 `RELATION_ALTERNATIVES`.
- 이미 [그대로 두기]를 한 관계도 어긴 것으로 센다(묻는다면 찾아 달라는 뜻).

### 관계 말풍선 — 그대로 두기 (3단계, `POST /api/execution-items/{executionItemId}/relation-acknowledgements`)

```json
요청 { "keys": ["5@2026-12-10T13:00"] }
응답 { "acknowledged": ["5@2026-12-10T13:00"] }
```

- 지금 경계와 같은 key만 적고(`acknowledged_bound_at`), 적은 것만 돌려준다. 그 사이 대상 시각이 바뀌었거나 모양이 틀린 key는 빠진다 — 일부만 돌아오면 화면이 다시 읽는다.
- 남의 항목이면 404. 같은 경계로 다시 어기면 `acknowledged: true`로 실리고, 경계가 바뀌면 다시 `false`.

### 상담 변경 묶음

- 옮기기 항목의 `move`에 `relationWarning`(문장 하나, 여러 관계면 " · "로 이음)이 더해졌다. 도착 자리가 관계를 어기지 않으면 빠진다.

### 그 밖

- 일부 수행으로 생긴 남은 분량 항목에는 원래 항목의 관계가 복사된다.
- 상담 맥락의 항목 줄에 ", 관계: 자료구조 시험(12/8 화 14:00) 전"(경계가 지난 관계는 뺀다), 재계획 입력의 이미 있는 항목 줄에
  " · 관계: …(서버가 배치할 때 지킨다)"가 붙는다.
