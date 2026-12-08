package com.jungwoo.project.memo.scheduling.service;

import com.jungwoo.project.memo.ai.AiProposalItemMapper;
import com.jungwoo.project.memo.ai.AiProposalMapper;
import com.jungwoo.project.memo.ai.domain.AiProposal;
import com.jungwoo.project.memo.ai.domain.AiProposalItem;
import com.jungwoo.project.memo.ai.domain.AiProposalItemStatus;
import com.jungwoo.project.memo.ai.domain.AiProposalItemType;
import com.jungwoo.project.memo.ai.domain.AiProposalStatus;
import com.jungwoo.project.memo.ai.domain.AiProposalTargetScope;
import com.jungwoo.project.memo.common.exception.ErrorCode;
import com.jungwoo.project.memo.common.exception.NotFoundException;
import com.jungwoo.project.memo.commitment.CommitmentService;
import com.jungwoo.project.memo.commitment.domain.Commitment;
import com.jungwoo.project.memo.execution.ExecutionItemMapper;
import com.jungwoo.project.memo.routine.RoutineOccurrenceService;
import com.jungwoo.project.memo.execution.domain.PlacementType;
import com.jungwoo.project.memo.scheduling.SchedulePreviewMapper;
import com.jungwoo.project.memo.scheduling.dto.SchedulePreviewRequest;
import com.jungwoo.project.memo.scheduling.dto.SchedulePreviewResponse;
import com.jungwoo.project.memo.scheduling.solver.SchedulingSolverService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import com.jungwoo.project.memo.scheduling.domain.BusyWindow;
import com.jungwoo.project.memo.scheduling.dto.UnplacedItemDto;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * SchedulePreviewService는 AiConsultationClient/AiConversationService를 의존성으로 갖지
 * 않는다 — 이 클래스가 컴파일된다는 사실 자체가 "재계산이 OpenAI를 호출하지 않는다"는 계약을
 * 구조적으로 보장한다. Clock을 2026-08-10(월) 09:00 Asia/Seoul로 고정해 날짜 관련 검증이
 * 실행 시각에 흔들리지 않게 한다.
 */
@ExtendWith(MockitoExtension.class)
class SchedulePreviewServiceTest {

    private static final Long USER_ID = 1L;
    private static final Long OTHER_USER_ID = 2L;
    private static final Long PROPOSAL_ID = 100L;
    private static final Clock FIXED_CLOCK = Clock.fixed(Instant.parse("2026-08-10T00:00:00Z"), ZoneOffset.UTC);
    private static final LocalDate TODAY = LocalDate.of(2026, 8, 10);

    @Mock
    private AiProposalMapper aiProposalMapper;
    @Mock
    private AiProposalItemMapper aiProposalItemMapper;
    @Mock
    private SchedulePreviewMapper schedulePreviewMapper;
    @Mock
    private ExecutionItemMapper executionItemMapper;
    @Mock
    private RoutineOccurrenceService routineOccurrenceService;
    @Mock
    private CommitmentService commitmentService;

    private SchedulePreviewService service;

    @BeforeEach
    void setUp() {
        AvailabilityEstimateService availabilityEstimateService =
                new AvailabilityEstimateService(
                        executionItemMapper, routineOccurrenceService, commitmentService, FIXED_CLOCK);
        SchedulingSolverService solverService = new SchedulingSolverService(3);
        service = new SchedulePreviewService(
                aiProposalMapper, aiProposalItemMapper, schedulePreviewMapper,
                availabilityEstimateService, solverService, FIXED_CLOCK);
    }

    private AiProposal proposal() {
        return AiProposal.builder()
                .proposalId(PROPOSAL_ID).userId(USER_ID)
                .status(AiProposalStatus.PROPOSED)
                .targetScope(AiProposalTargetScope.TODAY)
                .unavailableWindows(null)
                .build();
    }

    private AiProposalItem proposalItem(long id, String title, int expectedMinutes, String priority,
                                         LocalDate deadlineDate) {
        String json = """
                {"title":"%s","description":null,"expectedMinutes":%d,"priority":"%s",
                "targetDate":"2026-08-10","placementType":"UNSCHEDULED",
                "scheduledStartAt":null,"scheduledEndAt":null,
                "earliestStartDate":null,"deadlineDate":%s}
                """.formatted(title, expectedMinutes, priority,
                deadlineDate != null ? "\"" + deadlineDate + "\"" : "null");
        return AiProposalItem.builder()
                .proposalItemId(id).proposalId(PROPOSAL_ID).userId(USER_ID)
                .itemType(AiProposalItemType.EXECUTION_ITEM)
                .originalPayload(json)
                .status(AiProposalItemStatus.PROPOSED)
                .build();
    }

