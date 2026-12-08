package com.jungwoo.project.memo.relation;

import com.jungwoo.project.memo.assignment.CourseAssignmentMapper;
import com.jungwoo.project.memo.assignment.domain.AssignmentConfirmStatus;
import com.jungwoo.project.memo.assignment.domain.CourseAssignment;
import com.jungwoo.project.memo.commitment.CommitmentMapper;
import com.jungwoo.project.memo.commitment.domain.Commitment;
import com.jungwoo.project.memo.execution.ExecutionItemMapper;
import com.jungwoo.project.memo.execution.domain.ExecutionItem;
import com.jungwoo.project.memo.execution.domain.ExecutionStatus;
import com.jungwoo.project.memo.relation.domain.ScheduleRelation;
import com.jungwoo.project.memo.routine.RoutineExceptionMapper;
import com.jungwoo.project.memo.routine.RoutineReader;
import com.jungwoo.project.memo.routine.domain.Routine;
import com.jungwoo.project.memo.routine.domain.RoutineException;
import com.jungwoo.project.memo.routine.domain.RoutineExceptionType;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 관계를 저장하고 대상을 지금 다시 읽는 규칙(설계 23번, 2026-12-08).
 *
 * <p>실제 사례: 12/7 계획에서 AI가 "자료구조 공부"를 12/8 화 14:00~17:00 자료구조 수업(=시험) 전으로 걸었다. 그 수업 회차가
 * 옮겨지면 새 시각을, 휴강(SKIP)이면 "없어짐"을 돌려줘야 배치와 옮긴 뒤 안내가 맞는 말을 한다.
 */
@ExtendWith(MockitoExtension.class)
class ScheduleRelationServiceTest {

    private static final Long USER = 7L;
    private static final LocalDate TUE = LocalDate.of(2026, 12, 8);
    private static final LocalDateTime NOW = LocalDateTime.of(2026, 12, 7, 20, 0);

    @Mock
    private ScheduleRelationMapper relationMapper;
    @Mock
    private RoutineReader routineReader;
    @Mock
    private RoutineExceptionMapper routineExceptionMapper;
    @Mock
    private CommitmentMapper commitmentMapper;
    @Mock
    private CourseAssignmentMapper assignmentMapper;
    @Mock
    private ExecutionItemMapper executionItemMapper;

    private ScheduleRelationService service;

    @BeforeEach
    void setUp() {
        service = new ScheduleRelationService(relationMapper, routineReader, routineExceptionMapper, commitmentMapper,
                assignmentMapper, executionItemMapper);
    }

    // ===== 대상 다시 읽기 =====

    @Test
    void 반복_일정_회차는_원래_날짜로_찾고_예외가_없으면_그날_수업_시각이다() {
        when(routineReader.findOneWithWeekdays(USER, 3L)).thenReturn(dataStructures());

        ResolvedRelation r = service.resolve(USER, List.of(exam(RelationKind.BEFORE))).get(0);

        assertThat(r.state()).isEqualTo(RelationState.RESOLVED);
        assertThat(r.startAt()).isEqualTo(TUE.atTime(14, 0));
        assertThat(r.endAt()).isEqualTo(TUE.atTime(17, 0));
        assertThat(r.bound()).as("앞 관계의 경계는 대상 시작").isEqualTo(TUE.atTime(14, 0));
    }

    @Test
    void 회차가_옮겨졌으면_옮긴_날짜와_시각을_쓰고_시각이_비었으면_원래_시각을_쓴다() {
        when(routineReader.findOneWithWeekdays(USER, 3L)).thenReturn(dataStructures());
        when(routineExceptionMapper.findByRoutineIdAndDate(3L, TUE)).thenReturn(RoutineException.builder()
                .routineId(3L).exceptionDate(TUE).type(RoutineExceptionType.MOVED)
                .movedDate(TUE.plusDays(1)).movedStartTime(LocalTime.of(10, 0)).build());

        ResolvedRelation r = service.resolve(USER, List.of(exam(RelationKind.AFTER))).get(0);

        assertThat(r.startAt()).isEqualTo(TUE.plusDays(1).atTime(10, 0));
        assertThat(r.endAt()).isEqualTo(TUE.plusDays(1).atTime(17, 0));
        assertThat(r.bound()).as("뒤 관계의 경계는 대상 끝").isEqualTo(TUE.plusDays(1).atTime(17, 0));
    }

