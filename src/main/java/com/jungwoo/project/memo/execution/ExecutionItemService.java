package com.jungwoo.project.memo.execution;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.jungwoo.project.memo.common.exception.BadRequestException;
import com.jungwoo.project.memo.common.exception.ConflictException;
import com.jungwoo.project.memo.common.exception.ErrorCode;
import com.jungwoo.project.memo.common.exception.NotFoundException;
import com.jungwoo.project.memo.course.CourseMapper;
import com.jungwoo.project.memo.execution.domain.ExecutionEventActorType;
import com.jungwoo.project.memo.execution.domain.ExecutionEventType;
import com.jungwoo.project.memo.execution.domain.ExecutionItem;
import com.jungwoo.project.memo.execution.domain.ExecutionItemCompletedEvent;
import com.jungwoo.project.memo.execution.domain.ExecutionItemEvent;
import com.jungwoo.project.memo.execution.domain.ExecutionOriginType;
import com.jungwoo.project.memo.execution.domain.ExecutionPriority;
import com.jungwoo.project.memo.execution.domain.ExecutionRecord;
import com.jungwoo.project.memo.execution.domain.ExecutionRecordOutcome;
import com.jungwoo.project.memo.execution.domain.ExecutionStatus;
import com.jungwoo.project.memo.execution.domain.PlacementDuration;
import com.jungwoo.project.memo.execution.domain.PlacementType;
import com.jungwoo.project.memo.execution.dto.ExecutionItemCompleteRequest;
import com.jungwoo.project.memo.execution.dto.ExecutionItemCreateRequest;
import com.jungwoo.project.memo.execution.dto.ExecutionItemHoldRequest;
import com.jungwoo.project.memo.execution.dto.ExecutionItemMoveRequest;
import com.jungwoo.project.memo.execution.dto.ExecutionItemUnscheduleRequest;
import com.jungwoo.project.memo.execution.dto.ExecutionItemPartialRequest;
import com.jungwoo.project.memo.execution.dto.ExecutionItemReduceRequest;
import com.jungwoo.project.memo.execution.dto.ExecutionItemReopenRequest;
import com.jungwoo.project.memo.execution.dto.ExecutionItemResponse;
import com.jungwoo.project.memo.execution.dto.ExecutionItemResumeRequest;
import com.jungwoo.project.memo.execution.dto.ExecutionRecordResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 실행 조각(execution_items) 서비스.
 *
 * Today/Execution 화면의 공식 실행 원본이다. schedule_blocks에는 더 이상 쓰지 않는다.
 * 공식 변경마다 version을 1 증가시키고, 클라이언트가 보낸 version과 다르면 409를 반환한다.
 * 모든 조회/수정은 user_id 소유권 조건을 건다.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ExecutionItemService {

    private final ExecutionItemMapper executionItemMapper;
    private final ExecutionItemEventMapper executionItemEventMapper;
    private final ExecutionRecordMapper executionRecordMapper;
    private final CourseMapper courseMapper;
    private final com.jungwoo.project.memo.learning.CourseTopicMapper courseTopicMapper;
    private final ApplicationEventPublisher eventPublisher;
    private final com.jungwoo.project.memo.learning.events.ExecutionEventRecorder learningEvents;
    private final ObjectMapper objectMapper = new ObjectMapper().findAndRegisterModules();

    /** (2026-12-08) 옮긴 뒤 관계 확인·남은 분량에 관계 복사(설계 23번). 없으면(단위 테스트) 둘 다 건너뛴다. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.jungwoo.project.memo.relation.ScheduleRelationService scheduleRelationService;

    // ===== 조회 =====

    @Transactional(readOnly = true)
    public List<ExecutionItemResponse> getByDate(Long userId, LocalDate date) {
        return executionItemMapper.findByUserIdAndDate(userId, date)
                .stream()
                .map(ExecutionItemResponse::from)
                .toList();
    }

    /**
     * 날짜 범위 조회. 주간 시간표에서 쓴다 — getByDate와 같은 원본(execution_items)을
     * 같은 규칙(상태 필터 없음)으로 여러 날짜에 걸쳐 투영할 뿐, 별도 데이터를 만들지 않는다.
     */
    @Transactional(readOnly = true)
    public List<ExecutionItemResponse> getByDateRange(Long userId, LocalDate startDate, LocalDate endDate) {
        return getByDateRange(userId, startDate, endDate, false);
    }

    /**
     * includeUnscheduled=true면 아직 날짜를 정하지 않은 조각도 함께 돌려준다 — 그 조각의
     * planning_start/end_date가 조회 범위와 겹치는 경우다.
     *
     * 기본값을 false로 두는 것은 주간 시간표 때문이다. 그 화면은 날짜 칸에 그리므로 날짜 없는
     * 조각이 섞이면 놓을 자리가 없다. 계획 화면만 true로 부른다.
     */
    @Transactional(readOnly = true)
    public List<ExecutionItemResponse> getByDateRange(
            Long userId, LocalDate startDate, LocalDate endDate, boolean includeUnscheduled) {
        return getByDateRange(userId, startDate, endDate, includeUnscheduled, false);
    }

    /**
     * (2026-12-08, 설계 23번 3단계) withRelations=true면 항목마다 관계(relations)를 싣는다 — 일정 탭이 상세의 관계 줄과 블록의
     * 표시("시험 뒤")를 그린다. 새로 고침해도 표시가 남게 서버가 지금 자리로 다시 확인한다. 관계를 못 읽어도 일정은 그대로 준다.
     */
    @Transactional(readOnly = true)
    public List<ExecutionItemResponse> getByDateRange(
            Long userId, LocalDate startDate, LocalDate endDate, boolean includeUnscheduled, boolean withRelations) {
        if (endDate.isBefore(startDate)) {
            throw new BadRequestException(ErrorCode.INVALID_INPUT_VALUE);
        }
        List<ExecutionItem> items = includeUnscheduled
                ? executionItemMapper.findByUserIdAndPlanningRange(userId, startDate, endDate)
                : executionItemMapper.findByUserIdAndDateRange(userId, startDate, endDate);
        List<ExecutionItemResponse> responses = items.stream()
                .map(ExecutionItemResponse::from)
                .toList();
        if (withRelations) {
            attachRelations(userId, items, responses);
        }
        return responses;
    }

    /** 응답마다 관계를 싣는다(관계가 없으면 빈 목록). 못 읽으면 싣지 않고 넘어간다 — 관계 때문에 일정이 안 보이면 안 된다. */
    private void attachRelations(Long userId, List<ExecutionItem> items, List<ExecutionItemResponse> responses) {
        if (scheduleRelationService == null || responses.isEmpty()) {
            return;
        }
        Map<Long, List<com.jungwoo.project.memo.relation.ItemRelationView>> views;
        try {
            views = scheduleRelationService.viewsForItems(userId, items, LocalDateTime.now());
        } catch (RuntimeException e) {
            log.warn("항목 관계를 읽지 못해 싣지 않음: userId={}, {}", userId, e.getClass().getSimpleName());
            return;
        }
        for (ExecutionItemResponse response : responses) {
            response.setRelations(views.getOrDefault(response.getExecutionItemId(), List.of()));
        }
    }

    /** 기록 화면: 실제로 일어난 결과를 기간으로 조회한다. */
    @Transactional(readOnly = true)
    public List<ExecutionRecordResponse> getRecords(Long userId, LocalDate startDate, LocalDate endDate) {
        if (endDate.isBefore(startDate)) {
            throw new BadRequestException(ErrorCode.INVALID_INPUT_VALUE);
        }
        return executionRecordMapper.findByUserIdAndDateRange(userId, startDate, endDate);
    }

    @Transactional(readOnly = true)
    public List<ExecutionItemResponse> getPending(Long userId, LocalDate beforeDate) {
        return executionItemMapper.findPendingBefore(userId, beforeDate)
                .stream()
                .map(ExecutionItemResponse::from)
                .toList();
    }

    // ===== 생성 =====

    @Transactional
    public ExecutionItemResponse create(Long userId, ExecutionItemCreateRequest request) {
        PlacementType placementType = derivePlacementType(
                request.getScheduledStartAt(), request.getScheduledEndAt());
        validatePlacement(placementType, request.getScheduledDate(),
                request.getScheduledStartAt(), request.getScheduledEndAt());
        requireOwnedCourse(userId, request.getCourseId());

        ExecutionItem item = ExecutionItem.builder()
                .userId(userId)
                .courseId(request.getCourseId())
                .title(request.getTitle())
                .description(request.getDescription())
                .placementType(placementType)
                .scheduledDate(request.getScheduledDate())
                .scheduledStartAt(request.getScheduledStartAt())
                .scheduledEndAt(request.getScheduledEndAt())
                // TIME_FIXED면 요청이 보낸 값이 아니라 시각에서 계산한다 (PlacementDuration 참고).
                .expectedMinutes(PlacementDuration.resolve(placementType,
                        request.getScheduledStartAt(), request.getScheduledEndAt(), request.getExpectedMinutes()))
                .status(ExecutionStatus.PLANNED)
                .priority(request.getPriority() != null ? request.getPriority() : ExecutionPriority.SHOULD)
                .orderIndex(0)
                .originType(ExecutionOriginType.MANUAL)
                .modifiedAfterCreation(false)
                .version(0L)
                .isDeleted(false)
                .build();

        executionItemMapper.insert(item);

        Map<String, Object> afterState = new LinkedHashMap<>();
        afterState.put("title", item.getTitle());
        afterState.put("placementType", item.getPlacementType());
        afterState.put("scheduledDate", item.getScheduledDate());
        afterState.put("scheduledStartAt", item.getScheduledStartAt());
        afterState.put("scheduledEndAt", item.getScheduledEndAt());
        afterState.put("priority", item.getPriority());
        afterState.put("expectedMinutes", item.getExpectedMinutes());

        insertEvent(item.getExecutionItemId(), userId, ExecutionEventType.CREATED,
                ExecutionEventActorType.USER, null, null, toJson(afterState), null, item.getVersion());

        return ExecutionItemResponse.from(
                executionItemMapper.findByIdAndUserId(item.getExecutionItemId(), userId));
    }

    // ===== 완료 =====

    /** 모르는 값은 버린다(null). DB CHECK와 같은 집합이다. */
    static String blockerKindOf(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String kind = raw.trim().toUpperCase(java.util.Locale.ROOT);
        return java.util.Set.of("TIME", "CONCEPT", "ENERGY", "OTHER").contains(kind) ? kind : null;
    }

    /** SOLO / GUIDED 외에는 버린다(null = 남기지 않음). DB CHECK와 같은 집합이다. */
    static String supportLevelOf(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String level = raw.trim().toUpperCase(java.util.Locale.ROOT);
        return java.util.Set.of("SOLO", "GUIDED").contains(level) ? level : null;
    }

    /** 막힌 단계. 공백이면 없음, 300자까지. */
    static String stuckStepOf(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String text = raw.trim();
        return text.length() > 300 ? text.substring(0, 300) : text;
    }

    /**
     * 사용자가 자기 기록의 "어떻게 했나"(혼자/도움·막힌 단계·걸린 점·메모)를 고친다. 결과·분량·시간·항목 상태는 바꾸지
     * 않는다 — 수행 여부를 고치려면 재열기가 따로 있다. 이 기록은 사용자 진술이므로 사용자만 고친다.
     */
    @Transactional
    public com.jungwoo.project.memo.execution.dto.ExecutionRecordResponse updateReflection(
            Long userId, Long executionRecordId, com.jungwoo.project.memo.execution.dto.ExecutionRecordReflectionRequest request) {
        // 잠가서 읽는다 — 같은 기록을 동시에 고쳐도 학습 이벤트의 판이 마지막 커밋과 맞는다.
        ExecutionRecord record = executionRecordMapper.lockByIdAndUserId(executionRecordId, userId);
        if (record == null) {
            throw new com.jungwoo.project.memo.common.exception.NotFoundException(ErrorCode.ENTITY_NOT_FOUND);
        }
        String note = request.getNote() == null || request.getNote().isBlank() ? null : request.getNote().trim();
        executionRecordMapper.updateReflection(executionRecordId, userId, supportLevelOf(request.getSupportLevel()),
                stuckStepOf(request.getStuckStep()), blockerKindOf(request.getBlockerKind()), note);
        learningEvents.record(userId, executionRecordId);
        ExecutionRecord updated = executionRecordMapper.findByIdAndUserId(executionRecordId, userId);
        return com.jungwoo.project.memo.execution.dto.ExecutionRecordResponse.builder()
                .executionRecordId(updated.getExecutionRecordId())
                .executionItemId(updated.getExecutionItemId())
                .outcome(updated.getOutcome() == null ? null : updated.getOutcome().name())
                .actualMinutes(updated.getActualMinutes())
                .completionPercent(updated.getCompletionPercent())
                .note(updated.getNote())
                .blockerKind(updated.getBlockerKind())
                .supportLevel(updated.getSupportLevel())
                .stuckStep(updated.getStuckStep())
                .recordedAt(updated.getRecordedAt())
                .build();
    }

    @Transactional
    public ExecutionItemResponse complete(Long executionItemId, Long userId, ExecutionItemCompleteRequest request) {
        ExecutionItem item = findOwnedOrThrow(executionItemId, userId);
        requireVersion(item, request.getVersion());
        // HOLD는 먼저 resume()으로 PLANNED로 되돌린 뒤에만 완료할 수 있다 — 보류 중인 항목을
        // 건너뛰고 바로 완료 처리하지 않는다.
        requireStatusIn(item, ExecutionStatus.PLANNED);

        int updated = executionItemMapper.completeWithVersion(executionItemId, userId, request.getVersion());
        if (updated != 1) {
            throw new ConflictException(ErrorCode.VERSION_CONFLICT);
        }

        ExecutionRecord record = ExecutionRecord.builder()
                .userId(userId)
                .executionItemId(executionItemId)
                .outcome(ExecutionRecordOutcome.COMPLETED)
                .actualMinutes(request.getActualMinutes())
                .completionPercent(100)
                .note(request.getNote())
                .blockerKind(blockerKindOf(request.getBlockerKind()))
                .supportLevel(supportLevelOf(request.getSupportLevel()))
                .stuckStep(stuckStepOf(request.getStuckStep()))
                .build();
        executionRecordMapper.insert(record);

        log.info("실행 조각 완료: executionItemId={}, userId={}", executionItemId, userId);

        if (item.getTopicId() != null) {
            // "완료 버튼을 눌렀다"는 사실만으로 학습 상태를 LEARNED로 단정하지 않는다 —
            // 리스너(TopicService.recordExecutionCompleted)가 IN_PROGRESS/복습 여부만 갱신한다.
            eventPublisher.publishEvent(new ExecutionItemCompletedEvent(executionItemId, userId, item.getTopicId()));
        }
        // 학습 이벤트(시도·막힘) — 같은 트랜잭션. 완료는 활동 수행이지 이해 확정이 아니다.
        // 진도 행(리스너, 동기) 다음에 쓴다 — 토픽 경로·백필과 같은 잠금 순서(진도 → 교재 별칭 → origin).
        learningEvents.record(userId, record.getExecutionRecordId());

        return ExecutionItemResponse.from(executionItemMapper.findByIdAndUserId(executionItemId, userId));
    }

    // ===== 재열기 =====

    @Transactional
    public ExecutionItemResponse reopen(Long executionItemId, Long userId, ExecutionItemReopenRequest request) {
        ExecutionItem item = findOwnedOrThrow(executionItemId, userId);
        requireVersion(item, request.getVersion());
        requireStatusIn(item, ExecutionStatus.DONE);

        int updated = executionItemMapper.updateStatusWithVersion(
                executionItemId, userId, request.getVersion(), ExecutionStatus.PLANNED);
        if (updated != 1) {
            throw new ConflictException(ErrorCode.VERSION_CONFLICT);
        }

        insertEvent(executionItemId, userId, ExecutionEventType.REOPENED, ExecutionEventActorType.USER,
                request.getReason(),
                toJson(Map.of("status", ExecutionStatus.DONE)),
                toJson(Map.of("status", ExecutionStatus.PLANNED)),
                item.getVersion(), item.getVersion() + 1);

        log.info("실행 조각 재열기: executionItemId={}, userId={}", executionItemId, userId);

        return ExecutionItemResponse.from(executionItemMapper.findByIdAndUserId(executionItemId, userId));
    }

    // ===== 배치 / 배치 해제 =====

    /**
     * 롤링 배치가 정한 시각을 실제로 적용한다. UNSCHEDULED → TIME_FIXED.
     *
     * ★ version과 status='PLANNED'를 조건으로 걸고 영향 행 수를 검사한다. 0이면 대상
     * 조회와 이 UPDATE 사이에 누군가 이 조각을 옮겼거나 보류했거나 지웠다는 뜻이고,
     * 그대로 넘어가면 응답에는 "배치했다"고 적히는데 DB는 안 바뀐 상태가 된다.
     *
     * status 조건이 특히 중요하다 — 없으면 사용자가 HOLD로 바꾼 항목을 솔버가 시간표에
     * 앉힌다. "잠시 멈춰뒀다"고 한 것이 다시 일정에 나타나면 안 된다.
     *
     * ★ execution_items.version은 올린다. plan_versions.version을 올리지 않는 것과 혼동
     * 하면 안 된다 — 저쪽은 불변 스냅샷의 세대라 배치가 건드릴 대상이 아니고, 이쪽은 행
     * 낙관적 락 카운터라 행을 바꿨으면 반드시 올려야 한다. 안 올리면 배치 직후 다른
     * 요청이 낡은 version으로도 같은 행을 또 고칠 수 있다.
     *
     * 이벤트는 MOVED로 남긴다. 배치는 이동과 다른 사건이지만 event_type이 CHECK로
     * 고정돼 있어 새 값을 넣으려면 마이그레이션이 필요하고, "언제 할지가 바뀌었다"는
     * MOVED의 의미에 배치도 들어간다. 구분은 before/after 상태 JSON이 한다 —
     * before에 날짜가 없고 after에 있으면 배치다. 회고도 같은 방식으로 판정한다
     * (스냅샷 날짜 없음 → 현재 날짜 있음 = SCHEDULED, 이동 아님).
     *
     * actorType은 SYSTEM이다. 사용자가 [배치하기]를 누른 것은 맞지만 시각을 고른 것은
     * 솔버이므로, 사용자가 직접 그 시각을 지정한 move()와 구별한다.
     */
    @Transactional
    public void applyRollingPlacement(
            Long userId, Long executionItemId,
            LocalDate scheduledDate, LocalDateTime scheduledStartAt, LocalDateTime scheduledEndAt
    ) {
        ExecutionItem before = findOwnedOrThrow(executionItemId, userId);

        // 배치는 UNSCHEDULED를 TIME_FIXED로 바꾸는 일이므로 TIME_FIXED의 규칙을 그대로 받는다.
        validatePlacement(PlacementType.TIME_FIXED, scheduledDate, scheduledStartAt, scheduledEndAt);

        /*
           솔버가 만든 구간은 보통 expectedMinutes에서 나오므로 둘이 우연히 일치한다. 하지만
           expectedMinutes가 null인 항목은 PlanPlacementService가 30분으로 가정해 구간을
           만들고, 그러면 "구간은 30분인데 길이는 null"인 TIME_FIXED가 남는다. 여기서도 길이는
           구간이 정한다.
         */
        int placedMinutes = PlacementDuration.minutesBetween(scheduledStartAt, scheduledEndAt);

        int updated = executionItemMapper.applyTimeFixedPlacement(
                userId, executionItemId, before.getVersion(),
                scheduledDate, scheduledStartAt, scheduledEndAt, placedMinutes);
        if (updated != 1) {
            throw new ConflictException(ErrorCode.VERSION_CONFLICT);
        }

        insertEvent(executionItemId, userId, ExecutionEventType.MOVED, ExecutionEventActorType.SYSTEM,
                "이번 주 배치",
                toJson(Map.of("placementType", String.valueOf(before.getPlacementType()),
                        "scheduledDate", String.valueOf(before.getScheduledDate()),
                        "planningStartDate", String.valueOf(before.getPlanningStartDate()),
                        "planningEndDate", String.valueOf(before.getPlanningEndDate()))),
                toJson(Map.of("placementType", PlacementType.TIME_FIXED,
                        "scheduledDate", String.valueOf(scheduledDate),
                        "scheduledStartAt", String.valueOf(scheduledStartAt),
                        "scheduledEndAt", String.valueOf(scheduledEndAt),
                        "expectedMinutes", placedMinutes)),
                before.getVersion(), before.getVersion() + 1);
    }

    /**
     * 날짜/시각을 뗀다. 배치의 역방향이고, 롤링 배치 결과를 되돌리는 수단이다.
     *
     * ★ 기간을 요청으로 받는다. 서버가 추론하지 않는다(11-period-plan.md §2-5) —
     * 같은 날짜에 계획이 여럿 걸릴 수 있어 서버는 "그 계획의 기간"을 고를 수 없다.
     *
     * 기간을 주면 계획 안에 남고, 안 주면 미분류로 나간다. 전자가 기본이어야 한다:
     * 사용자가 날짜만 뗐는데 항목이 화면에서 증발하면 안 된다.
     *
     * plan_versions는 건드리지 않는다. 배치와 해제는 실행 조각 조작이고, 스냅샷은
     * 확정 시점의 사실이다 — 나중에 날짜를 떼는 것이 "그때 무엇을 하기로 했는가"를
     * 바꾸지는 않는다.
     */
    @Transactional
    public ExecutionItemResponse unschedule(
            Long executionItemId, Long userId, ExecutionItemUnscheduleRequest request) {
        ExecutionItem item = findOwnedOrThrow(executionItemId, userId);
        requireVersion(item, request.getVersion());
        requireStatusIn(item, ExecutionStatus.PLANNED, ExecutionStatus.HOLD);
        if (item.getPlacementType() == PlacementType.UNSCHEDULED) {
            // 이미 날짜가 없다. 기간만 바꾸는 것은 이 액션의 일이 아니다.
            throw new BadRequestException(ErrorCode.INVALID_INPUT_VALUE);
        }

        LocalDate planningStart = request.getPlanningStartDate();
        LocalDate planningEnd = request.getPlanningEndDate();
        // planning_* 는 둘 다 있거나 둘 다 없다(chk_execution_items_planning_range).
        // 한쪽만 온 요청을 통과시키면 UPDATE가 제약에 걸려 원인 없는 500이 된다.
        if ((planningStart == null) != (planningEnd == null)) {
            throw new BadRequestException(ErrorCode.INVALID_INPUT_VALUE);
        }
        if (planningStart != null && planningEnd.isBefore(planningStart)) {
            throw new BadRequestException(ErrorCode.INVALID_INPUT_VALUE);
        }

        int updated = executionItemMapper.clearPlacement(
                executionItemId, userId, request.getVersion(), planningStart, planningEnd);
        if (updated != 1) {
            throw new ConflictException(ErrorCode.VERSION_CONFLICT);
        }

        insertEvent(executionItemId, userId, ExecutionEventType.MOVED, ExecutionEventActorType.USER,
                request.getReason(),
                toJson(Map.of("placementType", item.getPlacementType(),
                        "scheduledDate", String.valueOf(item.getScheduledDate()))),
                toJson(Map.of("placementType", PlacementType.UNSCHEDULED,
                        "planningStartDate", String.valueOf(planningStart),
                        "planningEndDate", String.valueOf(planningEnd))),
                item.getVersion(), item.getVersion() + 1);

        return ExecutionItemResponse.from(executionItemMapper.findByIdAndUserId(executionItemId, userId));
    }

    // ===== 이동 =====

    /**
     * 이동 = "언제 할지"를 바꾼다. 다른 날짜로 옮기는 것과, 같은 날 안에서 시각만 뒤로 미는
     * 것("오늘 뒤로")이 모두 이 액션이고 둘 다 MOVED 이벤트 하나로 남는다 — 같은 날 시각 이동을
     * 위해 새 액션/새 이벤트 타입을 만들지 않는다.
     *
     * 날짜도 시각도 실제로 달라지지 않으면 이동이 아니므로 막는다(MOVE_TARGET_DATE_INVALID).
     *
     * 시각 없는 항목(DATE_ONLY)에 시각을 주면 그 시각으로 잡는다 — 이 이동으로 TIME_FIXED가 된다. 날짜가 없는 항목
     * (UNSCHEDULED)은 여전히 여기서 다루지 않는다.
     */
    @Transactional
    public ExecutionItemResponse move(Long executionItemId, Long userId, ExecutionItemMoveRequest request) {
        ExecutionItem item = findOwnedOrThrow(executionItemId, userId);
        requireVersion(item, request.getVersion());
        requireStatusIn(item, ExecutionStatus.PLANNED);

        if (PlacementType.UNSCHEDULED.equals(item.getPlacementType())) {
            throw new BadRequestException(ErrorCode.INVALID_INPUT_VALUE);
        }

        LocalDate fromDate = item.getScheduledDate();
        LocalDate toDate = request.getToDate();
        boolean timeGiven = request.getStartTime() != null || request.getEndTime() != null;
        if (timeGiven) {
            if (request.getStartTime() == null || request.getEndTime() == null) {
                throw new BadRequestException(ErrorCode.PARTIAL_TIME_RANGE);
            }
            // 끝 00:00은 자정(다음 날 0시)에 끝나는 것이다 — 같은 규칙을 배치·확정과 함께 쓴다.
            if (!request.getEndTime().isAfter(request.getStartTime())
                    && !request.getEndTime().equals(java.time.LocalTime.MIDNIGHT)) {
                throw new BadRequestException(ErrorCode.INVALID_TIME_RANGE);
            }
        }
        /*
         * (2026-12-05) 시각 없는 항목(DATE_ONLY)에 시각을 주면 그 시각으로 잡는다 — 이 이동으로 TIME_FIXED가 된다. 예전에는
         * "이동이 아니라 배치 형식 변경"이라며 막았는데(TASK_MUST_NOT_HAVE_TIME), 그러면 시각 없이 남은 조각("남은 분량")을
         * 시간표에 앉힐 길이 없다. 2026-12-02 상담의 "시간 미정인 거 실제 시간에 배치해줘"가 그래서 날짜만 옮기고 끝났다.
         */
        boolean attachTime = timeGiven && PlacementType.DATE_ONLY.equals(item.getPlacementType());
        boolean timed = attachTime || PlacementType.TIME_FIXED.equals(item.getPlacementType());

        LocalDateTime newStart = item.getScheduledStartAt();
        LocalDateTime newEnd = item.getScheduledEndAt();
        if (timed) {
            if (timeGiven) {
                newStart = LocalDateTime.of(toDate, request.getStartTime());
                // 끝이 시작보다 이르거나 같으면 자정을 넘긴 것이다(23:40~00:40) — 끝은 다음 날이다.
                newEnd = request.getEndTime().isAfter(request.getStartTime())
                        ? LocalDateTime.of(toDate, request.getEndTime())
                        : LocalDateTime.of(toDate.plusDays(1), request.getEndTime());
            } else {
                long dayDiff = java.time.temporal.ChronoUnit.DAYS.between(fromDate, toDate);
                newStart = item.getScheduledStartAt().plusDays(dayDiff);
                newEnd = item.getScheduledEndAt().plusDays(dayDiff);
            }
        }

        // move는 validatePlacement를 지나지 않으므로 여기서 같은 규칙을 건다.
        if (timed) {
            requireMinutePrecision(newStart, newEnd);
            if (!fitsOneSitting(toDate, newStart, newEnd)) {
                throw new BadRequestException(ErrorCode.INVALID_TIME_RANGE);
            }
        }

        boolean dateChanged = !toDate.equals(fromDate);
        boolean timeChanged = !Objects.equals(newStart, item.getScheduledStartAt())
                || !Objects.equals(newEnd, item.getScheduledEndAt());
        if (!dateChanged && !timeChanged) {
            throw new BadRequestException(ErrorCode.MOVE_TARGET_DATE_INVALID);
        }

        // 이동으로 구간이 달라지면 길이도 달라진다. 시각만 갱신하고 expected_minutes를 두면
        // 2시간짜리를 6시간으로 늘려도 120분으로 남는다 — 같은 UPDATE에서 함께 맞춘다.
        // 날짜만 옮기는 경우(구간 길이 동일)에는 계산 결과도 같으므로 아무것도 달라지지 않는다.
        // 시각을 붙이는 경우도 같다 — 길이는 새 구간이 정한다(41분짜리를 45분 칸에 놓으면 45분이 된다).
        Integer newExpectedMinutes = PlacementDuration.resolve(
                timed ? PlacementType.TIME_FIXED : item.getPlacementType(), newStart, newEnd, null);

        // 시각을 붙일 때는 배치 형식도 함께 바뀐다(DATE_ONLY → TIME_FIXED). 한 UPDATE에서 형식·시각·길이를 같이 맞춘다.
        int updated = attachTime
                ? executionItemMapper.applyTimeFixedPlacement(
                        userId, executionItemId, request.getVersion(), toDate, newStart, newEnd, newExpectedMinutes)
                : executionItemMapper.updateForMove(
                        executionItemId, userId, request.getVersion(), toDate, newStart, newEnd, newExpectedMinutes);
        if (updated != 1) {
            throw new ConflictException(ErrorCode.VERSION_CONFLICT);
        }

        Map<String, Object> beforeState = moveState(fromDate, item.getScheduledStartAt(), item.getScheduledEndAt());
        Map<String, Object> afterState = moveState(toDate, newStart, newEnd);
        if (attachTime) {
            // 이 이동이 배치 형식과 길이도 바꿨다는 것이 이력에 남아야 한다.
            beforeState.put("placementType", PlacementType.DATE_ONLY);
            beforeState.put("expectedMinutes", item.getExpectedMinutes());
            afterState.put("placementType", PlacementType.TIME_FIXED);
            afterState.put("expectedMinutes", newExpectedMinutes);
        }
        insertEvent(executionItemId, userId, ExecutionEventType.MOVED, ExecutionEventActorType.USER,
                request.getReason(),
                toJson(beforeState),
                toJson(afterState),
                item.getVersion(), item.getVersion() + 1);

        log.info("실행 조각 이동: executionItemId={}, {} {} -> {} {}",
                executionItemId, fromDate, item.getScheduledStartAt(), toDate, newStart);

        ExecutionItem movedItem = executionItemMapper.findByIdAndUserId(executionItemId, userId);
        ExecutionItemResponse response = ExecutionItemResponse.from(movedItem);
        response.setRelationIssues(relationIssuesAfterMove(userId, executionItemId, toDate, timed, newStart, newEnd,
                newExpectedMinutes));
        // (3단계) 일정 탭이 옮긴 항목을 응답으로 바꿔 넣으므로 관계 줄·표시도 함께 싣는다.
        attachRelations(userId, List.of(movedItem), List.of(response));
        return response;
    }

    /**
     * (2026-12-08) 사람이 옮긴 자리가 관계를 어기는가(설계 23번). 막지 않는다 — 화면이 "자료구조 시험(12/8 화 14:00) 뒤예요"를
     * 한 줄로 알려 준다. 시각이 없는 항목은 그날 안에서 가장 너그럽게 본다: 앞 관계는 그날 0시에 시작해도 늦는지, 뒤 관계는 그날 끝에
     * 마쳐도 이른지.
     */
    private List<com.jungwoo.project.memo.relation.RelationIssue> relationIssuesAfterMove(
            Long userId, Long itemId, LocalDate toDate, boolean timed, LocalDateTime start, LocalDateTime end,
            Integer minutes) {
        if (scheduleRelationService == null) {
            return List.of();
        }
        LocalDateTime checkStart = start;
        LocalDateTime checkEnd = end;
        if (!timed || start == null || end == null) {
            int length = minutes == null || minutes <= 0 ? 0 : minutes;
            checkEnd = toDate.atStartOfDay().plusMinutes(length);
            checkStart = toDate.plusDays(1).atStartOfDay().minusMinutes(length);
        }
        try {
            return scheduleRelationService.issuesFor(userId, itemId, checkStart, checkEnd, LocalDateTime.now());
        } catch (RuntimeException e) {
            // 안내를 못 만들어도 옮기기는 그대로 간다 — 사람이 옮기는 것은 막지 않는다(설계 23번 §정책).
            log.warn("옮긴 항목의 관계를 확인하지 못함: executionItemId={}, {}", itemId, e.getClass().getSimpleName());
            return List.of();
        }
    }

    /** MOVED 이벤트의 before/after. 같은 날 시각 이동도 무엇이 달라졌는지 남아야 한다. */
    private Map<String, Object> moveState(LocalDate date, LocalDateTime start, LocalDateTime end) {
        Map<String, Object> state = new LinkedHashMap<>();
        state.put("scheduledDate", date);
        state.put("scheduledStartAt", start);
        state.put("scheduledEndAt", end);
        return state;
    }

    // ===== 축소 =====

    @Transactional
    public ExecutionItemResponse reduce(Long executionItemId, Long userId, ExecutionItemReduceRequest request) {
        ExecutionItem item = findOwnedOrThrow(executionItemId, userId);
        requireVersion(item, request.getVersion());
        requireStatusIn(item, ExecutionStatus.PLANNED);

        if (request.getReducedTitle() == null && request.getExpectedMinutes() == null) {
            throw new BadRequestException(ErrorCode.INVALID_INPUT_VALUE);
        }

        boolean timeFixed = PlacementType.TIME_FIXED.equals(item.getPlacementType());

        /*
           줄이기는 실제로 줄일 때만 줄이기다.

           지금 길이가 어디 적혀 있는지는 배치 형식에 달렸다. TIME_FIXED는 시각이 진실이므로
           (PlacementDuration 참고) 구간에서 읽고, 시각이 없는 항목은 expectedMinutes가 곧
           길이다. 어느 쪽이든 "지금보다 짧게"라는 규칙은 같다 — 예전에는 이 검사가
           TIME_FIXED에만 있어서 DATE_ONLY 30분짜리에 90분을 보내면 늘어난 값이 REDUCED
           이벤트로 남았다.

           늘리는 것은 줄이기가 아니다. 그건 이동(move)이 할 일이라 여기서는 거부한다.

           TIME_FIXED는 길이만 바꾸면 구간과 어긋나므로 종료 시각도 함께 당긴다. 시작 시각은
           그대로 둔다 — 사용자가 줄이려는 것은 분량이지 언제 시작할지가 아니다.
         */
        Integer requestedMinutes = request.getExpectedMinutes();
        LocalDateTime newEnd = null;
        boolean minutesChanged = false;

        if (requestedMinutes != null) {
            // 삼항으로 쓰면 안 된다 — int 분기와 Integer 분기가 섞이면 양쪽이 int로 언박싱돼
            // expectedMinutes가 null일 때 아래 null 검사에 닿기도 전에 NPE가 난다.
            Integer currentMinutes;
            if (timeFixed) {
                currentMinutes = PlacementDuration.minutesBetween(
                        item.getScheduledStartAt(), item.getScheduledEndAt());
            } else {
                currentMinutes = item.getExpectedMinutes();
            }

            // 지금 길이를 모르면 무엇에 견줘 줄이는지도 알 수 없다. 그때는 제목만 줄일 수 있다.
            if (currentMinutes == null || requestedMinutes <= 0 || requestedMinutes >= currentMinutes) {
                throw new BadRequestException(ErrorCode.REDUCE_MUST_SHORTEN);
            }

            minutesChanged = true;
            if (timeFixed) {
                newEnd = PlacementDuration.shortenedEnd(item.getScheduledStartAt(), requestedMinutes);
            }
        }

        boolean titleChanged = request.getReducedTitle() != null
                && !Objects.equals(item.getTitle(), request.getReducedTitle());
        if (!titleChanged && !minutesChanged) {
            throw new BadRequestException(ErrorCode.EXECUTION_ITEM_NO_ACTUAL_CHANGE);
        }

        Map<String, Object> before = new LinkedHashMap<>();
        before.put("title", item.getTitle());
        before.put("expectedMinutes", item.getExpectedMinutes());
        if (timeFixed) {
            before.put("scheduledEndAt", item.getScheduledEndAt());
        }

        int updated = executionItemMapper.updateForReduce(
                executionItemId, userId, request.getVersion(),
                request.getReducedTitle(), request.getExpectedMinutes(), newEnd);
        if (updated != 1) {
            throw new ConflictException(ErrorCode.VERSION_CONFLICT);
        }

        Map<String, Object> after = new LinkedHashMap<>();
        after.put("title", request.getReducedTitle() != null ? request.getReducedTitle() : item.getTitle());
        after.put("expectedMinutes",
                request.getExpectedMinutes() != null ? request.getExpectedMinutes() : item.getExpectedMinutes());
        if (timeFixed) {
            // 제목만 바꾼 요청이면 newEnd가 null이다 — 그때는 기존 종료 시각이 그대로 남는다.
            after.put("scheduledEndAt", newEnd != null ? newEnd : item.getScheduledEndAt());
        }

        insertEvent(executionItemId, userId, ExecutionEventType.REDUCED, ExecutionEventActorType.USER,
                request.getReason(), toJson(before), toJson(after),
                item.getVersion(), item.getVersion() + 1);

        log.info("실행 조각 축소: executionItemId={}, userId={}", executionItemId, userId);

        return ExecutionItemResponse.from(executionItemMapper.findByIdAndUserId(executionItemId, userId));
    }

    // ===== 보류 =====

    @Transactional
    public ExecutionItemResponse hold(Long executionItemId, Long userId, ExecutionItemHoldRequest request) {
        ExecutionItem item = findOwnedOrThrow(executionItemId, userId);
        requireVersion(item, request.getVersion());
        requireStatusIn(item, ExecutionStatus.PLANNED);

        int updated = executionItemMapper.updateStatusWithVersion(
                executionItemId, userId, request.getVersion(), ExecutionStatus.HOLD);
        if (updated != 1) {
            throw new ConflictException(ErrorCode.VERSION_CONFLICT);
        }

        insertEvent(executionItemId, userId, ExecutionEventType.HOLD, ExecutionEventActorType.USER,
                request.getReason(),
                toJson(Map.of("status", ExecutionStatus.PLANNED)),
                toJson(Map.of("status", ExecutionStatus.HOLD)),
                item.getVersion(), item.getVersion() + 1);

        log.info("실행 조각 보류: executionItemId={}, userId={}", executionItemId, userId);

        return ExecutionItemResponse.from(executionItemMapper.findByIdAndUserId(executionItemId, userId));
    }

    // ===== 보류 해제(재개) =====

    @Transactional
    public ExecutionItemResponse resume(Long executionItemId, Long userId, ExecutionItemResumeRequest request) {
        ExecutionItem item = findOwnedOrThrow(executionItemId, userId);
        requireVersion(item, request.getVersion());
        requireStatusIn(item, ExecutionStatus.HOLD);

        int updated = executionItemMapper.updateStatusWithVersion(
                executionItemId, userId, request.getVersion(), ExecutionStatus.PLANNED);
        if (updated != 1) {
            throw new ConflictException(ErrorCode.VERSION_CONFLICT);
        }

        insertEvent(executionItemId, userId, ExecutionEventType.RESUMED, ExecutionEventActorType.USER,
                request.getReason(),
                toJson(Map.of("status", ExecutionStatus.HOLD)),
                toJson(Map.of("status", ExecutionStatus.PLANNED)),
                item.getVersion(), item.getVersion() + 1);

        log.info("실행 조각 보류 해제: executionItemId={}, userId={}", executionItemId, userId);

        return ExecutionItemResponse.from(executionItemMapper.findByIdAndUserId(executionItemId, userId));
    }

    // ===== 삭제 =====

    @Transactional
    public void delete(Long executionItemId, Long userId, Long version) {
        ExecutionItem item = findOwnedOrThrow(executionItemId, userId);
        requireVersion(item, version);

        int updated = executionItemMapper.softDeleteWithVersion(executionItemId, userId, version);
        if (updated != 1) {
            throw new ConflictException(ErrorCode.VERSION_CONFLICT);
        }

        insertEvent(executionItemId, userId, ExecutionEventType.DELETED, ExecutionEventActorType.USER,
                null,
                toJson(Map.of("isDeleted", false)),
                toJson(Map.of("isDeleted", true)),
                item.getVersion(), item.getVersion() + 1);

        log.info("실행 조각 삭제: executionItemId={}, userId={}", executionItemId, userId);
    }

    /**
     * 삭제 되돌리기 (Ctrl+Z).
     *
     * soft delete라 지운 행이 그대로 남아 있어서, 되살리는 데 필요한 정보가 이미 전부
     * execution_items에 있다. 삭제 이력을 따로 쌓지 않는 이유다.
     *
     * version을 그대로 요구한다. 지운 뒤 그 항목이 다른 경로로 또 바뀌었다면 되돌리기가
     * 무엇을 되살리는지 알 수 없으므로, 낙관적 락을 느슨하게 풀지 않는다.
     */
    @Transactional
    public ExecutionItemResponse restore(Long executionItemId, Long userId, Long version) {
        ExecutionItem item = executionItemMapper.findByIdAndUserIdIncludingDeleted(executionItemId, userId);
        if (item == null) {
            throw new NotFoundException(ErrorCode.EXECUTION_ITEM_NOT_FOUND);
        }
        requireVersion(item, version);

        int updated = executionItemMapper.restoreWithVersion(executionItemId, userId, version);
        if (updated != 1) {
            // 이미 살아 있거나(되돌릴 것이 없음) 그 사이에 버전이 어긋났다. 둘 다 사용자가
            // 할 수 있는 일은 같다 — 화면을 새로 읽는 것.
            throw new ConflictException(ErrorCode.VERSION_CONFLICT);
        }

        insertEvent(executionItemId, userId, ExecutionEventType.RESTORED, ExecutionEventActorType.USER,
                null,
                toJson(Map.of("isDeleted", true)),
                toJson(Map.of("isDeleted", false)),
                item.getVersion(), item.getVersion() + 1);

        log.info("실행 조각 삭제 되돌리기: executionItemId={}, userId={}", executionItemId, userId);

        return ExecutionItemResponse.from(executionItemMapper.findByIdAndUserId(executionItemId, userId));
    }

    // ===== AI 제안 적용 전용 =====

    /**
     * 해당 날짜에 이미 있는 항목 뒤로 이어 붙일 order_index 시작값.
     * AiProposalService.apply()가 묶음 안 항목들에 순서를 매기기 전에 한 번 호출한다.
     */
    @Transactional(readOnly = true)
    public int nextOrderIndexStart(Long userId, LocalDate date) {
        Integer max = executionItemMapper.findMaxOrderIndexByUserIdAndDate(userId, date);
        return max != null ? max + 1 : 0;
    }

    /**
     * AI 제안이 승인되어 execution_items에 생성될 때 쓰는 생성 경로.
     * AiProposalService.apply()의 트랜잭션 안에서 호출된다 (기본 전파: REQUIRED로 합류).
     *
     * placementType/scheduledStartAt/scheduledEndAt은 AI가 만들거나 사용자가 편집한 값을
     * 그대로 받는다 — DATE_ONLY로 무조건 덮어쓰지 않는다. 대신 execution_items의 배치
     * 무결성 조건(validatePlacement)을 그대로 통과해야 하고, 어기면 검증 오류로 막는다.
     *
     * actor_type은 USER로 남긴다 — origin_type=AI_GENERATED가 "무엇이 만들었는지"를 이미
     * 담고, actor_type은 "누가 이 이벤트를 일으켰는지"(즉 적용을 누른 사용자)를 뜻한다.
     */
    @Transactional
    public ExecutionItem createFromApprovedProposal(
            Long userId, String title, String description, LocalDate scheduledDate,
            Integer expectedMinutes, ExecutionPriority priority, int orderIndex, boolean modifiedAfterCreation,
            PlacementType placementType, LocalDateTime scheduledStartAt, LocalDateTime scheduledEndAt
    ) {
        validatePlacement(placementType, scheduledDate, scheduledStartAt, scheduledEndAt);

        // AI 경로도 같은 정책을 지난다 — 제안 payload에서 이미 계산해 오지만, 불변식을
        // 지키는 책임은 호출부가 아니라 이 경계에 있다.
        Integer resolvedMinutes = PlacementDuration.resolve(
                placementType, scheduledStartAt, scheduledEndAt, expectedMinutes);

        ExecutionItem item = ExecutionItem.builder()
                .userId(userId)
                .title(title)
                .description(description)
                .placementType(placementType)
                .scheduledDate(scheduledDate)
                .scheduledStartAt(scheduledStartAt)
                .scheduledEndAt(scheduledEndAt)
                .expectedMinutes(resolvedMinutes)
                .status(ExecutionStatus.PLANNED)
                .priority(priority)
                .orderIndex(orderIndex)
                .originType(ExecutionOriginType.AI_GENERATED)
                .modifiedAfterCreation(modifiedAfterCreation)
                .version(0L)
                .isDeleted(false)
                .build();

        executionItemMapper.insert(item);

        Map<String, Object> afterState = new LinkedHashMap<>();
        afterState.put("title", title);
        afterState.put("placementType", placementType);
        afterState.put("scheduledDate", scheduledDate);
        afterState.put("scheduledStartAt", scheduledStartAt);
        afterState.put("scheduledEndAt", scheduledEndAt);
        afterState.put("priority", priority);
        afterState.put("expectedMinutes", resolvedMinutes);

        insertEvent(item.getExecutionItemId(), userId, ExecutionEventType.CREATED,
                ExecutionEventActorType.USER, "AI 제안 적용", null, toJson(afterState), null, item.getVersion());

        return item;
    }

    /**
     * AI 제안을 적용한 직후, 생성된 실행 조각에 학습 항목(topic)을 연결한다. 실행 조각 쪽은
     * AiProposalService.apply()가 방금 만든 조각이라 존재 확인 없이 갱신한다.
     *
     * 학습 항목은 이 사용자 것인지 먼저 본다 — topicId는 모델 출력에서 올 수 있다. 없거나 남의 것이면
     * 연결만 건너뛰고 조각은 그대로 둔다(2026-11-11). 과목(linkCourse)과 달리 404로 적용 전체를
     * 실패시키지 않는 이유: 이 연결은 「이미 알아요」·진행 집계가 쓰는 부가 정보이고, 번호 하나가
     * 틀렸다고 사용자가 승인한 계획 적용 전체를 되돌릴 일은 아니다. 남의 단원을 가리키는 연결은
     * 남기지 않으므로 데이터는 틀어지지 않는다. 보관(ARCHIVED)된 항목은 막지 않는다 — 학습 구조 정리로
     * 보관되는 일이 있고, 그 사이 적용한 조각의 연결은 이력으로 의미가 있다.
     *
     * @return 연결했으면 true, 건너뛰었으면 false
     */
    @Transactional
    public boolean linkTopic(Long executionItemId, Long userId, Long topicId) {
        if (topicId == null) {
            return false;
        }
        if (courseTopicMapper.findByIdAndUserId(topicId, userId) == null) {
            log.warn("학습 항목 연결 건너뜀: topicId={}가 없거나 다른 사용자 것(userId={}, executionItemId={})",
                    topicId, userId, executionItemId);
            return false;
        }
        executionItemMapper.updateTopicId(executionItemId, userId, topicId);
        return true;
    }

    /**
     * 프로젝트 대화에서 만든 제안을 적용한 직후, 생성된 실행 조각에 그 프로젝트를 연결한다.
     * 실행 조각 쪽은 linkTopic과 같은 이유로 존재 확인 없이 갱신하지만, 과목은 사용자 소유인지
     * 먼저 본다 — 항목의 courseId는 모델 출력에서 올 수 있고, 남의 과목을 가리키면 그 과목의
     * "관련 실행"에 내 조각이 섞인다.
     */
    @Transactional
    public void linkCourse(Long executionItemId, Long userId, Long courseId) {
        requireOwnedCourse(userId, courseId);
        executionItemMapper.updateCourseId(executionItemId, userId, courseId);
    }

    /**
     * 요청이 지정한 과목이 이 사용자 것인지 확인한다. null은 "과목 없음"이라 그대로 통과한다.
     * 과목은 소프트 삭제가 없으므로(보관만 있다) 사용자 조건으로 찾으면 충분하다. 남의 과목과
     * 없는 과목을 구분하지 않고 같은 404로 돌려준다 — 다른 과목 서비스(CourseService.getOwned)와 같다.
     */
    private void requireOwnedCourse(Long userId, Long courseId) {
        if (courseId != null && courseMapper.findByIdAndUserId(courseId, userId) == null) {
            throw new NotFoundException(ErrorCode.COURSE_NOT_FOUND);
        }
    }

    /**
     * AI 조정 후보(줄이기/옮기기/빼기)가 가리킨 실행 조각이 실제로 조정 가능한지 확인한다.
     * 없거나 이미 결론이 난(PLANNED가 아닌) 항목이면 null을 반환한다 — 예외를 던지지 않는
     * 이유는 모델이 잘못 짚은 후보 하나 때문에 사용자의 요청 전체를 실패시키지 않기 위해서다.
     */
    @Transactional(readOnly = true)
    public ExecutionItem findOwnedForAdjustment(Long executionItemId, Long userId) {
        ExecutionItem item = executionItemMapper.findByIdAndUserId(executionItemId, userId);
        if (item == null || item.getStatus() != ExecutionStatus.PLANNED) {
            return null;
        }
        return item;
    }

    /** 프로젝트 화면의 "관련 실행". 지난 7일 ~ 앞으로 14일 + 날짜 미정 항목. */
    @Transactional(readOnly = true)
    public List<ExecutionItemResponse> getByCourse(Long userId, Long courseId, LocalDate today) {
        return executionItemMapper
                .findByUserIdAndCourseId(userId, courseId, today.minusDays(7), today.plusDays(14))
                .stream()
                .map(ExecutionItemResponse::from)
                .toList();
    }

    // ===== 일부 수행 =====

    /**
     * "일부만 했다"를 그대로 기록한다. 완료(DONE)로 올림하지도, 아무 일 없었던 것으로
     * 내림하지도 않는다 — 실제로 한 만큼이 PARTIAL 결과로 남는다.
     *
     * 남은 분량은 새 실행 조각으로 분리한다. execution_records는 원래부터 이 모양을 전제로
     * 설계돼 있다(chk_execution_records_remaining: PARTIAL이면 remaining_execution_item_id가
     * 반드시 있어야 한다) — "한 만큼"과 "남은 것"을 한 행에 뭉뚱그리지 않고, 남은 것은 다시
     * 옮기거나 줄일 수 있는 독립된 조각으로 둔다는 뜻이다.
     *
     * 남은 조각은 같은 날짜에 두고 시각은 비운다 — 언제 다시 할지는 사용자(또는 사용자가
     * 승인한 AI 제안)가 정할 일이므로 서버가 임의의 시각을 잡지 않는다.
     */
    @Transactional
    public ExecutionItemResponse recordPartial(Long executionItemId, Long userId, ExecutionItemPartialRequest request) {
        ExecutionItem item = findOwnedOrThrow(executionItemId, userId);
        requireVersion(item, request.getVersion());
        requireStatusIn(item, ExecutionStatus.PLANNED);

        int percent = request.getCompletionPercent() != null ? request.getCompletionPercent() : 50;
        if (percent < 1 || percent > 99) {
            throw new BadRequestException(ErrorCode.INVALID_INPUT_VALUE);
        }

        ExecutionItem remaining = createRemainderItem(item, userId, percent);

        ExecutionRecord partialRecord = ExecutionRecord.builder()
                .userId(userId)
                .executionItemId(executionItemId)
                .outcome(ExecutionRecordOutcome.PARTIAL)
                .actualMinutes(request.getActualMinutes())
                .completionPercent(percent)
                .note(request.getNote())
                .blockerKind(blockerKindOf(request.getBlockerKind()))
                .supportLevel(supportLevelOf(request.getSupportLevel()))
                .stuckStep(stuckStepOf(request.getStuckStep()))
                .remainingExecutionItemId(remaining.getExecutionItemId())
                .build();
        executionRecordMapper.insert(partialRecord);

        // 이 조각에 대한 이번 시도는 끝났다 — 남은 분량은 위에서 만든 새 조각이 들고 있다.
        int updated = executionItemMapper.updateStatusWithVersion(
                executionItemId, userId, request.getVersion(), ExecutionStatus.DONE);
        if (updated != 1) {
            throw new ConflictException(ErrorCode.VERSION_CONFLICT);
        }
        learningEvents.record(userId, partialRecord.getExecutionRecordId());
        insertEvent(executionItemId, userId, ExecutionEventType.REDUCED, ExecutionEventActorType.USER,
                "일부 수행: " + percent + "%",
                toJson(Map.of("status", item.getStatus())),
                toJson(Map.of("status", ExecutionStatus.DONE, "remainingExecutionItemId", remaining.getExecutionItemId())),
                item.getVersion(), item.getVersion() + 1);

        log.info("실행 조각 일부 수행 기록: executionItemId={}, userId={}, percent={}, remainingItemId={}",
                executionItemId, userId, percent, remaining.getExecutionItemId());

        return ExecutionItemResponse.from(executionItemMapper.findByIdAndUserId(executionItemId, userId));
    }

    /**
     * 남은 분량을 담은 새 조각. 원본과 같은 프로젝트/주제를 그대로 잇는다.
     *
     * 마감도 잇는다 — 절반만 한 조각의 나머지는 여전히 같은 수업 전에 끝나야 한다.
     * 여기서 비우면 "일부 수행"을 누른 순간 마감이 조용히 사라진다.
     */
    private ExecutionItem createRemainderItem(ExecutionItem source, Long userId, int donePercent) {
        Integer sourceMinutes = source.getExpectedMinutes();
        Integer remainingMinutes = sourceMinutes != null
                ? Math.max(5, (int) Math.round(sourceMinutes * (100 - donePercent) / 100.0))
                : null;

        ExecutionItem remaining = ExecutionItem.builder()
                .userId(userId)
                .topicId(source.getTopicId())
                .courseId(source.getCourseId())
                .sourceExecutionItemId(source.getExecutionItemId())
                .title(source.getTitle() + " (남은 분량)")
                .description(source.getDescription())
                /*
                 * 아직 날짜를 받지 못한(UNSCHEDULED) 계획 항목에도 "일부 했어요"를 기록할 수 있다 — 기간 계획을 확정한 직후가
                 * 그렇다. 그때 남은 분량을 DATE_ONLY로 만들면 날짜가 없어 배치 제약(chk_execution_items_placement)에 걸려
                 * 기록 자체가 500으로 실패했다(2026-09-19 실호출 s6). 원본이 날짜 미정이면 남은 분량도 같은 계획 기간의 날짜 미정이다.
                 */
                .placementType(source.getScheduledDate() == null ? PlacementType.UNSCHEDULED : PlacementType.DATE_ONLY)
                .scheduledDate(source.getScheduledDate())
                .planningStartDate(source.getScheduledDate() == null ? source.getPlanningStartDate() : null)
                .planningEndDate(source.getScheduledDate() == null ? source.getPlanningEndDate() : null)
                .deadlineAt(source.getDeadlineAt())
                .expectedMinutes(remainingMinutes)
                .status(ExecutionStatus.PLANNED)
                .priority(source.getPriority())
                .orderIndex(nextOrderIndexStart(userId, source.getScheduledDate()))
                .originType(ExecutionOriginType.MANUAL)
                .modifiedAfterCreation(false)
                .version(0L)
                .isDeleted(false)
                .build();
        executionItemMapper.insert(remaining);
        // (2026-12-08) 관계도 잇는다 — 남은 분량도 같은 시험 전에 끝나야 한다(설계 23번).
        if (scheduleRelationService != null) {
            scheduleRelationService.copy(userId, source.getExecutionItemId(), remaining.getExecutionItemId());
        }

        insertEvent(remaining.getExecutionItemId(), userId, ExecutionEventType.CREATED,
                ExecutionEventActorType.USER, "일부 수행 후 남은 분량", null,
                toJson(Map.of("title", remaining.getTitle(), "expectedMinutes",
                        remainingMinutes != null ? remainingMinutes : 0)),
                null, remaining.getVersion());

        return remaining;
    }

    // ===== 공통 =====

    private ExecutionItem findOwnedOrThrow(Long executionItemId, Long userId) {
        ExecutionItem item = executionItemMapper.findByIdAndUserId(executionItemId, userId);
        if (item == null) {
            throw new NotFoundException(ErrorCode.EXECUTION_ITEM_NOT_FOUND);
        }
        return item;
    }

    private void requireVersion(ExecutionItem item, Long expectedVersion) {
        if (!Objects.equals(item.getVersion(), expectedVersion)) {
            throw new ConflictException(ErrorCode.VERSION_CONFLICT);
        }
    }

    private void requireStatusIn(ExecutionItem item, ExecutionStatus... allowed) {
        for (ExecutionStatus status : allowed) {
            if (status.equals(item.getStatus())) {
                return;
            }
        }
        throw new ConflictException(ErrorCode.INVALID_STATUS_TRANSITION);
    }

    private PlacementType derivePlacementType(java.time.LocalDateTime start, java.time.LocalDateTime end) {
        if (start != null && end != null) {
            return PlacementType.TIME_FIXED;
        }
        return PlacementType.DATE_ONLY;
    }

    private void validatePlacement(
            PlacementType placementType,
            LocalDate scheduledDate,
            java.time.LocalDateTime start,
            java.time.LocalDateTime end
    ) {
        if ((start == null) != (end == null)) {
            throw new BadRequestException(ErrorCode.PARTIAL_TIME_RANGE);
        }

        if (PlacementType.TIME_FIXED.equals(placementType)) {
            if (start == null || end == null) {
                throw new BadRequestException(ErrorCode.TIME_FIXED_REQUIRES_TIME);
            }
            if (!end.isAfter(start)) {
                throw new BadRequestException(ErrorCode.INVALID_TIME_RANGE);
            }
            requireMinutePrecision(start, end);
            if (!fitsOneSitting(scheduledDate, start, end)) {
                throw new BadRequestException(ErrorCode.INVALID_INPUT_VALUE);
            }
        } else if (PlacementType.DATE_ONLY.equals(placementType)) {
            if (start != null || end != null) {
                throw new BadRequestException(ErrorCode.TASK_MUST_NOT_HAVE_TIME);
            }
            if (scheduledDate == null) {
                throw new BadRequestException(ErrorCode.MISSING_INPUT_VALUE);
            }
        }
    }

    /**
     * 시각이 정해진 항목 하나가 "한 번 앉아서 하는 것"으로 맞는가: 시작은 그 날짜, 끝은 시작보다 뒤, 길이는 24시간 이하.
     *
     * <p>(2026-11-29) 예전에는 하루 안(끝은 다음 날 00:00 정각까지)만 허용하고, 자정을 넘는 부분은 배치가 다음 날 항목으로
     * 나눴다. 계획 AI가 시각을 정하면서 23:40~00:40 같은 항목이 그대로 오자 확정이 "입력값이 올바르지 않습니다"로 통째로
     * 거절됐다(초안 4475). 이제 자정을 넘어도 한 항목으로 둔다 — 날짜(scheduled_date)는 시작한 날이다.
     */
    public static boolean fitsOneSitting(LocalDate scheduledDate, LocalDateTime start, LocalDateTime end) {
        return scheduledDate != null && start != null && end != null
                && scheduledDate.equals(start.toLocalDate())
                && end.isAfter(start)
                && !end.isAfter(start.plusHours(24));
    }

    /**
     * TIME_FIXED 시각은 분 단위여야 한다.
     *
     * end &gt; start만으로는 부족하다 — 09:00:30~09:01:00은 그 검사를 통과하지만 길이가 0분으로
     * 잘리고, 0은 chk_execution_items_expected_minutes에 걸려 저장이 터진다. 400으로 먼저
     * 막아 500이 나가지 않게 한다.
     */
    private void requireMinutePrecision(java.time.LocalDateTime start, java.time.LocalDateTime end) {
        if (!PlacementDuration.isMinutePrecision(start) || !PlacementDuration.isMinutePrecision(end)) {
            throw new BadRequestException(ErrorCode.INVALID_TIME_RANGE);
        }
    }

    private void insertEvent(
            Long executionItemId, Long userId, ExecutionEventType eventType, ExecutionEventActorType actorType,
            String reason, String beforeState, String afterState, Long beforeVersion, Long afterVersion
    ) {
        executionItemEventMapper.insert(ExecutionItemEvent.builder()
                .userId(userId)
                .executionItemId(executionItemId)
                .eventType(eventType)
                .actorType(actorType)
                .reason(reason)
                .beforeState(beforeState)
                .afterState(afterState)
                .beforeVersion(beforeVersion)
                .afterVersion(afterVersion)
                .build());
    }

    private String toJson(Map<String, Object> value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception e) {
            log.warn("이벤트 상태 JSON 직렬화 실패", e);
            return null;
        }
    }
}