    /** 계획 AI가 시각을 정한 후보(2026-11-28). */
    private AiProposalItem suggestedItem(long id, String title, int minutes, String suggestedStartAt, String why) {
        String json = """
                {"title":"%s","description":null,"expectedMinutes":%d,"priority":"SHOULD",
                "targetDate":"2026-08-10","placementType":"UNSCHEDULED",
                "scheduledStartAt":null,"scheduledEndAt":null,
                "earliestStartDate":"2026-08-10","deadlineDate":"2026-08-20",
                "suggestedStartAt":"%s","timeReason":"%s"}
                """.formatted(title, minutes, suggestedStartAt, why);
        return AiProposalItem.builder()
                .proposalItemId(id).proposalId(PROPOSAL_ID).userId(USER_ID)
                .itemType(AiProposalItemType.EXECUTION_ITEM)
                .originalPayload(json)
                .status(AiProposalItemStatus.PROPOSED)
                .build();
    }

    /*
     * (2026-11-29) 예전에는 걸린 AI 시각을 배치기가 다른 자리로 옮겼다. 이제 옮기지 않고 이유를 붙여 못 넣은 항목으로 둔다 —
     * 모델이 정한 "언제"를 서버가 몰래 바꾸지 않고, 사용자가 고른다.
     */
    @Test
    void AI가_정한_시각은_검사를_통과하면_그대로_쓰고_겹치면_옮기지_않고_못_넣은_항목으로_둔다() {
        when(aiProposalMapper.findByIdAndUserIdForUpdate(PROPOSAL_ID, USER_ID)).thenReturn(proposal());
        // 화 19:00~20:00 약속. AI가 그 시각에 놓은 항목은 걸리고, 수 20:00 항목은 통과한다.
        when(commitmentService.findOverlapping(any(), any(), any()))
                .thenReturn(List.of(Commitment.builder()
                        .commitmentId(71L).userId(USER_ID).title("약속")
                        .startAt(TODAY.plusDays(1).atTime(19, 0)).endAt(TODAY.plusDays(1).atTime(20, 0))
                        .build()));
        when(aiProposalItemMapper.findByProposalIdAndUserId(PROPOSAL_ID, USER_ID)).thenReturn(List.of(
                suggestedItem(1L, "수 저녁 회상", 50, "2026-08-12T20:00:00", "수업 끝난 날 저녁"),
                suggestedItem(2L, "약속과 겹침", 40, "2026-08-11T19:15:00", "?"),
                suggestedItem(3L, "같은 자리 두 번째", 30, "2026-08-12T20:10:00", "?")));
        when(executionItemMapper.findTimeFixedByUserIdAndDateRange(any(), any(), any())).thenReturn(List.of());

        SchedulePreviewResponse response = service.computePreview(USER_ID, PROPOSAL_ID,
                SchedulePreviewRequest.builder().horizonStart(TODAY).horizonEnd(TODAY.plusDays(6)).build());

        var byId = new java.util.HashMap<Long, com.jungwoo.project.memo.scheduling.dto.PlacedItemDto>();
        response.getPlacedItems().forEach(p -> byId.put(p.getProposalItemId(), p));
        assertThat(byId.get(1L).getScheduledStartAt()).isEqualTo(java.time.LocalDateTime.of(2026, 8, 12, 20, 0));
        assertThat(byId.get(1L).getScheduledEndAt()).isEqualTo(java.time.LocalDateTime.of(2026, 8, 12, 20, 50));
        assertThat(byId.get(1L).getReason()).isEqualTo("수업 끝난 날 저녁");
        // 약속과 겹친 항목, 이미 놓인 항목과 겹친 항목은 옮기지 않고 못 넣은 항목으로 남는다
        assertThat(byId).containsOnlyKeys(1L);
        assertThat(response.getUnplacedItems()).extracting(UnplacedItemDto::getProposalItemId).containsExactly(2L, 3L);
        assertThat(response.getUnplacedItems()).allSatisfy(u -> assertThat(u.getReason()).contains("다른 일정과 겹침"));
        assertThat(response.getUnplacedItems().get(0).getReason()).contains("8/11 19:15");
    }