    @Test
    void 휴강_지운_일정_요일이_바뀐_일정_남의_일정은_없어진_것으로_본다() {
        // 휴강(SKIP)
        when(routineReader.findOneWithWeekdays(USER, 3L)).thenReturn(dataStructures());
        when(routineExceptionMapper.findByRoutineIdAndDate(3L, TUE)).thenReturn(RoutineException.builder()
                .routineId(3L).exceptionDate(TUE).type(RoutineExceptionType.SKIP).build());
        assertThat(service.resolve(USER, List.of(exam(RelationKind.BEFORE))).get(0).state()).isEqualTo(RelationState.MISSING);

        // 지운 일정 — 예외는 보지 않는다
        Routine deleted = dataStructures();
        deleted.setDeleted(true);
        when(routineReader.findOneWithWeekdays(USER, 3L)).thenReturn(deleted);
        assertThat(service.resolve(USER, List.of(exam(RelationKind.BEFORE))).get(0).state()).isEqualTo(RelationState.MISSING);

        // 요일이 바뀌어 그날 수업이 없다
        Routine moved = dataStructures();
        moved.setDaysOfWeek(new LinkedHashSet<>(Set.of(DayOfWeek.WEDNESDAY)));
        when(routineReader.findOneWithWeekdays(USER, 3L)).thenReturn(moved);
        when(routineExceptionMapper.findByRoutineIdAndDate(3L, TUE)).thenReturn(null);
        assertThat(service.resolve(USER, List.of(exam(RelationKind.BEFORE))).get(0).state()).isEqualTo(RelationState.MISSING);

        // 다른 사용자의 일정 id(조회가 userId로 걸러 null)
        when(routineReader.findOneWithWeekdays(USER, 3L)).thenReturn(null);
        assertThat(service.resolve(USER, List.of(exam(RelationKind.BEFORE))).get(0).state()).isEqualTo(RelationState.MISSING);
    }

    @Test
    void 끝이_시작보다_이르면_다음_날_끝이다() {
        Routine night = dataStructures();
        night.setStartTime(LocalTime.of(17, 0));
        night.setEndTime(LocalTime.of(2, 0));
        when(routineReader.findOneWithWeekdays(USER, 3L)).thenReturn(night);

        ResolvedRelation r = service.resolve(USER, List.of(exam(RelationKind.AFTER))).get(0);

        assertThat(r.endAt()).isEqualTo(TUE.plusDays(1).atTime(2, 0));
    }

