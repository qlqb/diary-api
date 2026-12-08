# STATUS — 명세와 코드 대조 현황

> 조사일 2026-11-26. 대상: `diary-api`(dev-playground, 미커밋 변경 포함)와 `diary-ui`(dev-playground).
> 코드는 고치지 않았다. 이 문서는 조사 결과만 담는다.

## 0. 조사 방법과 한계

- **명세**: `docs/product/01~21`, `docs/context/API.md`, `docs/api-spec.md`, `docs/openapi.yaml`, `docs/context/SCHEMA.md`.
- **코드**: 컨트롤러의 매핑 어노테이션에서 엔드포인트 203개를 뽑아 명세·화면 호출(`diary-ui/src/api/api.js`와 그 사용처)과 대조했다. 매퍼 XML의 표 이름은 SCHEMA.md와 대조했다.
- **테스트**: 테스트 파일이 있는지만 봤다. **테스트를 돌리지는 않았다** — 통과 여부는 이 문서가 말하지 않는다.
- **죽은 코드**: 이름 기준 정적 검색이다. 리플렉션·스프링 주입·MyBatis 동적 호출은 잡지 못하므로 아래 목록은 "후보"다. 지우기 전에 하나씩 확인해야 한다.
- 경로 줄임: `memo/` = `src/main/java/com/jungwoo/project/memo/`, `mapper/` = `src/main/resources/mapper/`, `ui/` = `diary-ui/src/`.

## 1. 요약

| 분류 | 내용 |
|---|---|
| 구현 완료 | 6탭(오늘·자료·프로젝트·계획·일정·기록)과 AI 상담 패널의 주 기능 대부분. 엔드포인트 203개가 모두 `context/API.md`에 적혀 있고, 명세에만 있는 엔드포인트는 없다 |
| 부분 구현 | 재열기(화면 미연결), 학습 이벤트(1단계만), 초안 항목 시작 도움·자세히 글 수정(서버만), 프로젝트 맥락 자료 분석(일부만 화면 연결) |
| 명세에만 있음 | 외부 ChatGPT 대화 가져오기, 하루 상태, 전체 캘린더, NOT_DONE 기록, 운영일 분리, 학습 이벤트 2~4단계 |
| 코드에만 있음(제품 문서 없음) | 상담 첫머리 질문, 슬롯 이력, 변경 묶음(handoff만 있음) |
| 화면이 부르지 않는 엔드포인트 | 약 40개 — 일기 13개, 추천·planning·orchestration·학습 대화 8개, 토픽 변경안 4개 등(§5.1) |

## 2. 기능별 분류

### 2.1 오늘·기록 (실행 조각)

| 기능 | 분류 | 서버 | 화면 | 테스트 |
|---|---|---|---|---|
| 실행 조각 조회·생성·삭제·복원 | 구현 완료 | `memo/execution/ExecutionItemController.java`, `ExecutionItemService.java`, `mapper/execution/` | `ui/views/TodayView.jsx`, `ui/views/today/`, `ui/shell/useUndoDelete` | 서버 `ExecutionItemServiceTest`, `ExecutionItemPlanningRangeMapperTest`(DB) / 화면 `TodayView.test`, `ExecutionRow.test`, `useUndoDelete.test` |
| 완료·부분 수행·이동·미배정·축소·보류·재개 | 구현 완료 | `memo/execution/ExecutionItemActionController.java` | `ui/views/TodayView.jsx`, `ui/views/schedule/` | 위와 같음 + `lib/today.test`, `lib/reschedule.test` |
| 재열기(`POST /reopen`) | **부분 구현** — 서버·API 래퍼(`api.js:569`)는 있으나 화면 어디에서도 부르지 않는다. 02번 §2.1은 오늘 화면 기능으로 적는다 | 같은 컨트롤러 `reopen` | 없음 | 서버만 |
| 기록 조회·회고 수정 | 구현 완료 | `ExecutionItemController.getRecords`, `ExecutionItemActionController.updateRecordReflection`, `mapper/execution/ExecutionRecordMapper.xml` | `ui/views/RecordView.jsx` | 화면 `RecordView.test` |
| 지난 일정 다시 잡기·슬롯 이력(`POST /api/execution-items/slot-history`) | 구현 완료, **제품 문서 없음**(api-spec·changelog·handoff에만). 서버 파일은 **미커밋** | `memo/execution/SlotHistoryController.java`, `SlotHistoryService.java`, `dto/SlotHistoryRequest.java` | `ui/lib/volumeFact`, `ui/views/plan/PlanDraftReview.jsx` | 서버 `SlotHistoryServiceTest`, `SlotHistoryRequestValidationTest`, `SlotHistoryMapperTest`(DB) / 화면 `lib/volumeFact.test`, `PlanDraftVolume.test` |
| 미수행(NOT_DONE) 기록 | **명세에만 있음** — enum만 있고 API·화면 없음(04번 §6, 08번 「미수행」이 미구현으로 표시) | — | — | — |
| 하루 상태(컨디션·강도) | **명세에만 있음**(04번 §8, 08번 §3 미구현 표시. 표 없음) | — | — | — |