    /*
     * (2026-11-29) 대화 2182: 22시쯤 "1시까지" 공부하겠다고 했는데, 자정을 넘긴 AI 시각이 계획 끝날(오늘) 뒤라 "미리보기 범위 밖",
     * 빈 시간 창(09:00~24:00) 밖이라 "빈 시간 밖"으로 걸려 배치기가 옮겼다. 이제 창·계획 끝날은 보지 않는다.
     */
    @Test
    void 자정을_넘긴_AI_시각은_빈_시간_창_밖이고_계획_끝날_뒤여도_그대로_쓴다() {
        AiProposal plan = proposal();
        plan.setPlanStartDate(TODAY);
        plan.setPlanEndDate(TODAY);
        when(aiProposalMapper.findByIdAndUserIdForUpdate(PROPOSAL_ID, USER_ID)).thenReturn(plan);
        when(aiProposalItemMapper.findByProposalIdAndUserId(PROPOSAL_ID, USER_ID)).thenReturn(List.of(
                suggestedItem(1L, "자정 넘어 마무리", 40, "2026-08-11T00:20:00", "1시까지 하겠다고 함")));
        when(executionItemMapper.findTimeFixedByUserIdAndDateRange(any(), any(), any())).thenReturn(List.of());

        SchedulePreviewResponse response = service.computePreview(USER_ID, PROPOSAL_ID, SchedulePreviewRequest.builder().build());

        assertThat(response.getHorizonEnd()).isEqualTo(TODAY);
        assertThat(response.getAvailabilityWindows()).noneSatisfy(w ->
                assertThat(w.getEndAt()).isAfter(java.time.LocalDateTime.of(2026, 8, 11, 0, 20)));
        assertThat(response.getUnplacedItems()).isEmpty();
        assertThat(response.getPlacedItems()).singleElement().satisfies(p -> {
            assertThat(p.getScheduledStartAt()).isEqualTo(java.time.LocalDateTime.of(2026, 8, 11, 0, 20));
            assertThat(p.getScheduledEndAt()).isEqualTo(java.time.LocalDateTime.of(2026, 8, 11, 1, 0));
        });
    }

    @Test
    void AI가_시각을_정한_초안은_7일을_넘어도_계획_기간_끝까지_본다() {
        AiProposal plan = proposal();
        plan.setPlanStartDate(TODAY);
        plan.setPlanEndDate(TODAY.plusDays(8));
        when(aiProposalMapper.findByIdAndUserIdForUpdate(PROPOSAL_ID, USER_ID)).thenReturn(plan);
        when(aiProposalItemMapper.findByProposalIdAndUserId(PROPOSAL_ID, USER_ID)).thenReturn(List.of(
                suggestedItem(1L, "9일째 오전 정리", 60, "2026-08-18T10:00:00", "기간 마지막 날 오전")));
        when(executionItemMapper.findTimeFixedByUserIdAndDateRange(any(), any(), any())).thenReturn(List.of());

        SchedulePreviewResponse response = service.computePreview(USER_ID, PROPOSAL_ID, SchedulePreviewRequest.builder().build());

        assertThat(response.getUnplacedItems()).isEmpty();
        assertThat(response.getPlacedItems()).singleElement()
                .satisfies(p -> assertThat(p.getScheduledStartAt()).isEqualTo(java.time.LocalDateTime.of(2026, 8, 18, 10, 0)));
    }

    /*
     * (2026-11-29) 예전에는 "미리보기 범위 밖"·"빈 시간 밖"도 검사했다. 이제 길이·지금·31일 상한·겹침·확정된 마감만 본다.
     * (2026-12-08, 설계 23번 1-1) "지금+30분 안"도 버렸는데, AI가 본 지금과 서버가 다시 잰 지금이 몇 분 달라 오늘 밤 첫 항목이
     * 빠졌다(12/7 19:50 → 20:20). 이제 이미 지난 시각만 거른다. 30분 여유는 AI 쪽 권고로 남는다.
     */
    @Test
    void AI_시각_검사는_길이_지난_시각_31일_겹침_마감만_본다() {
        var now = java.time.LocalDateTime.of(2026, 8, 10, 18, 23);
        List<BusyWindow> busy = List.of(new BusyWindow(java.time.LocalDateTime.of(2026, 8, 10, 21, 0),
                java.time.LocalDateTime.of(2026, 8, 10, 22, 0), "약속"));
        java.util.function.BiFunction<Integer, Integer, String> check = (h, m) -> SchedulePreviewService.suggestedSlotProblem(
                java.time.LocalDateTime.of(2026, 8, 10, h, m), java.time.LocalDateTime.of(2026, 8, 10, h, m).plusMinutes(45),
                now, TODAY, busy, null);

        assertThat(check.apply(19, 0)).isNull();
        assertThat(check.apply(18, 30)).as("지금+30분 안이어도 지나지 않았으면 받는다").isNull();
        assertThat(check.apply(18, 23)).as("지금과 같은 시각은 받는다").isNull();
        assertThat(check.apply(18, 0)).isEqualTo("이미 지난 시각");
        assertThat(check.apply(20, 30)).isEqualTo("다른 일정과 겹침");
        assertThat(check.apply(23, 30)).isNull(); // 자정을 넘겨도(빈 시간 창 밖) 막지 않는다
        assertThat(SchedulePreviewService.suggestedSlotProblem(java.time.LocalDateTime.of(2026, 8, 12, 19, 0),
                java.time.LocalDateTime.of(2026, 8, 12, 19, 45), now, TODAY, busy, null)).isNull();
        assertThat(SchedulePreviewService.suggestedSlotProblem(java.time.LocalDateTime.of(2026, 9, 10, 19, 0),
                java.time.LocalDateTime.of(2026, 9, 10, 19, 45), now, TODAY, busy, null)).isEqualTo("31일 범위 밖");
        assertThat(SchedulePreviewService.suggestedSlotProblem(java.time.LocalDateTime.of(2026, 8, 10, 19, 0),
                java.time.LocalDateTime.of(2026, 8, 10, 19, 45), now, TODAY, busy,
                java.time.LocalDateTime.of(2026, 8, 10, 19, 30))).isEqualTo("마감 뒤");
        assertThat(SchedulePreviewService.suggestedSlotProblem(java.time.LocalDateTime.of(2026, 8, 10, 19, 0),
                java.time.LocalDateTime.of(2026, 8, 10, 19, 0), now, TODAY, busy, null)).isEqualTo("시간 길이가 없음");
    }