    @Test
    void 약속_과제_항목_그냥_시각을_다시_읽는다() {
        PlanRelation meetup = keyed(RelationTargetType.COMMITMENT, 5L);
        PlanRelation assignment = keyed(RelationTargetType.ASSIGNMENT, 9L);
        PlanRelation dateOnly = keyed(RelationTargetType.ASSIGNMENT, 10L);
        PlanRelation block = keyed(RelationTargetType.ITEM, 11L);
        PlanRelation time = PlanRelation.time(RelationKind.BEFORE, TUE.atTime(18, 0), "발표", RelationBasis.PLAN_AI);
        when(commitmentMapper.findByIdAndUserId(5L, USER)).thenReturn(Commitment.builder().commitmentId(5L)
                .startAt(TUE.atTime(19, 0)).endAt(TUE.atTime(21, 0)).isDeleted(false).build());
        when(assignmentMapper.findByIdAndUserId(9L, USER)).thenReturn(CourseAssignment.builder().assignmentId(9L)
                .confirmStatus(AssignmentConfirmStatus.CONFIRMED).dueAt(TUE.atTime(23, 59)).build());
        when(assignmentMapper.findByIdAndUserId(10L, USER)).thenReturn(CourseAssignment.builder().assignmentId(10L)
                .confirmStatus(AssignmentConfirmStatus.CONFIRMED).dueDate(TUE).build());
        when(executionItemMapper.findByIdAndUserId(11L, USER)).thenReturn(ExecutionItem.builder().executionItemId(11L)
                .status(ExecutionStatus.PLANNED).isDeleted(false)
                .scheduledStartAt(TUE.atTime(9, 0)).scheduledEndAt(TUE.atTime(10, 0)).build());

        List<ResolvedRelation> out = service.resolve(USER, List.of(meetup, assignment, dateOnly, block, time));

        assertThat(out).allSatisfy(r -> assertThat(r.state()).isEqualTo(RelationState.RESOLVED));
        assertThat(out.get(0).startAt()).isEqualTo(TUE.atTime(19, 0));
        assertThat(out.get(0).endAt()).isEqualTo(TUE.atTime(21, 0));
        assertThat(out.get(1).startAt()).isEqualTo(TUE.atTime(23, 59));
        assertThat(out.get(2).startAt()).as("날짜만 있는 과제 마감은 그다음 날 0시").isEqualTo(TUE.plusDays(1).atStartOfDay());
        assertThat(out.get(3).startAt()).isEqualTo(TUE.atTime(9, 0));
        assertThat(out.get(4).startAt()).isEqualTo(TUE.atTime(18, 0));
    }

    @Test
    void 지운_약속_과제가_아닌_줄_취소한_항목은_없어진_것으로_본다() {
        when(commitmentMapper.findByIdAndUserId(5L, USER)).thenReturn(Commitment.builder().commitmentId(5L)
                .startAt(TUE.atTime(19, 0)).endAt(TUE.atTime(21, 0)).isDeleted(true).build());
        when(assignmentMapper.findByIdAndUserId(9L, USER)).thenReturn(CourseAssignment.builder().assignmentId(9L)
                .confirmStatus(AssignmentConfirmStatus.NOT_ASSIGNMENT).dueAt(TUE.atTime(23, 59)).build());
        when(executionItemMapper.findByIdAndUserId(11L, USER)).thenReturn(ExecutionItem.builder().executionItemId(11L)
                .status(ExecutionStatus.CANCELLED).isDeleted(false)
                .scheduledStartAt(TUE.atTime(9, 0)).scheduledEndAt(TUE.atTime(10, 0)).build());

        List<ResolvedRelation> out = service.resolve(USER, List.of(keyed(RelationTargetType.COMMITMENT, 5L),
                keyed(RelationTargetType.ASSIGNMENT, 9L), keyed(RelationTargetType.ITEM, 11L)));

        assertThat(out).allSatisfy(r -> {
            assertThat(r.state()).isEqualTo(RelationState.MISSING);
            assertThat(r.bound()).as("없어진 대상은 경계가 없다").isNull();
        });
    }

    @Test
    void 같은_요청_안에서는_같은_대상을_한_번만_읽는다() {
        when(routineReader.findOneWithWeekdays(USER, 3L)).thenReturn(dataStructures());

        service.resolve(USER, List.of(exam(RelationKind.BEFORE), exam(RelationKind.AFTER)));

        verify(routineReader, times(1)).findOneWithWeekdays(USER, 3L);
        verify(routineExceptionMapper, times(1)).findByRoutineIdAndDate(3L, TUE);
    }

    // ===== 경계와 어긋남(정적) =====

