package com.jungwoo.project.memo.ai.consult;

import com.jungwoo.project.memo.assignment.CourseAssignmentService;
import com.jungwoo.project.memo.assignment.dto.AssignmentResponse;
import com.jungwoo.project.memo.commitment.CommitmentService;
import com.jungwoo.project.memo.commitment.domain.Commitment;
import com.jungwoo.project.memo.routine.RoutineOccurrenceService;
import com.jungwoo.project.memo.routine.domain.RoutineOccurrence;
import com.jungwoo.project.memo.scheduling.domain.AvailabilityConfidence;
import com.jungwoo.project.memo.scheduling.domain.AvailabilitySource;
import com.jungwoo.project.memo.scheduling.domain.AvailabilityWindow;
import com.jungwoo.project.memo.scheduling.service.AvailabilityEstimateResult;
import com.jungwoo.project.memo.scheduling.service.AvailabilityEstimateService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;

/** 계획 상담 첫머리 질문 — 실제 응답으로 받아 둔 테스트 계정 일정(11/19 목)과 같은 모양의 데이터로 확인한다. */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class OpeningQuestionServiceTest {

    private static final long USER = 7L;
    /** 2026-11-19(목) 09:00 KST */
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-11-19T00:00:00Z"), ZoneOffset.UTC);
    private static final LocalDate TODAY = LocalDate.parse("2026-11-19");
    private static final LocalDate LAST = LocalDate.parse("2026-11-25");

    @Mock private RoutineOccurrenceService routineOccurrenceService;
    @Mock private CommitmentService commitmentService;
    @Mock private CourseAssignmentService courseAssignmentService;
    @Mock private AvailabilityEstimateService availabilityEstimateService;

    private OpeningQuestionService service;

    @BeforeEach
    void setUp() {
        service = new OpeningQuestionService(routineOccurrenceService, commitmentService, courseAssignmentService,
                availabilityEstimateService, CLOCK);
        when(routineOccurrenceService.expand(USER, TODAY, LAST)).thenReturn(List.of(
                new RoutineOccurrence(1L, null, "빅데이터분석 및 머신러닝 기초 이론과 데이터 시각화", "IT관 301",
                        at("2026-11-19T13:00"), at("2026-11-19T15:45"), TODAY, false)));
        when(commitmentService.findOverlapping(USER, TODAY, LAST)).thenReturn(List.of(
                Commitment.builder().commitmentId(3236L).title("치과 정기검진")
                        .startAt(at("2026-11-19T14:30")).endAt(at("2026-11-19T15:30")).build()));
        when(courseAssignmentService.listOpen(USER)).thenReturn(List.of(
                AssignmentResponse.builder().assignmentId(9L).title("소켓 서버 과제").dueAt(at("2026-11-21T23:59")).build(),
                AssignmentResponse.builder().assignmentId(8L).title("발표 자료").dueDate(LocalDate.parse("2026-12-01")).build()));
        when(availabilityEstimateService.estimate(eq(USER), eq(TODAY), eq(LAST), anyList(), anyList()))
                .thenReturn(new AvailabilityEstimateResult(List.of(window("2026-11-19T16:00", "2026-11-19T19:00"),
                        window("2026-11-22T09:00", "2026-11-23T00:00"), window("2026-11-23T09:00", "2026-11-24T00:00")), List.of()));
    }

    private static LocalDateTime at(String s) {
        return LocalDateTime.parse(s);
    }

    private static AvailabilityWindow window(String start, String end) {
        return new AvailabilityWindow(at(start), at(end), AvailabilitySource.DEFAULT_INFERENCE, AvailabilityConfidence.LOW, "test");
    }

    @Test
    void 겹침_마감_쓸_시간_순으로_최대_세_개를_낸다() {
        List<OpeningQuestion> qs = service.questions(USER);

        assertThat(qs).extracting(OpeningQuestion::kind).containsExactly("OVERLAP", "DEADLINE", "STUDY_TIME");
    }

    @Test
    void 겹침_질문은_날짜_제목_시각을_말하고_답은_그대로_보낼_문장이다() {
        OpeningQuestion q = service.questions(USER).get(0);

        assertThat(q.question()).isEqualTo("11/19(목) 약속 「치과 정기검진」 14:30~15:30, 반복 일정 "
                + "「빅데이터분석 및 머신러닝 기초 이론과 데이터 시각화」 13:00~15:45 — 시간이 겹쳐요. 그날은 어떻게 하실 건가요?");
        assertThat(q.choices()).extracting(OpeningQuestion.Choice::label)
                .containsExactly("약속 쪽으로 갈게요", "반복 일정 쪽으로 갈게요", "아직 몰라요");
        assertThat(q.choices().get(0).message()).contains("「치과 정기검진」 약속").endsWith("그날은 약속 쪽으로 갈게요.");
    }

    @Test
    void 마감_질문은_7일_안의_가장_이른_마감_하나() {
        OpeningQuestion q = service.questions(USER).get(1);

        assertThat(q.question()).isEqualTo("11/21(토) 마감인 과제 「소켓 서버 과제」, 지금 어디까지 왔어요?");
        assertThat(q.choices().get(1).message()).isEqualTo("「소켓 서버 과제」 과제는 절반쯤 했어요.");
    }

    @Test
    void 쓸_시간_질문은_비어_있는_시간에_비례한_선택지와_직접_말하기를_준다() {
        OpeningQuestion q = service.questions(USER).get(2);

        // 3 + 15 + 15 = 33시간 → 약 15%(5시간), 30%(10시간)
        assertThat(q.question()).isEqualTo("오늘부터 11/25(수)까지 비어 있는 시간은 약 33시간이에요. 그중 공부에 쓰고 싶은 만큼은요?");
        assertThat(q.choices()).extracting(OpeningQuestion.Choice::label).containsExactly("5시간쯤", "10시간쯤", "직접 말할게요");
        assertThat(q.choices().get(2).message()).isNull();
    }

    @Test
    void 이미_지난_약속의_겹침은_묻지_않는다() {
        Clock late = Clock.fixed(Instant.parse("2026-11-19T07:00:00Z"), ZoneOffset.UTC); // 16:00 KST
        service = new OpeningQuestionService(routineOccurrenceService, commitmentService, courseAssignmentService,
                availabilityEstimateService, late);

        assertThat(service.questions(USER)).extracting(OpeningQuestion::kind).doesNotContain("OVERLAP");
    }

    @Test
    void 약속이_진행_중이어도_겹친_구간이_지났으면_묻지_않는다() {
        // 14:30~18:00 약속, 수업 13:00~15:45와 겹친 구간 14:30~15:45. 지금 16:00 → 이미 지났다.
        when(commitmentService.findOverlapping(USER, TODAY, LAST)).thenReturn(List.of(
                Commitment.builder().commitmentId(1L).title("긴 약속").startAt(at("2026-11-19T14:30")).endAt(at("2026-11-19T18:00")).build()));
        service = new OpeningQuestionService(routineOccurrenceService, commitmentService, courseAssignmentService,
                availabilityEstimateService, Clock.fixed(Instant.parse("2026-11-19T07:00:00Z"), ZoneOffset.UTC));

        assertThat(service.questions(USER)).extracting(OpeningQuestion::kind).doesNotContain("OVERLAP");
    }

    @Test
    void 겹침은_약속_시작이_아니라_겹친_구간이_가장_이른_쌍을_고른다() {
        when(routineOccurrenceService.expand(USER, TODAY, LAST)).thenReturn(List.of(
                new RoutineOccurrence(1L, null, "늦은 수업", null, at("2026-11-19T16:00"), at("2026-11-19T17:00"), TODAY, false),
                new RoutineOccurrence(2L, null, "이른 수업", null, at("2026-11-19T10:30"), at("2026-11-19T11:30"), TODAY, false)));
        when(commitmentService.findOverlapping(USER, TODAY, LAST)).thenReturn(List.of(
                Commitment.builder().commitmentId(1L).title("아침부터 긴 약속").startAt(at("2026-11-19T09:30")).endAt(at("2026-11-19T16:30")).build(),
                Commitment.builder().commitmentId(2L).title("짧은 약속").startAt(at("2026-11-19T10:00")).endAt(at("2026-11-19T10:45")).build()));

        assertThat(service.questions(USER).get(0).question()).contains("「이른 수업」");
    }

    @Test
    void 마감_시각이_지난_과제는_묻지_않고_같은_날이면_더_이른_시각을_고른다() {
        // 지금 09:00. 오늘 08:00 마감은 지났다. 오늘 17:00과 10:00 중 10:00.
        when(courseAssignmentService.listOpen(USER)).thenReturn(List.of(
                AssignmentResponse.builder().assignmentId(1L).title("지난 과제").dueAt(at("2026-11-19T08:00")).build(),
                AssignmentResponse.builder().assignmentId(2L).title("저녁 과제").dueAt(at("2026-11-19T17:00")).build(),
                AssignmentResponse.builder().assignmentId(3L).title("오전 과제").dueAt(at("2026-11-19T10:00")).build()));

        assertThat(service.questions(USER).get(1).question()).contains("「오전 과제」");
    }

    @Test
    void 자정을_넘는_일정은_끝에_날짜를_붙인다() {
        when(routineOccurrenceService.expand(USER, TODAY, LAST)).thenReturn(List.of(
                new RoutineOccurrence(1L, null, "편의점 알바", null, at("2026-11-20T22:00"), at("2026-11-21T02:00"), TODAY, false)));
        when(commitmentService.findOverlapping(USER, TODAY, LAST)).thenReturn(List.of(
                Commitment.builder().commitmentId(1L).title("야간 약속").startAt(at("2026-11-20T23:00")).endAt(at("2026-11-20T23:30")).build()));

        assertThat(service.questions(USER).get(0).question()).contains("22:00~11/21(토) 02:00");
    }

    @Test
    void 출처_하나를_못_읽어도_나머지_질문은_낸다() {
        when(courseAssignmentService.listOpen(USER)).thenThrow(new IllegalStateException("db"));

        assertThat(service.questions(USER)).extracting(OpeningQuestion::kind).containsExactly("OVERLAP", "STUDY_TIME");
    }

    @Test
    void 비어_있는_시간이_한_시간보다_적으면_쓸_시간을_묻지_않는다() {
        when(availabilityEstimateService.estimate(eq(USER), any(), any(), anyList(), anyList()))
                .thenReturn(new AvailabilityEstimateResult(List.of(window("2026-11-19T16:00", "2026-11-19T16:40")), List.of()));

        assertThat(service.questions(USER)).extracting(OpeningQuestion::kind).doesNotContain("STUDY_TIME");
    }

    @Test
    void 문장에_금지_표현이_없다() {
        for (OpeningQuestion q : service.questions(USER)) {
            assertThat(q.question()).doesNotContainPattern("실패|미완료|이행률|달성률|연속|의지|성실");
            q.choices().forEach(c -> assertThat(String.valueOf(c.message())).doesNotContainPattern("실패|미완료|의지|성실"));
        }
    }
}