### 2.2 일정

| 기능 | 분류 | 서버 | 화면 | 테스트 |
|---|---|---|---|---|
| 루틴·예외(휴강·이동)·발생분 | 구현 완료 | `memo/routine/RoutineController.java`, `RoutineService`, `RoutineOccurrenceService`, `mapper/routine/` | `ui/views/schedule/RoutineSection` | 서버 `RoutineServiceTest`, `RoutineOccurrenceServiceTest`, `RoutineOverlayTest`, `RoutineMapperTest`(DB) / 화면 `RoutineSection.test`, `routineDays.test` |
| 일회성 약속(+파생 이동 시간) | 구현 완료 | `memo/commitment/CommitmentController.java`, `mapper/commitment/` | `ui/views/schedule/CommitmentSection` | 서버 `CommitmentServiceTest` + DB 테스트 3개 / 화면 `CommitmentSection.test` |
| 주간 배치·Timefold 미리보기 | 구현 완료 | `memo/scheduling/SchedulePreviewController.java`, `service/`, `solver/`, `mapper/scheduling/` | `ui/views/schedule/WeekGrid`, `ui/ai/useProposalDraft.js`, `ui/components/UnplacedTray` | 서버 `SchedulePreviewServiceTest`, `AvailabilityEstimateServiceTest`, `SchedulingConstraintProviderTest`, `SchedulePreviewConcurrencyTest`(DB) / 화면 `WeekGrid.test`, `UnplacedTray.test`, `previewSolveOnce.test` |
| 전체 캘린더 보기 | **명세에만 있음**(REQ-UI-007 미구현, 07번 보류) | — | — | — |
| 운영일과 달력 날짜 분리 | **명세에만 있음**(03번·07번 보류) | — | — | — |

### 2.3 계획

| 기능 | 분류 | 서버 | 화면 | 테스트 |
|---|---|---|---|---|
| 초안 만들기·진행 단계·다시 만들기·항목 재생성 | 구현 완료 | `memo/plan/PlanController.java`, `PlanDraftService`, `PeriodPlanDraftGenerator`, `generation/`, `selection/`, `mapper/plan/` | `ui/views/plan/PlanCreateView.jsx`, `PlanDraftReview.jsx` | 서버 `plan/` 34개 + `generation/` 5 + `selection/` 7 / 화면 `PlanCreateView*.test`, `PlanDraft*.test`, `PlanMaterialSelection.test` |
| 확정·배치·회고·검토 상태 저장 | 구현 완료 | `PlanConfirmService`, `PlanVersionService` | `ui/views/plan/` | 서버 통합 테스트 다수(`PlanConfirmAndPlacementIntegrationTest` 등, DB) / 화면 `PlanWeekPreview.test` |
| 근거 보기(provenance)·말한 범위(scope) | 구현 완료 | `memo/plan/provenance/`, `scope/`, `evidence/` | `ui/views/plan/PlanProvenance`, `PlanScopeReport` | 서버 `provenance/` 5, `scope/` 4, `evidence/` 1 / 화면 `PlanProvenance.test`, `PlanScopeReport.test` |
| 항목 「자세히」 | **부분 구현** — 조회·생성은 연결됨. 글 수정 `PATCH /api/plans/item-details/{id}`는 화면 미호출(`api.js:1486` 정의뿐) | `memo/plan/PlanItemDetailController.java` | `ui/views/plan/PlanItemDetail` | 화면 `PlanItemDetail.test` |
| 실행 작업 공간·시작 도움·메모(16번) | **부분 구현** — 확정 항목 쪽은 연결됨. 초안 항목 시작 도움 `GET·POST /api/plans/drafts/items/{id}/start-help`는 화면 미호출 | `memo/plan/help/ExecutionWorkspaceController.java` | `ui/views/today/ItemWorkspace` | 서버 `plan/help/` 2 / 화면 `ItemWorkspace.test` |
| 생성 기록 보기(`GET /drafts/{id}/trace`) | 구현 완료(개발 검증용, 화면 없음 — API.md에 그렇게 적혀 있다) | `memo/plan/trace/` | — | — |