    @Test
    void 자동_배치_경계는_앞_관계의_가장_이른_시작과_뒤_관계의_가장_늦은_끝이다() {
        ResolvedRelation examBefore = found(exam(RelationKind.BEFORE), TUE.atTime(14, 0), TUE.atTime(17, 0));
        ResolvedRelation laterBefore = found(PlanRelation.time(RelationKind.BEFORE, TUE.plusDays(2).atTime(9, 0), "발표",
                RelationBasis.PLAN_AI), TUE.plusDays(2).atTime(9, 0), TUE.plusDays(2).atTime(9, 0));
        ResolvedRelation classAfter = found(exam(RelationKind.AFTER), TUE.minusDays(1).atTime(14, 0), TUE.minusDays(1).atTime(17, 0));
        ResolvedRelation gone = new ResolvedRelation(null, keyed(RelationTargetType.COMMITMENT, 5L), RelationState.MISSING, null, null);

        ScheduleRelationService.Bounds b = ScheduleRelationService.bounds(List.of(laterBefore, examBefore, classAfter, gone));

        assertThat(b.latestEnd()).isEqualTo(TUE.atTime(14, 0));
        assertThat(b.latestEndBy()).isSameAs(examBefore);
        assertThat(b.earliestStart()).isEqualTo(TUE.minusDays(1).atTime(17, 0));
        assertThat(b.earliestStartBy()).isSameAs(classAfter);
        assertThat(ScheduleRelationService.bounds(List.of(gone)).any()).as("없어진 대상만 있으면 경계가 없다").isFalse();
    }

    @Test
    void 앞_관계를_넘기면_늦다고_뒤_관계보다_이르면_이르다고_말하고_딱_맞으면_괜찮다() {
        ResolvedRelation before = found(exam(RelationKind.BEFORE), TUE.atTime(14, 0), TUE.atTime(17, 0));
        ResolvedRelation after = found(exam(RelationKind.AFTER).withSnapshot(TUE.atTime(14, 0), TUE.atTime(17, 0)),
                TUE.atTime(14, 0), TUE.atTime(17, 0));

        List<RelationIssue> late = ScheduleRelationService.check(List.of(before), TUE.atTime(15, 0), TUE.atTime(16, 0), NOW);
        assertThat(late).singleElement().satisfies(i -> {
            assertThat(i.code()).isEqualTo(RelationIssue.LATE);
            assertThat(i.message()).isEqualTo("자료구조 시험(12/8 화 14:00) 뒤예요");
            assertThat(i.targetAt()).isEqualTo(TUE.atTime(14, 0));
        });
        assertThat(ScheduleRelationService.check(List.of(before), TUE.atTime(13, 0), TUE.atTime(14, 0), NOW))
                .as("시험 시작에 딱 맞춰 끝나면 괜찮다").isEmpty();

        List<RelationIssue> early = ScheduleRelationService.check(List.of(after), TUE.atTime(16, 0), TUE.atTime(17, 0), NOW);
        assertThat(early).singleElement().satisfies(i -> {
            assertThat(i.code()).isEqualTo(RelationIssue.EARLY);
            assertThat(i.message()).isEqualTo("자료구조 시험(12/8 화 14:00~17:00)이 끝나기 전이에요");
        });
        assertThat(ScheduleRelationService.check(List.of(after), TUE.atTime(17, 0), TUE.atTime(18, 0), NOW)).isEmpty();
    }

    @Test
    void 이미_지난_시험은_말하지_않고_없어진_대상은_저장_당시_시각이_오기_전에만_말한다() {
        ResolvedRelation before = found(exam(RelationKind.BEFORE), TUE.atTime(14, 0), TUE.atTime(17, 0));
        LocalDateTime afterExam = TUE.atTime(18, 0);
        assertThat(ScheduleRelationService.check(List.of(before), TUE.atTime(19, 0), TUE.atTime(20, 0), afterExam))
                .as("시험이 끝난 뒤 '시험 뒤예요'는 쓸모가 없다").isEmpty();

        ResolvedRelation gone = new ResolvedRelation(1L, exam(RelationKind.BEFORE), RelationState.MISSING, null, null);
        assertThat(ScheduleRelationService.check(List.of(gone), TUE.atTime(9, 0), TUE.atTime(10, 0), NOW))
                .singleElement().satisfies(i -> {
                    assertThat(i.code()).isEqualTo(RelationIssue.MISSING);
                    assertThat(i.message()).isEqualTo("연결된 일정(자료구조 시험)이 없어졌어요");
                });
        assertThat(ScheduleRelationService.check(List.of(gone), TUE.atTime(19, 0), TUE.atTime(20, 0), afterExam)).isEmpty();
    }