    /** 관계를 가진 후보(2026-12-08, 설계 23번). 대상은 반복 일정 3번의 그 회차, 스냅숏 시각은 시작~끝. */
    private AiProposalItem relatedItem(long id, String title, int minutes, String suggestedStartAt, String kind,
                                       String targetStart, String targetEnd, String label) {
        String json = """
                {"title":"%s","description":null,"expectedMinutes":%d,"priority":"SHOULD",
                "targetDate":"2026-08-10","placementType":"UNSCHEDULED",
                "scheduledStartAt":null,"scheduledEndAt":null,
                "earliestStartDate":"2026-08-10","deadlineDate":"2026-08-16",
                "suggestedStartAt":"%s","timeReason":"이유",
                "relations":[{"kind":"%s","targetType":"ROUTINE","routineId":3,"sourceDate":"%s",
                "targetStartAt":"%s","targetEndAt":"%s","targetTitle":"자료구조","label":"%s","basis":"PLAN_AI"}]}
                """.formatted(title, minutes, suggestedStartAt, kind, targetStart.substring(0, 10), targetStart, targetEnd,
                label);
        return AiProposalItem.builder()
                .proposalItemId(id).proposalId(PROPOSAL_ID).userId(USER_ID)
                .itemType(AiProposalItemType.EXECUTION_ITEM)
                .originalPayload(json)
                .status(AiProposalItemStatus.PROPOSED)
                .build();
    }

    /*
     * (2026-12-08, 설계 23번) AI가 건 관계를 어기는 시각은 옮기지 않고 못 넣은 항목으로 두고, 이유에 관계 이름을 쓴다 —
     * "시험 전에 보려던 것"이 시험 뒤에 조용히 들어가지 않게.
     */
    @Test
    void AI가_정한_시각이_관계를_어기면_관계_이름을_붙여_못_넣은_항목으로_둔다() {
        when(aiProposalMapper.findByIdAndUserIdForUpdate(PROPOSAL_ID, USER_ID)).thenReturn(proposal());
        when(aiProposalItemMapper.findByProposalIdAndUserId(PROPOSAL_ID, USER_ID)).thenReturn(List.of(
                relatedItem(1L, "시험 뒤에 놓인 총정리", 60, "2026-08-12T20:00:00", "BEFORE",
                        "2026-08-12T14:00:00", "2026-08-12T17:00:00", "자료구조 시험"),
                relatedItem(2L, "시험 전 개념", 60, "2026-08-11T20:00:00", "BEFORE",
                        "2026-08-12T14:00:00", "2026-08-12T17:00:00", "자료구조 시험"),
                relatedItem(3L, "수업 중에 놓인 복습", 60, "2026-08-12T15:00:00", "AFTER",
                        "2026-08-12T14:00:00", "2026-08-12T17:00:00", "자료구조 수업")));
        when(executionItemMapper.findTimeFixedByUserIdAndDateRange(any(), any(), any())).thenReturn(List.of());

        SchedulePreviewResponse response = service.computePreview(USER_ID, PROPOSAL_ID,
                SchedulePreviewRequest.builder().horizonStart(TODAY).horizonEnd(TODAY.plusDays(6)).build());

        assertThat(response.getPlacedItems()).extracting(com.jungwoo.project.memo.scheduling.dto.PlacedItemDto::getProposalItemId)
                .containsExactly(2L);
        var reasons = new java.util.HashMap<Long, String>();
        response.getUnplacedItems().forEach(u -> reasons.put(u.getProposalItemId(), u.getReason()));
        assertThat(reasons).containsOnlyKeys(1L, 3L);
        assertThat(reasons.get(1L)).isEqualTo("AI가 정한 시각(8/12 20:00)에 두면 자료구조 시험(8/12 수 14:00)보다 늦게 끝나서 넣지 않았어요");
        assertThat(reasons.get(3L)).isEqualTo("AI가 정한 시각(8/12 15:00)에 두면 자료구조 수업(8/12 수 14:00~17:00)이 끝나기 전에 시작해서 넣지 않았어요");
    }