### 2.4 AI 상담

| 기능 | 분류 | 서버 | 화면 | 테스트 |
|---|---|---|---|---|
| 대화·메시지·제안 적용/거절 | 구현 완료 | `memo/ai/AiConversationController.java`, `AiProposalController.java`, `AiConversationService`, `AiProposalService`, `turn/`, `draft/`, `mapper/ai/` | `ui/ai/AiPanel.jsx` | 서버 `ai/` 22 + `draft/` 6 + `turn/` 2 + `consult/` 3 / 화면 `AiPanel*.test`, `useConsultDraft.test` |
| 상담 합의(planBrief)·의도 보존(21번) | 구현 완료 | `memo/ai/brief/`, `memo/plan/scope/` | `ui/ai/`, `ui/views/plan/PlanScopeReport` | 서버 `ai/brief/` 5 |
| 일정 후보(루틴·약속 제안)·일괄 적용 | 구현 완료 | `memo/ai/AiScheduleSuggestionController.java`, `routine/ai/`, `commitment/ai/` | `ui/ai/ScheduleSuggestionCard` | 서버 `ScheduleSuggestionApplyBatchTest`(DB) / 화면 `ScheduleSuggestionCard.test` |
| 컨텍스트 변경 제안 | 구현 완료 | `memo/ai/AiContextSuggestionController.java` | `ui/ai/` | 전용 테스트 파일 확인 못 함 |
| 기억(`user_contexts`)·학습 기억(18번) | 구현 완료 | `memo/ai/UserContextController.java`, `UserContextService`, `ai/state/StudyStateController.java` | `ui/views/memory/`, `ui/views/projects/StudyStatePanel` | 서버 `ai/state/` 2(`StudyMemoryFlowDbTest` 포함), `UserMemoryExtractorTest` / 화면 `MemoryView.test`, `StudyStatePanel.test` |
| 일정 이미지 가져오기(14번) | 구현 완료 | `memo/ai/scheduleimport/` | `ui/ai/ScheduleImportReviewModal` | 서버 6 / 화면 `AiPanelScheduleImport.test`, `ScheduleImportReviewModal.test` |
| 상담 교재 사진(19번) | 구현 완료 | `memo/ai/photo/` | `ui/ai/` | 서버 2(`ConsultPhotoFlowDbTest` 포함) / 화면 `AiPanelConsultPhoto.test`, `lib/shrinkImage.test` |
| 상담 근거 조회 | 구현 완료 | `memo/ai/evidence/` | `ui/ai/` | 서버 4 / 화면 `AiPanelEvidence.test` |
| 상담 도구·변경 묶음(2026-10-26) | 구현 완료, **제품 기준 문서 없음** — `docs/handoff/consult-tools-2026-10-26.md`와 02번 §3 한 문단뿐. `openapi.yaml`·`05-database.md`에도 없다(§4) | `memo/ai/change/`, `ai/turn/*Tool.java`, `execution/ai/`, `assignment/ai/`, `scheduling/ai/` | `ui/ai/ChangeBundleCard` | 서버 `ChangeBundleApplyDbTest`, `PlanScenarioDbTest`, `ConsultToolLoopTest`, `TurnWorkspaceTest` / 화면 `ChangeBundleCard.test` |
| 상담 첫머리 질문(`GET /api/ai/consult/opening-questions`) | 구현 완료, **제품 문서 없음**(api-spec·changelog·handoff에만). 서버 파일은 **미커밋** | `memo/ai/consult/OpeningQuestion*.java` | `ui/ai/AiPanel.jsx` | 서버 `OpeningQuestionServiceTest` |
| 외부 ChatGPT 대화 가져오기 | **명세에만 있음**(REQ-AI-011·012 미구현) | — | — | — |

### 2.5 자료