    // ===== 저장 =====

    @Test
    void 저장은_모양이_틀린_것_자기_자신_같은_대상을_빼고_항목당_넷까지() {
        when(relationMapper.insertIgnore(any())).thenReturn(1);
        List<PlanRelation> input = new ArrayList<>();
        input.add(new PlanRelation(null, RelationTargetType.TIME, null, null, null, null, null, TUE.atTime(9, 0), null,
                null, null, RelationBasis.PLAN_AI)); // 종류 없음
        input.add(new PlanRelation(RelationKind.BEFORE, RelationTargetType.TIME, 3L, null, null, null, null,
                TUE.atTime(9, 0), null, null, null, RelationBasis.PLAN_AI)); // 그냥 시각인데 일정 id
        input.add(keyed(RelationTargetType.ITEM, 42L)); // 자기 자신
        input.add(exam(RelationKind.BEFORE));
        input.add(exam(RelationKind.BEFORE)); // 같은 대상
        input.add(exam(RelationKind.AFTER)); // 같은 대상이라도 뒤 관계는 다른 관계
        input.add(keyed(RelationTargetType.COMMITMENT, 5L));
        input.add(keyed(RelationTargetType.ASSIGNMENT, 9L));
        input.add(keyed(RelationTargetType.ASSIGNMENT, 10L)); // 다섯 번째 — 버린다

        int saved = service.saveForItem(USER, 42L, input, 900L);

        ArgumentCaptor<ScheduleRelation> rows = ArgumentCaptor.forClass(ScheduleRelation.class);
        verify(relationMapper, times(4)).insertIgnore(rows.capture());
        assertThat(saved).isEqualTo(4);
        assertThat(rows.getAllValues()).extracting(ScheduleRelation::getTargetKey)
                .containsExactly("ROUTINE:3:2026-12-08", "ROUTINE:3:2026-12-08", "COMMITMENT:5", "ASSIGNMENT:9");
        assertThat(rows.getAllValues()).allSatisfy(row -> {
            assertThat(row.getUserId()).isEqualTo(USER);
            assertThat(row.getExecutionItemId()).isEqualTo(42L);
            assertThat(row.getPlanVersionId()).isEqualTo(900L);
        });
    }

    @Test
    void 이름은_60자_원래_제목은_100자에서_자른다() {
        when(relationMapper.insertIgnore(any())).thenReturn(1);
        PlanRelation longOne = new PlanRelation(RelationKind.BEFORE, RelationTargetType.COMMITMENT, null, null, 5L, null,
                null, TUE.atTime(9, 0), TUE.atTime(10, 0), "가".repeat(150), "나".repeat(80), RelationBasis.PLAN_AI);

        service.saveForItem(USER, 1L, List.of(longOne), null);

        ArgumentCaptor<ScheduleRelation> row = ArgumentCaptor.forClass(ScheduleRelation.class);
        verify(relationMapper).insertIgnore(row.capture());
        assertThat(row.getValue().getTargetTitle()).hasSize(100);
        assertThat(row.getValue().getLabel()).hasSize(PlanRelation.MAX_LABEL);
    }

    @Test
    void 남은_분량_항목으로_관계를_복사하고_자기_자신에게는_복사하지_않는다() {
        when(relationMapper.copyToItem(USER, 1L, 2L)).thenReturn(2);

        assertThat(service.copy(USER, 1L, 2L)).isEqualTo(2);
        assertThat(service.copy(USER, 1L, 1L)).isZero();
        verify(relationMapper, never()).copyToItem(eq(USER), eq(1L), eq(1L));
    }