    /** 시각을 정하지 않은 후보의 payload(배치기가 자리를 찾는다). */
    private AiProposalItem unsuggestedItem(long id, String title, int minutes, String extraJson) {
        String json = """
                {"title":"%s","description":null,"expectedMinutes":%d,"priority":"SHOULD",
                "targetDate":"2026-08-12","placementType":"UNSCHEDULED",
                "scheduledStartAt":null,"scheduledEndAt":null,%s}
                """.formatted(title, minutes, extraJson);
        return AiProposalItem.builder()
                .proposalItemId(id).proposalId(PROPOSAL_ID).userId(USER_ID)
                .itemType(AiProposalItemType.EXECUTION_ITEM)
                .originalPayload(json)
                .status(AiProposalItemStatus.PROPOSED)
                .build();
    }

    /* (2026-12-08, Codex 리뷰) 뒤 관계 때문에 자리가 없을 때도 이유에 그 관계 이름을 쓴다 — 예전에는 앞 관계만 봐서 "부족함"만 남았다. */
    @Test
    void 뒤_관계_때문에_자리가_없으면_그_관계_이름을_이유로_쓴다() {
        when(aiProposalMapper.findByIdAndUserIdForUpdate(PROPOSAL_ID, USER_ID)).thenReturn(proposal());
        when(aiProposalItemMapper.findByProposalIdAndUserId(PROPOSAL_ID, USER_ID)).thenReturn(List.of(
                unsuggestedItem(1L, "기간 뒤 수업의 복습", 60, """
                        "earliestStartDate":"2026-08-10","deadlineDate":"2026-08-16",
                        "relations":[{"kind":"AFTER","targetType":"ROUTINE","routineId":3,"sourceDate":"2026-08-17",
                        "targetStartAt":"2026-08-17T14:00:00","targetEndAt":"2026-08-17T17:00:00","targetTitle":"자료구조",
                        "label":"자료구조 수업","basis":"PLAN_AI"}]""")));
        when(executionItemMapper.findTimeFixedByUserIdAndDateRange(any(), any(), any())).thenReturn(List.of());

        SchedulePreviewResponse response = service.computePreview(USER_ID, PROPOSAL_ID,
                SchedulePreviewRequest.builder().horizonStart(TODAY).horizonEnd(TODAY.plusDays(6)).build());

        assertThat(response.getPlacedItems()).isEmpty();
        assertThat(response.getUnplacedItems()).singleElement().satisfies(u -> assertThat(u.getReason())
                .isEqualTo("자료구조 수업(8/17 월 14:00~17:00) 뒤에 넣을 시간이 부족함"));
    }

    /*
     * (2026-12-08, Codex 리뷰) 예전 초안(relations 없음)의 "다음 수업(8/12 14:00) 전" 마감은 확정 때 앞 관계로 옮겨진다. 미리보기가
     * 날짜(8/13 0시)로만 보고 14:00 뒤에 놓으면 확정 뒤 관계와 어긋나므로, 배치기 경로도 그 시각을 마감으로 쓴다.
     */
    @Test
    void 예전_초안의_수업_전_마감은_배치기_경로에서도_그_시각까지다() {
        when(aiProposalMapper.findByIdAndUserIdForUpdate(PROPOSAL_ID, USER_ID)).thenReturn(proposal());
        // 8/12 00:00~13:30을 막는다. 14:00 전에는 30분만 남아 60분 항목은 들어갈 수 없다 — 14:00 뒤에는 자리가 넉넉하다.
        when(commitmentService.findOverlapping(any(), any(), any()))
                .thenReturn(List.of(Commitment.builder()
                        .commitmentId(72L).userId(USER_ID).title("오전 내내")
                        .startAt(TODAY.plusDays(2).atTime(0, 0)).endAt(TODAY.plusDays(2).atTime(13, 30))
                        .build()));
        when(aiProposalItemMapper.findByProposalIdAndUserId(PROPOSAL_ID, USER_ID)).thenReturn(List.of(
                unsuggestedItem(1L, "수업 전 예습", 60, """
                        "earliestStartDate":"2026-08-12","deadlineDate":"2026-08-12",
                        "deadlineAt":"2026-08-12T14:00:00","deadlineSource":"CLASS\"""")));
        when(executionItemMapper.findTimeFixedByUserIdAndDateRange(any(), any(), any())).thenReturn(List.of());

        SchedulePreviewResponse response = service.computePreview(USER_ID, PROPOSAL_ID,
                SchedulePreviewRequest.builder().horizonStart(TODAY.plusDays(2)).horizonEnd(TODAY.plusDays(4)).build());

        assertThat(response.getPlacedItems()).as("수업(14:00) 뒤에 놓지 않는다").isEmpty();
        assertThat(response.getUnplacedItems()).extracting(UnplacedItemDto::getProposalItemId).containsExactly(1L);
    }