| 기능 | 분류 | 서버 | 화면 | 테스트 |
|---|---|---|---|---|
| 업로드·목록·삭제·파일 응답·프로젝트 연결 | 구현 완료 | `memo/material/MaterialStoreController.java`, `MaterialController.java`, `mapper/material/` | `ui/views/materials/`, `ui/views/projects/` | 서버 `material/` 12 / 화면 `MaterialsView*.test`, `MaterialFileLink.test` |
| 본문 추출(PDF·PPTX·HWP·HWPX·IPYNB·텍스트·소스) | 구현 완료 | `memo/material/extract/` | — | 서버 5 / 화면 `lib/materialFormats.test` |
| 자동 분석 상태·구간·일시정지·재시도 | 구현 완료. 단 `retry-link`는 화면 미호출 | `memo/material/analysis/` | `ui/views/materials/`(`AnalysisOverviewBar`) | 서버 5 / 화면 `MaterialStages.test`, `lib/analysisLabels.test` |
| 업로드 묶음·예상 시간 | 구현 완료 | `memo/material/batch/` | `ui/views/materials/useAnalysisBatches.js`, `useUploadEstimate.js` | 서버 3 / 화면 `AnalysisBatchCard.test`, `useAnalysisBatches.test`, `lib/analysisBatch.test` |
| ZIP에서 골라 가져오기 | 구현 완료 | `memo/material/zip/` | `ui/components/ZipImportPanel` | 서버 5 / 화면 `ZipImportPanel.test` |
| 프로젝트 연결 제안 | 구현 완료 | `memo/material/linkproposal/` | `ui/views/materials/ProposalDialog` | 서버 3 / 화면 `ProposalDialog.test`, `lib/linkProposal.test` |
| 프로젝트 맥락 자료 분석(`/analyses`, `/material-analyses`) | **부분 구현** — 서버는 전부 있으나 화면은 분석 시작(POST)·단건 조회(GET)를 부르지 않는다 | `memo/material/MaterialAnalysisController.java`, `MaterialAnalysisService` | `ui/views/learning/MaterialReview` | 서버 `CourseMaterialAnalysisDraftUniquenessTest`(DB) 등 / 화면 `MaterialReview.test` |

### 2.6 프로젝트·학습

| 기능 | 분류 | 서버 | 화면 | 테스트 |
|---|---|---|---|---|
| 프로젝트 CRUD·보관/복원·노트 | 구현 완료 | `memo/course/CourseController.java`, `mapper/course/` | `ui/views/projects/` | 서버 `CourseServiceTest`, `CourseNoteServiceTest` / 화면 `ProjectsView.test` |
| 학습 지도·토픽·진도·자기 점검 | 구현 완료 | `memo/learning/LearningMapController.java`, `TopicController.java`, `mapper/learning/` | `ui/views/learning/ProjectLearningMap`, `TopicDetail` | 서버 `TopicServiceTest` / 화면 `ProjectLearningMap.test`, `TopicDetail.test`, `ProjectWorkspaceLearningMap.test` |
| 학습 구조 편집·정정·범위 제외 | 구현 완료 | `memo/learning/tidy/StructureController.java`, `learning/correction/`, `learning/structure/` | `ui/views/learning/StructureEditor` | 서버 `learning/structure/` 4 / 화면 `StructureEditor.test`, `lib/structurePreview.test` |
| 자료 정리(정리안 검토·적용) | 구현 완료. `GET /tidy/history`는 화면 미호출 | `memo/learning/tidy/ProjectTidyController.java` | `ui/views/projects/ProjectTidyPanel`, `ui/lib/tidyEditStore.js` | 서버 `learning/tidy/` 15 / 화면 `ProjectTidy*.test`, `lib/tidy*.test` |
| 자료 주차 확인 | 구현 완료 | `memo/learning/week/` | `ui/views/learning/MaterialWeekReview` | 서버 3 / 화면 `MaterialWeekReview.test`, `lib/materialWeeks.test` |
| 교재·목차 웹 검색·하위항목(17번) | 구현 완료 | `memo/course/textbook/`(38개 파일) | `ui/views/projects/TextbookPanel`, `TextbookTocTree` | 서버 11 / 화면 `TextbookPanel.test`, `TextbookTocTree.test` |
| 과제(마감) | 구현 완료. 제목 변경 `PATCH /title`은 화면 미호출 | `memo/assignment/`, `mapper/assignment/` | `ui/views/projects/AssignmentSection` | 서버 `CourseAssignmentServiceDbTest`(DB 테스트 하나뿐 — CI에서 제외된다) / 화면 `AssignmentSection.test` |
| 수업 확인(`class_sessions`) | 구현 완료 | `memo/learning/events/session/` | `ui/views/classcheck/` | 서버 `learning/events/` 6 / 화면 `ClassCheck.test` |
| 학습 이벤트(20번) | **부분 구현** — 1단계(이벤트 기록·수업 회차·백필)만. `GET /learning-events`는 화면 미호출. 2단계(`syllabus_weeks`·`source_links`·`class_predictions`)·3단계(`problem_items`)·4단계(개념 그래프)와 수업 순서 계산 뷰는 **명세에만 있음** | `memo/learning/events/` | — | 서버 6(`LearningEventWriterDbTest` 포함) |