    // ===== 상담·재계획 맥락 메모 =====

    @Test
    void 맥락_메모는_아직_오지_않은_관계만_이어_적는다() {
        PlanRelation past = PlanRelation.time(RelationKind.BEFORE, NOW.minusDays(1), "지난 발표", RelationBasis.PLAN_AI);
        PlanRelation presentation = PlanRelation.time(RelationKind.BEFORE, TUE.plusDays(1).atTime(18, 0), null, RelationBasis.PLAN_AI);
        when(relationMapper.findByItemIds(USER, List.of(1L, 2L))).thenReturn(List.of(
                ScheduleRelation.of(USER, 1L, exam(RelationKind.BEFORE), null),
                ScheduleRelation.of(USER, 1L, presentation, null),
                ScheduleRelation.of(USER, 2L, past, null)));
        when(routineReader.findOneWithWeekdays(USER, 3L)).thenReturn(dataStructures());

        Map<Long, String> notes = service.notesForItems(USER, List.of(1L, 2L), NOW);

        assertThat(notes).containsOnlyKeys(1L);
        assertThat(notes.get(1L)).isEqualTo("자료구조 시험(12/8 화 14:00) 전 · 12/9 수 18:00 전");
    }

    @Test
    void 관계가_없으면_대상을_읽지_않는다() {
        when(relationMapper.findByItemIds(anyLong(), any())).thenReturn(List.of());

        assertThat(service.notesForItems(USER, List.of(1L), NOW)).isEmpty();
        assertThat(service.issuesFor(USER, 1L, TUE.atTime(9, 0), TUE.atTime(10, 0), NOW)).isEmpty();
        verifyNoInteractions(routineReader, commitmentMapper, assignmentMapper, executionItemMapper);
    }

    // ===== 문장 =====

    @Test
    void 문장은_0시를_전날_24시로_적고_뒤_관계는_시작부터_끝까지_적는다() {
        assertThat(RelationText.when(TUE.plusDays(1).atStartOfDay())).isEqualTo("12/8 화 24:00");
        assertThat(RelationText.line(PlanRelation.time(RelationKind.BEFORE, TUE.plusDays(1).atStartOfDay(), "과제 2",
                RelationBasis.PLAN_AI))).isEqualTo("과제 2(12/8 화 24:00) 전");
        assertThat(RelationText.line(exam(RelationKind.AFTER))).isEqualTo("자료구조 시험(12/8 화 14:00~17:00) 뒤");
        PlanRelation overnight = exam(RelationKind.AFTER).withSnapshot(TUE.atTime(17, 0), TUE.plusDays(1).atTime(2, 0));
        assertThat(RelationText.line(overnight)).isEqualTo("자료구조 시험(12/8 화 17:00~12/9 수 02:00) 뒤");
        ResolvedRelation gone = new ResolvedRelation(1L, exam(RelationKind.BEFORE), RelationState.MISSING, null, null);
        assertThat(RelationText.line(gone)).isEqualTo("자료구조 시험 — 일정이 없어졌어요");
    }

    // ===== 3단계: 그대로 두기·항목 응답 =====

    @Test
    void key는_관계_id와_경계이고_모양이_틀리면_읽지_않는다() {
        LocalDateTime at = TUE.atTime(14, 0);
        assertThat(RelationIssue.keyOf(11L, at)).isEqualTo("11@2026-12-08T14:00");
        assertThat(RelationIssue.keyOf(11L, null)).isEqualTo("11@-");
        assertThat(RelationIssue.parseKey("11@2026-12-08T14:00")).isEqualTo(new RelationIssue.Key(11L, at));
        assertThat(RelationIssue.parseKey("11@-")).isEqualTo(new RelationIssue.Key(11L, null));
        assertThat(RelationIssue.parseKey("x@2026-12-08T14:00")).isNull();
        assertThat(RelationIssue.parseKey("11@어제")).isNull();
        assertThat(RelationIssue.parseKey("@2026-12-08T14:00")).isNull();
        assertThat(RelationIssue.parseKey("11@")).isNull();
        assertThat(RelationIssue.parseKey(null)).isNull();
    }