    @Test
    void computePreview_deniesAccess_whenProposalNotOwnedByCurrentUser() {
        // 계산 경로는 제안 행을 잠그고 읽는다(같은 초안의 동시 미리보기를 직렬화하기 위해).
        when(aiProposalMapper.findByIdAndUserIdForUpdate(PROPOSAL_ID, OTHER_USER_ID)).thenReturn(null);

        assertThatThrownBy(() -> service.computePreview(OTHER_USER_ID, PROPOSAL_ID, SchedulePreviewRequest.builder().build()))
                .isInstanceOfSatisfying(NotFoundException.class,
                        ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.AI_PROPOSAL_NOT_FOUND));

        verify(schedulePreviewMapper, never()).insert(any());
    }

    @Test
    void getStoredPreview_deniesAccess_whenProposalNotOwnedByCurrentUser() {
        when(aiProposalMapper.findByIdAndUserId(PROPOSAL_ID, OTHER_USER_ID)).thenReturn(null);

        assertThatThrownBy(() -> service.getStoredPreview(OTHER_USER_ID, PROPOSAL_ID))
                .isInstanceOfSatisfying(NotFoundException.class,
                        ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.AI_PROPOSAL_NOT_FOUND));
    }

    @Test
    void placesAllCandidates_whenPlentyOfAvailableTime() {
        when(aiProposalMapper.findByIdAndUserIdForUpdate(PROPOSAL_ID, USER_ID)).thenReturn(proposal());
        when(aiProposalItemMapper.findByProposalIdAndUserId(PROPOSAL_ID, USER_ID)).thenReturn(List.of(
                proposalItem(1L, "강의 1", 30, "MUST", null),
                proposalItem(2L, "강의 2", 30, "SHOULD", null)
        ));
        when(executionItemMapper.findTimeFixedByUserIdAndDateRange(any(), any(), any())).thenReturn(List.of());

        SchedulePreviewResponse response = service.computePreview(USER_ID, PROPOSAL_ID,
                SchedulePreviewRequest.builder().horizonStart(TODAY).horizonEnd(TODAY.plusDays(6)).build());

        assertThat(response.getUnplacedItems()).isEmpty();
        assertThat(response.getPlacedItems()).hasSize(2);
        assertThat(response.getPlacedItems()).allSatisfy(p -> {
            assertThat(p.getPlacementType()).isEqualTo(PlacementType.TIME_FIXED);
            assertThat(p.getScheduledStartAt()).isAfterOrEqualTo(java.time.LocalDateTime.of(2026, 8, 10, 9, 0));
        });
        verify(schedulePreviewMapper, times(1)).insert(any());
    }

    @Test
    void leavesLowerPriorityUnplaced_whenNotEnoughAvailableTime() {
        when(aiProposalMapper.findByIdAndUserIdForUpdate(PROPOSAL_ID, USER_ID)).thenReturn(proposal());

        // 하루 안에만 배치 가능하도록 짧은 horizon(오늘 하루)을 쓰고, 그날 20:00까지를 근무로
        // 막아 남는 시간을 3시간으로 만든다. 부족한 상태를 기본 창 크기에 기대지 않고 여기서
        // 직접 만든다 — 기본 창은 정책이라 바뀔 수 있고, 이 테스트가 확인하려는 것은
        // "시간이 모자라면 우선순위가 낮은 것이 미배치로 남는다"이지 창의 크기가 아니다.
        when(commitmentService.findOverlapping(USER_ID, TODAY, TODAY))
                .thenReturn(List.of(Commitment.builder()
                        .commitmentId(70L).userId(USER_ID).title("근무")
                        .startAt(TODAY.atTime(9, 0)).endAt(TODAY.atTime(20, 0))
                        .build()));

        List<AiProposalItem> items = new ArrayList<>();
        items.add(proposalItem(1L, "A(MUST)", 90, "MUST", null));
        items.add(proposalItem(2L, "B(MUST)", 90, "MUST", null));
        items.add(proposalItem(3L, "C(OPTIONAL)", 90, "OPTIONAL", null));
        items.add(proposalItem(4L, "D(OPTIONAL)", 90, "OPTIONAL", null));
        when(aiProposalItemMapper.findByProposalIdAndUserId(PROPOSAL_ID, USER_ID)).thenReturn(items);
        when(executionItemMapper.findTimeFixedByUserIdAndDateRange(any(), any(), any())).thenReturn(List.of());

        SchedulePreviewResponse response = service.computePreview(USER_ID, PROPOSAL_ID,
                SchedulePreviewRequest.builder().horizonStart(TODAY).horizonEnd(TODAY).build());

        // 3시간(180분) 창에는 90분짜리 2개까지만 겹치지 않게 들어간다 - 최소 2개는 미배치.
        assertThat(response.getUnplacedItems().size()).isGreaterThanOrEqualTo(2);
        // 오류가 아니라 정해진 사유로 남는다.
        assertThat(response.getUnplacedItems()).allSatisfy(u -> assertThat(u.getReason()).isNotBlank());
        // MUST 항목이 OPTIONAL보다 우선 배치된다.
        List<Long> placedIds = response.getPlacedItems().stream().map(p -> p.getProposalItemId()).toList();
        assertThat(placedIds).contains(1L, 2L);
    }

    // (2026-11-29) 초안에 고정한 말한 시간 조건(14~15시)으로 빈 시간을 다시 계산하던 검사는, 미리보기가 시간 조건을 보지 않게 되어 지웠다.

    // (2026-11-29) 말한 범위(22~02시)로 배치기 후보를 새벽까지 늘리던 검사는 지웠다 — 자정 넘은 시각은 이제 계획 AI가 정하고 그대로 쓴다(위 테스트).

    @Test
    void 말한_시간_범위가_없어도_계획_기간_밖_다음_날에_놓지_않는다() {
        // 2026-11-18 실사용: "하루 180분"(분량만) 오늘 하루 계획에서 5개 중 2개가 다음 날에 놓였다.
        // 오늘 20:00까지를 근무로 막아 남는 시간을 4시간으로 만든다 — 90분짜리 3개는 15분 여유를 두고는 다 못 들어간다.
        AiProposal plan = proposal();
        plan.setPlanStartDate(TODAY);
        plan.setPlanEndDate(TODAY);
        when(aiProposalMapper.findByIdAndUserIdForUpdate(PROPOSAL_ID, USER_ID)).thenReturn(plan);
        when(commitmentService.findOverlapping(any(), any(), any()))
                .thenReturn(List.of(Commitment.builder()
                        .commitmentId(70L).userId(USER_ID).title("근무")
                        .startAt(TODAY.atTime(9, 0)).endAt(TODAY.atTime(20, 0))
                        .build()));
        when(aiProposalItemMapper.findByProposalIdAndUserId(PROPOSAL_ID, USER_ID)).thenReturn(List.of(
                proposalItem(1L, "A", 90, "MUST", null), proposalItem(2L, "B", 90, "SHOULD", null),
                proposalItem(3L, "C", 90, "SHOULD", null), proposalItem(4L, "D", 90, "OPTIONAL", null)));
        when(executionItemMapper.findTimeFixedByUserIdAndDateRange(any(), any(), any())).thenReturn(List.of());

        SchedulePreviewResponse response = service.computePreview(USER_ID, PROPOSAL_ID, SchedulePreviewRequest.builder().build());

        assertThat(response.getHorizonEnd()).isEqualTo(TODAY);
        assertThat(response.getPlacedItems()).isNotEmpty()
                .allSatisfy(p -> assertThat(p.getScheduledDate()).isEqualTo(TODAY));
        assertThat(response.getUnplacedItems()).isNotEmpty();

        // 처리 힌트: 기간 뒤 가장 가까운 빈 시간(같은 길이, 서로 겹치지 않음)과 길이.
        List<UnplacedItemDto> unplaced = response.getUnplacedItems();
        assertThat(unplaced).allSatisfy(u -> {
            assertThat(u.getExpectedMinutes()).isEqualTo(90);
            assertThat(u.getNextSlotStartAt()).isNotNull();
            assertThat(u.getNextSlotStartAt().toLocalDate()).isAfter(TODAY);
            assertThat(java.time.Duration.between(u.getNextSlotStartAt(), u.getNextSlotEndAt()).toMinutes()).isEqualTo(90);
        });
        for (int i = 0; i < unplaced.size(); i++) {
            for (int j = i + 1; j < unplaced.size(); j++) {
                UnplacedItemDto a = unplaced.get(i);
                UnplacedItemDto b = unplaced.get(j);
                assertThat(a.getNextSlotStartAt().isBefore(b.getNextSlotEndAt())
                        && b.getNextSlotStartAt().isBefore(a.getNextSlotEndAt())).as("다음 빈 시간끼리 겹치지 않는다").isFalse();
            }
        }
    }

    @Test
    void 줄여_넣기_힌트는_기간_안_남은_빈_시간에서_가장_긴_길이다() {
        java.time.LocalDateTime now = TODAY.atTime(9, 0);
        List<com.jungwoo.project.memo.scheduling.domain.AvailabilityWindow> inside = List.of(
                new com.jungwoo.project.memo.scheduling.domain.AvailabilityWindow(TODAY.atTime(20, 0), TODAY.atTime(23, 0),
                        null, null, null));
        // 20:00~21:30은 이미 놓인 항목이다 → 남은 빈 시간은 21:30~23:00(90분).
        List<BusyWindow> occupied = new ArrayList<>(List.of(new BusyWindow(TODAY.atTime(20, 0), TODAY.atTime(21, 30), "A")));
        List<UnplacedItemDto> hinted = service.withHints(List.of(
                        UnplacedItemDto.builder().proposalItemId(2L).title("B").expectedMinutes(120).build(),
                        UnplacedItemDto.builder().proposalItemId(3L).title("C").expectedMinutes(120).build()),
                inside, occupied, List.of(), now);

        assertThat(hinted.get(0).getFitMinutes()).isEqualTo(90);
        assertThat(hinted.get(0).getFitStartAt()).isEqualTo(TODAY.atTime(21, 30));
        // 첫 항목이 그 자리를 가져가면 둘째에게 권할 15분 이상 자리는 없다.
        assertThat(hinted.get(1).getFitMinutes()).isNull();
        assertThat(hinted).allSatisfy(h -> assertThat(h.getNextSlotStartAt()).isNull());
    }

    @Test
    void 미래에_시작하는_계획은_시작일_전에_놓지_않는다() {
        AiProposal plan = proposal();
        plan.setPlanStartDate(TODAY.plusDays(2));
        plan.setPlanEndDate(TODAY.plusDays(3));
        when(aiProposalMapper.findByIdAndUserIdForUpdate(PROPOSAL_ID, USER_ID)).thenReturn(plan);
        when(aiProposalItemMapper.findByProposalIdAndUserId(PROPOSAL_ID, USER_ID)).thenReturn(List.of(
                proposalItem(1L, "A", 60, "MUST", null), proposalItem(2L, "B", 60, "SHOULD", null)));
        when(executionItemMapper.findTimeFixedByUserIdAndDateRange(any(), any(), any())).thenReturn(List.of());

        SchedulePreviewResponse response = service.computePreview(USER_ID, PROPOSAL_ID, SchedulePreviewRequest.builder().build());

        assertThat(response.getHorizonStart()).isEqualTo(TODAY.plusDays(2));
        assertThat(response.getHorizonEnd()).isEqualTo(TODAY.plusDays(3));
        assertThat(response.getPlacedItems()).isNotEmpty().allSatisfy(p -> assertThat(p.getScheduledDate())
                .isBetween(TODAY.plusDays(2), TODAY.plusDays(3)));
    }

    @Test
    void doesNotPlaceEitherItem_whenDeadlineIsInThePast() {
        when(aiProposalMapper.findByIdAndUserIdForUpdate(PROPOSAL_ID, USER_ID)).thenReturn(proposal());
        when(aiProposalItemMapper.findByProposalIdAndUserId(PROPOSAL_ID, USER_ID))
                .thenReturn(List.of(proposalItem(1L, "마감 지난 후보", 30, "MUST", TODAY.minusDays(1))));
        when(executionItemMapper.findTimeFixedByUserIdAndDateRange(any(), any(), any())).thenReturn(List.of());

        SchedulePreviewResponse response = service.computePreview(USER_ID, PROPOSAL_ID,
                SchedulePreviewRequest.builder().horizonStart(TODAY).horizonEnd(TODAY.plusDays(6)).build());

        assertThat(response.getPlacedItems()).isEmpty();
        assertThat(response.getUnplacedItems()).hasSize(1);
    }

    @Test
    void restoresStoredPreview_afterRecompute() {
        when(aiProposalMapper.findByIdAndUserIdForUpdate(PROPOSAL_ID, USER_ID)).thenReturn(proposal());
        when(aiProposalItemMapper.findByProposalIdAndUserId(PROPOSAL_ID, USER_ID))
                .thenReturn(List.of(proposalItem(1L, "강의", 30, "SHOULD", null)));
        when(executionItemMapper.findTimeFixedByUserIdAndDateRange(any(), any(), any())).thenReturn(List.of());

        service.computePreview(USER_ID, PROPOSAL_ID,
                SchedulePreviewRequest.builder().horizonStart(TODAY).horizonEnd(TODAY.plusDays(6)).build());

        verify(schedulePreviewMapper).insert(any());
        // update 경로(이미 존재)도 별도로 확인 — findByProposalIdAndUserId가 null이 아니면 update를 쓴다.
        when(schedulePreviewMapper.findByProposalIdAndUserId(PROPOSAL_ID, USER_ID))
                .thenReturn(com.jungwoo.project.memo.scheduling.domain.AiProposalSchedulePreview.builder()
                        .schedulePreviewId(1L).proposalId(PROPOSAL_ID).userId(USER_ID).build());

        service.computePreview(USER_ID, PROPOSAL_ID,
                SchedulePreviewRequest.builder().horizonStart(TODAY).horizonEnd(TODAY.plusDays(6)).build());

        verify(schedulePreviewMapper, times(1)).update(any());
    }
}