### 2.7 공통·레거시

| 기능 | 분류 | 서버 | 화면 | 테스트 |
|---|---|---|---|---|
| 로그인·가입·내 정보 | 구현 완료 | `memo/auth/`, `memo/user/`, `memo/common/security/` | `ui/App.jsx` | **없음**(서버 `auth`·`user`·`common` 패키지에 테스트 파일이 없다) |
| 일기(`/api/diaries` 13개) | 서버만 구현 — 화면 탭 없음(02번 §2.6에 적혀 있다) | `memo/diary/`, `mapper/diary/` | `api.js`의 `diaryAPI` 정의뿐 | 서버 `DiaryControllerTest` |
| 학습 대화(`/api/learning/conversations`) | 서버만 구현 — 화면 미호출 | `memo/learning/LearningConversationController.java` | `api.js` 정의뿐 | 없음 |
| 학습 추천·planning·orchestration | 서버만 구현 — 화면 미호출. 07번 「확인된 결함·후속 작업」에 유지 여부가 미결로 적혀 있다 | `memo/learning/LearningRecommendationController.java`, `memo/planning/`, `memo/orchestration/` | `api.js` 정의뿐 | 서버 `LearningRecommendationServiceTest`, `PlanningAgentServiceTest`, `LearningWorkflowOrchestratorTest` |
| 토픽 변경안(`topic-change-proposals`) | 서버만 구현 — API.md가 "2026-09-21 이후 이력 전용"으로 적는다. 화면 미호출 | `memo/learning/structure/TopicChangeProposalController.java` | `api.js` 정의뿐 | 서버 `TopicChangeProposalApplyDbTest` 등 |

## 3. 테스트 유무 정리

파일 수: 서버 메인 751개 / 테스트 216개, 화면 테스트 84개.

**테스트 파일이 없는 기능**

- 서버: 인증·사용자·공통(보안 필터·예외 처리기), 학습 대화. 컨트롤러 계층은 대부분 서비스 테스트로만 덮인다.
- 화면: 로그인 화면, 생성 기록(trace)처럼 화면 자체가 없는 것.

**테스트가 얇은 기능**

- 과제: 서버 테스트가 DB 테스트 하나뿐이라 CI(`-PexcludeDbTests`)에서는 서버 쪽 검증이 0이다.
- 일기: 컨트롤러 테스트 하나.
- 컨텍스트 변경 제안: 전용 테스트 파일을 찾지 못했다.

**CI에서 빠지는 DB 테스트**: `build.gradle:167~`에 최소 38개가 제외 목록으로 올라 있다(계획 확정·변경 묶음 적용·ZIP·정리안 적용·학습 이벤트 기록 등 트랜잭션 경로). 이 경로들은 로컬 DB가 있어야만 검증된다.

## 4. 명세와 코드가 어긋난 곳(문서 쪽)

- `docs/openapi.yaml`(2026-10-25 스냅샷)에 없는 엔드포인트 8개: 변경 묶음 6개(`/api/ai/change-bundles/*`, `/api/ai/conversations/{id}/change-bundles`), `opening-questions`, `slot-history`.
- `docs/product/05-database.md`에 `ai_change_bundles`·`ai_change_bundle_items`가 없다(`context/SCHEMA.md`에는 있다).
- 변경 묶음·첫머리 질문·슬롯 이력은 `docs/product`에 기준 문서가 없다(`MAP.md`가 변경 묶음에 대해서는 이 사실을 적어 두었다).
- 반대 방향(명세에 있는데 코드에 없는 엔드포인트)은 없었다.

## 5. 죽은 코드·쓰이지 않는 엔드포인트 (후보)

### 5.1 화면이 부르지 않는 서버 엔드포인트