    @Test
    void 그대로_두기로_한_경계와_같으면_알고_둔_안내이고_시험이_옮겨지면_다시_알린다() {
        when(relationMapper.findByItemIds(USER, List.of(1L)))
                .thenReturn(List.of(row(11L, 1L, examAt(TUE.atTime(14, 0)), TUE.atTime(14, 0))));

        RelationIssue known = service.issuesFor(USER, 1L, TUE.atTime(19, 0), TUE.atTime(20, 0), NOW).get(0);
        assertThat(known.code()).isEqualTo(RelationIssue.LATE);
        assertThat(known.relationId()).isEqualTo(11L);
        assertThat(known.key()).isEqualTo("11@2026-12-08T14:00");
        assertThat(known.acknowledged()).as("12/8 14:00을 알고 뒀다").isTrue();

        // 시험이 15:00으로 옮겨졌다 — 사용자가 알고 둔 것과 다르다.
        when(relationMapper.findByItemIds(USER, List.of(1L)))
                .thenReturn(List.of(row(11L, 1L, examAt(TUE.atTime(15, 0)), TUE.atTime(14, 0))));
        RelationIssue again = service.issuesFor(USER, 1L, TUE.atTime(19, 0), TUE.atTime(20, 0), NOW).get(0);
        assertThat(again.key()).isEqualTo("11@2026-12-08T15:00");
        assertThat(again.acknowledged()).isFalse();
    }

    @Test
    void 그대로_두기는_사용자가_본_경계와_지금_경계가_같은_관계만_적는다() {
        when(relationMapper.findByItemIds(USER, List.of(1L))).thenReturn(List.of(
                row(11L, 1L, examAt(TUE.atTime(14, 0)), null),
                row(12L, 1L, PlanRelation.time(RelationKind.BEFORE, TUE.atTime(18, 0), "과제 제출", RelationBasis.PLAN_AI), null)));
        when(relationMapper.acknowledge(USER, 1L, 11L, TUE.atTime(14, 0), NOW)).thenReturn(1);

        List<String> saved = service.acknowledge(USER, 1L,
                List.of("11@2026-12-08T14:00", "12@2026-12-08T17:00", "99@2026-12-08T14:00", "엉뚱한 값", "11@-"), NOW);

        assertThat(saved).as("12는 그 사이 18:00으로 바뀌어 적지 않고, 99는 이 항목의 관계가 아니다")
                .containsExactly("11@2026-12-08T14:00");
        verify(relationMapper, times(1)).acknowledge(anyLong(), anyLong(), anyLong(), any(), any());
    }

    @Test
    void 다른_사용자의_항목에는_그대로_두기를_적지_않는다() {
        when(relationMapper.findByItemIds(9L, List.of(1L))).thenReturn(List.of());

        assertThat(service.acknowledge(9L, 1L, List.of("11@2026-12-08T14:00"), NOW)).isEmpty();
        verify(relationMapper, never()).acknowledge(anyLong(), anyLong(), anyLong(), any(), any());
    }