| 묶음 | 엔드포인트 | 비고 |
|---|---|---|
| 일기 | `/api/diaries/**` 13개 | 화면 탭 없음. 명세에 그렇게 적힘 |
| 학습 대화 | `/api/learning/conversations` 3개 | |
| 추천·planning·orchestration | `POST /courses/{id}/learning/recommendation`, `GET /learning/recommendations/{id}`, `POST .../planning-draft`, `POST /planning/proposals/{id}/apply`, `POST /courses/{id}/learning/recommend-and-plan` | `PlanningAgentService`는 `PlanDraftService`가 내부에서 쓴다 — 컨트롤러만 미사용 |
| 토픽 변경안 | `/api/topic-change-proposals/*` 3개, `GET /courses/{id}/topic-change-proposals` | 서비스는 `TopicLinkAnalyzer`·`MaterialService`가 쓴다 |
| 실행 조각 | `POST /{id}/reopen`, `GET /pending` | `api.js`에 래퍼만 있음 |
| 계획 | `PATCH /plans/item-details/{id}`, `GET·POST /plans/drafts/items/{id}/start-help`, `GET /plans/drafts/{id}/trace` | trace는 개발용 |
| 자료 | `POST /courses/{id}/materials/{id}/analyses`, `GET /material-analyses/{id}`, `POST /materials/{id}/analysis-status/retry-link`, `GET /materials/analysis/batches`(화면은 `/batches/open`을 쓴다) | |
| 기타 | `PATCH /assignments/{id}/title`, `GET /courses/{id}/tidy/history`, `GET /courses/{id}/learning-events`, `GET /users/me/detail` | |

### 5.2 서버 — 참조가 없는 클래스·메서드

- 클래스: `memo/ai/draft/resolver/CurrentDateResolver.java`, `memo/user/dto/UserCreateRequest.java`.
- 매퍼 메서드(메인 코드에서 호출 없음):
  `TextbookLookupMapper.findLatestByCourseForUpdate`·`findUsage`, `TextbookWebMapper.findRevisions`, `CourseTopicMapper.findActiveByIds`, `TopicLearningEventMapper.findRecentByUserIdAndTopicId`, `TopicMaterialLinkMapper.removeByTopicId`, `CourseCorrectionMapper.deleteClassProgress`, `ProjectTidyMapper.findJobByIdAndUserId`, `MaterialAnalysisJobMapper.countStartedSince`, `MaterialTextUnitMapper.countByMaterialIdAndHash`·`deleteByMaterialIdAndHash`, `MaterialAnalysisBatchMapper.findItemsByMaterialIds`·`updateEstimate`.
- 서비스 메서드(호출 없음):
  `UserContextService.recentlyWithdrawn`, `PlanBriefService.pendingLines`, `TextbookLookupService.updateQuery`, `LearningRecommendationService.markSentToPlanning`(07번에 "도달 없음"으로 이미 적힘), `CourseCorrectionService.exclusionsByCourse`, `TopicTreeEditor.activeIds`, `ProjectTidyService.cancelForCourse`, `FileStorageService.storeImage`, `MaterialAnalysisJobService.findByUser`, `PlanGenerationProgress.hasRunning`.
- 테스트에서만 부르는 메서드:
  `ConsultTurnService.composeAnswer`, `LearningEventLog.liveEvents`, `MaterialAnalysisJobService.cancelForMaterial`, `PlanJudgmentService.reuse`, `PlanVersionService.findByPlanKey`.
- 인터페이스 없는 매퍼 XML 문장은 없었다.

### 5.3 화면 — 쓰이지 않는 코드

- `ui/api/api.js`의 객체 통째: `diaryAPI`, `learningConversationAPI`, `learningRecommendationAPI`, `planningAPI`, `orchestrationAPI`, `topicChangeProposalAPI`.
- `api.js`의 개별 메서드: `executionItemAPI.getPending`·`reopen`, `materialAnalysisAPI.analyze`·`get`, `planAPI.updateItemDetailText`·`draftStartHelp`·`requestDraftStartHelp`, `materialAnalysisStatusAPI.retryLink`, `assignmentAPI.rename`, `projectTidyAPI.history`, `analysisBatchAPI.listOpen`(테스트 대역에서만).
- `ui/views/learning/LearningMap.jsx`: 테스트(`LearningMap.test.jsx`)에서만 import한다. 실제 화면은 `ProjectLearningMap`을 쓴다.

## 6. 기타 관찰

- `diary-api`에 미커밋 변경이 있다: 수정 13개 파일, 추적 안 된 파일 7개(`OpeningQuestion*`, `SlotHistory*`, `docs/handoff/plan-experience-plan-2026-11-20.md`). 이 문서는 그 상태를 기준으로 썼다.
- 07번 「확인된 결함·후속 작업」에 남아 있는 미해결 항목(초안 재생성의 상태 전이 보호, 추천 초안 중복 생성, `linkTopic` 소유 확인 등)은 이번 조사에서 다시 검증하지 않았다.