    @Test
    void 항목_응답의_관계는_시각이_있는_예정_항목만_어긋남을_싣고_지난_시험은_지남으로_적는다() {
        when(relationMapper.findByItemIds(eq(USER), any())).thenReturn(List.of(
                row(11L, 1L, examAt(TUE.atTime(14, 0)), null),
                row(21L, 2L, examAt(TUE.atTime(14, 0)), null),
                row(31L, 3L, examAt(NOW.minusDays(1)), null)));
        ExecutionItem late = item(1L, ExecutionStatus.PLANNED, TUE.atTime(19, 0), TUE.atTime(20, 0));
        ExecutionItem done = item(2L, ExecutionStatus.DONE, TUE.atTime(19, 0), TUE.atTime(20, 0));
        ExecutionItem afterPast = item(3L, ExecutionStatus.PLANNED, TUE.atTime(19, 0), TUE.atTime(20, 0));
        ExecutionItem none = item(4L, ExecutionStatus.PLANNED, TUE.atTime(9, 0), TUE.atTime(10, 0));

        Map<Long, List<ItemRelationView>> views = service.viewsForItems(USER, List.of(late, done, afterPast, none), NOW);

        assertThat(views.get(1L)).singleElement().satisfies(v -> {
            assertThat(v.relationId()).isEqualTo(11L);
            assertThat(v.label()).isEqualTo("자료구조 시험");
            assertThat(v.targetStartAt()).isEqualTo(TUE.atTime(14, 0));
            assertThat(v.passed()).isFalse();
            assertThat(v.issue().code()).isEqualTo(RelationIssue.LATE);
        });
        assertThat(views.get(2L)).singleElement().satisfies(v -> assertThat(v.issue()).as("끝낸 항목은 관계 줄만").isNull());
        assertThat(views.get(3L)).singleElement().satisfies(v -> {
            assertThat(v.passed()).as("시험이 이미 끝났다").isTrue();
            assertThat(v.issue()).isNull();
        });
        assertThat(views).as("관계가 없는 항목은 맵에 없다").doesNotContainKey(4L);
    }

    // ===== fixture =====

    private static Routine dataStructures() {
        return Routine.builder().routineId(3L).userId(USER).title("자료구조")
                .startTime(LocalTime.of(14, 0)).endTime(LocalTime.of(17, 0))
                .effectiveFrom(LocalDate.of(2026, 9, 1))
                .daysOfWeek(new LinkedHashSet<>(Set.of(DayOfWeek.TUESDAY)))
                .build();
    }

    private static PlanRelation exam(RelationKind kind) {
        return new PlanRelation(kind, RelationTargetType.ROUTINE, 3L, TUE, null, null, null,
                TUE.atTime(14, 0), TUE.atTime(17, 0), "자료구조", "자료구조 시험", RelationBasis.PLAN_AI);
    }

    private static PlanRelation keyed(RelationTargetType type, Long id) {
        return new PlanRelation(RelationKind.BEFORE, type, null, null,
                type == RelationTargetType.COMMITMENT ? id : null,
                type == RelationTargetType.ASSIGNMENT ? id : null,
                type == RelationTargetType.ITEM ? id : null,
                TUE.atTime(9, 0), TUE.atTime(10, 0), "대상 " + id, null, RelationBasis.PLAN_AI);
    }

    private static ResolvedRelation found(PlanRelation relation, LocalDateTime start, LocalDateTime end) {
        return new ResolvedRelation(null, relation, RelationState.RESOLVED, start, end);
    }

    private static PlanRelation examAt(LocalDateTime at) {
        return PlanRelation.time(RelationKind.BEFORE, at, "자료구조 시험", RelationBasis.PLAN_AI);
    }

    private static ScheduleRelation row(Long relationId, Long itemId, PlanRelation relation, LocalDateTime acknowledgedBound) {
        ScheduleRelation row = ScheduleRelation.of(USER, itemId, relation, null);
        row.setRelationId(relationId);
        row.setAcknowledgedBoundAt(acknowledgedBound);
        return row;
    }

    private static ExecutionItem item(Long id, ExecutionStatus status, LocalDateTime start, LocalDateTime end) {
        return ExecutionItem.builder().executionItemId(id).userId(USER).status(status)
                .scheduledDate(start.toLocalDate()).scheduledStartAt(start).scheduledEndAt(end).build();
    }
}
