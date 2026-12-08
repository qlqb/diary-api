package com.jungwoo.project.memo.relation;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.jungwoo.project.memo.ai.AiUsageLimitService;
import com.jungwoo.project.memo.ai.UserContextMapper;
import com.jungwoo.project.memo.ai.domain.UsageResultStatus;
import com.jungwoo.project.memo.common.exception.NotFoundException;
import com.jungwoo.project.memo.execution.ExecutionItemEventMapper;
import com.jungwoo.project.memo.execution.ExecutionItemMapper;
import com.jungwoo.project.memo.execution.domain.ExecutionEventActorType;
import com.jungwoo.project.memo.execution.domain.ExecutionEventType;
import com.jungwoo.project.memo.execution.domain.ExecutionItem;
import com.jungwoo.project.memo.execution.domain.ExecutionItemEvent;
import com.jungwoo.project.memo.execution.domain.ExecutionStatus;
import com.jungwoo.project.memo.scheduling.domain.AvailabilityConfidence;
import com.jungwoo.project.memo.scheduling.domain.AvailabilitySource;
import com.jungwoo.project.memo.scheduling.domain.AvailabilityWindow;
import com.jungwoo.project.memo.scheduling.domain.BusySource;
import com.jungwoo.project.memo.scheduling.domain.BusyWindow;
import com.jungwoo.project.memo.scheduling.scenario.Scenario;
import com.jungwoo.project.memo.scheduling.service.AvailabilityEstimateResult;
import com.jungwoo.project.memo.scheduling.service.AvailabilityEstimateService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.beans.factory.ObjectProvider;

import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 관계 말풍선의 [다른 자리]·[그대로 두기](설계 23번 3단계, 2026-12-08).
 *
 * <p>실제 사례를 그대로 쓴다: 12/7 월 20:00에 "자료구조 1차 훑기"(1시간, 원래 12/7 21:00~22:00)를 12/8 화 19:00으로 옮겼더니 12/8 화
 * 14:00 자료구조 시험 뒤가 됐다. 서버는 시험 전 빈 곳을 세고, AI는 그중 하나만 고른다. 빈 곳이 없으면 AI를 부르지 않는다.
 */
@ExtendWith(MockitoExtension.class)
class RelationBubbleServiceTest {

    private static final Long USER = 7L;
    private static final Long OTHER = 9L;
    private static final Long ITEM = 100L;
    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    private static final LocalDate MON = LocalDate.of(2026, 12, 7);
    private static final LocalDate TUE = MON.plusDays(1);
    private static final LocalDateTime NOW = MON.atTime(20, 0);
    private static final LocalDateTime EXAM = TUE.atTime(14, 0);

    @Mock private ExecutionItemMapper itemMapper;
    @Mock private ExecutionItemEventMapper eventMapper;
    @Mock private ScheduleRelationService relationService;
    @Mock private AvailabilityEstimateService availability;
    @Mock private UserContextMapper contextMapper;
    @Mock private ObjectProvider<ChatModel> chatModelProvider;
    @Mock private ChatModel chatModel;
    @Mock private AiUsageLimitService usage;

    private RelationBubbleService service;

    @BeforeEach
    void setUp() {
        Clock clock = Clock.fixed(NOW.atZone(SEOUL).toInstant(), ZoneId.of("UTC"));
        service = new RelationBubbleService(itemMapper, eventMapper, relationService, availability, contextMapper,
                chatModelProvider, usage, clock);
    }

    // ===== 다른 자리 =====

    @Test
    void 시험_전_빈_곳_중_AI가_고른_자리를_서버가_다시_확인해_문장을_만든다() {
        movedTo(TUE.atTime(19, 0), TUE.atTime(20, 0));
        relations(exam(RelationKind.BEFORE));
        movedFrom(MON.atTime(21, 0), MON.atTime(22, 0));
        free(window(MON.atTime(20, 0), TUE.atStartOfDay()), window(TUE.atTime(9, 0), TUE.atTime(12, 0)),
                window(TUE.atTime(15, 0), TUE.atTime(18, 0)));
        service.consultationModel = "gpt-5.6-sol";
        answers("{\"candidate\": 1, \"start\": \"21:00\"}");

        RelationBubbleService.Answer answer = service.alternatives(USER, ITEM);

        assertThat(answer.status()).isEqualTo(RelationBubbleService.Status.SUGGESTED);
        assertThat(answer.slot()).isEqualTo(new RelationBubbleService.SlotView("2026-12-07", "21:00", "22:00"));
        assertThat(answer.original()).isTrue();
        assertThat(answer.sentence()).isEqualTo("시험 전 빈 곳: 12/7 월 21:00~22:00(원래 자리). 여기로 옮길까요?");
        assertThat(answer.issues()).singleElement().satisfies(i -> assertThat(i.code()).isEqualTo(RelationIssue.LATE));

        ArgumentCaptor<Prompt> prompt = ArgumentCaptor.forClass(Prompt.class);
        verify(chatModel).call(prompt.capture());
        OpenAiChatOptions options = (OpenAiChatOptions) prompt.getValue().getOptions();
        assertThat(options.getReasoningEffort()).as("추론 없이 한 번").isEqualTo("none");
        assertThat(options.getModel()).isEqualTo("gpt-5.6-sol");
        String user = prompt.getValue().getInstructions().get(1).getText();
        assertThat(user).contains("1. 12/7 월 20:00~24:00 — 옮기기 전 자리가 이 안에 있음")
                .contains("2. 12/8 화 09:00~12:00")
                .doesNotContain("15:00~18:00")
                .contains("[어긴 관계]\n- 자료구조 시험(12/8 화 14:00) 뒤예요");
        verify(usage).record(eq(USER), isNull(), isNull(), eq("gpt-5.6-sol"), any(), isNull(), any(),
                eq(UsageResultStatus.SUCCESS), isNull(), eq(RelationBubbleService.USAGE_FEATURE), isNull(), isNull(), any());
    }

    @Test
    void 빈_곳을_셀_때_옮긴_항목_자신은_빼고_찾는_날짜는_창의_날짜다() {
        movedTo(TUE.atTime(19, 0), TUE.atTime(20, 0));
        relations(exam(RelationKind.BEFORE));
        free(window(TUE.atTime(9, 0), TUE.atTime(12, 0)));
        answers("{\"candidate\": 1, \"start\": \"10:00\"}");

        service.alternatives(USER, ITEM);

        ArgumentCaptor<Scenario> scenario = ArgumentCaptor.forClass(Scenario.class);
        verify(availability).estimate(eq(USER), eq(MON), eq(TUE), isNull(), isNull(), scenario.capture());
        assertThat(scenario.getValue().execution().touches(ITEM)).isTrue();
        assertThat(scenario.getValue().execution().apply(List.of(itemAt(TUE.atTime(19, 0), TUE.atTime(20, 0))), i -> true))
                .as("가정 상태에서 그 항목은 지워져 빈 곳을 막지 않는다").isEmpty();
    }

    @Test
    void 빈_곳이_없으면_AI를_부르지_않고_찾은_시간대를_밝힌다() {
        movedTo(TUE.atTime(19, 0), TUE.atTime(20, 0));
        relations(exam(RelationKind.BEFORE));
        free(window(MON.atTime(20, 0), MON.atTime(20, 40)), window(TUE.atTime(13, 30), TUE.atTime(14, 0)));

        RelationBubbleService.Answer answer = service.alternatives(USER, ITEM);

        assertThat(answer.status()).isEqualTo(RelationBubbleService.Status.NO_ROOM);
        assertThat(answer.message())
                .isEqualTo("지금부터 자료구조 시험(12/8 화 14:00) 전까지 1시간이 들어갈 빈 곳이 없어요. 하루 09:00~24:00 안에서 찾았어요.");
        verifyNoInteractions(chatModelProvider, usage);
    }

    @Test
    void 앞뒤_관계가_서로_막으면_빈_곳을_세지도_않는다() {
        movedTo(TUE.atTime(19, 0), TUE.atTime(20, 0));
        PlanRelation talk = PlanRelation.time(RelationKind.AFTER, TUE.atTime(16, 0), "발표 연습", RelationBasis.USER);
        relations(exam(RelationKind.BEFORE), resolved(talk, TUE.atTime(16, 0), TUE.atTime(16, 0), 12L));

        RelationBubbleService.Answer answer = service.alternatives(USER, ITEM);

        assertThat(answer.status()).isEqualTo(RelationBubbleService.Status.NO_ROOM);
        assertThat(answer.message()).startsWith("발표 연습(12/8 화 16:00)이 끝난 뒤부터 자료구조 시험(12/8 화 14:00) 전까지 1시간이");
        verifyNoInteractions(availability, chatModelProvider);
    }

    @Test
    void 지금_자리가_관계를_지키면_괜찮다고만_하고_없어진_대상만_어긋나면_찾지_않는다() {
        movedTo(TUE.atTime(9, 0), TUE.atTime(10, 0));
        relations(exam(RelationKind.BEFORE));
        assertThat(service.alternatives(USER, ITEM).status()).isEqualTo(RelationBubbleService.Status.FINE);

        movedTo(TUE.atTime(19, 0), TUE.atTime(20, 0));
        PlanRelation gone = PlanRelation.time(RelationKind.BEFORE, EXAM, "자료구조 시험", RelationBasis.PLAN_AI);
        relations(new ResolvedRelation(ITEM, gone, RelationState.MISSING, null, null).stored(11L, null));
        RelationBubbleService.Answer missing = service.alternatives(USER, ITEM);
        assertThat(missing.status()).isEqualTo(RelationBubbleService.Status.NONE);
        assertThat(missing.issues()).singleElement().satisfies(i -> assertThat(i.code()).isEqualTo(RelationIssue.MISSING));
        verifyNoInteractions(availability, chatModelProvider);
    }

    @Test
    void 그대로_두기로_한_관계도_다시_물으면_자리를_찾는다() {
        movedTo(TUE.atTime(19, 0), TUE.atTime(20, 0));
        relations(resolved(exam(RelationKind.BEFORE).relation(), EXAM, TUE.atTime(17, 0), 11L, EXAM));
        free(window(TUE.atTime(9, 0), TUE.atTime(12, 0)));
        answers("{\"candidate\": 1, \"start\": \"09:00\"}");

        RelationBubbleService.Answer answer = service.alternatives(USER, ITEM);

        assertThat(answer.issues()).singleElement().satisfies(i -> assertThat(i.acknowledged()).isTrue());
        assertThat(answer.status()).isEqualTo(RelationBubbleService.Status.SUGGESTED);
        assertThat(answer.original()).isFalse();
        assertThat(answer.sentence()).isEqualTo("시험 전 빈 곳: 12/8 화 09:00~10:00. 여기로 옮길까요?");
    }

    @Test
    void 시각이_없는_항목은_찾지_않는다() {
        when(itemMapper.findByIdAndUserId(ITEM, USER)).thenReturn(ExecutionItem.builder().executionItemId(ITEM)
                .userId(USER).status(ExecutionStatus.PLANNED).scheduledDate(TUE).build());

        assertThat(service.alternatives(USER, ITEM).status()).isEqualTo(RelationBubbleService.Status.UNSUPPORTED);
        verifyNoInteractions(relationService, availability, chatModelProvider);
    }

    @Test
    void AI가_후보_밖_번호를_고르거나_답을_못_읽으면_실패로_답하고_사용량은_남긴다() {
        movedTo(TUE.atTime(19, 0), TUE.atTime(20, 0));
        relations(exam(RelationKind.BEFORE));
        free(window(TUE.atTime(9, 0), TUE.atTime(12, 0)));

        answers("{\"candidate\": 5, \"start\": \"09:00\"}");
        assertThat(service.alternatives(USER, ITEM).status()).isEqualTo(RelationBubbleService.Status.FAILED);

        answers("여기가 좋아요");
        assertThat(service.alternatives(USER, ITEM).status()).isEqualTo(RelationBubbleService.Status.FAILED);
        verify(usage).record(eq(USER), isNull(), isNull(), any(), any(), isNull(), any(),
                eq(UsageResultStatus.FAILED), eq("BAD_JSON"), eq(RelationBubbleService.USAGE_FEATURE), isNull(), isNull(), any());
    }

    @Test
    void AI를_쓸_수_없으면_실패로_답한다() {
        movedTo(TUE.atTime(19, 0), TUE.atTime(20, 0));
        relations(exam(RelationKind.BEFORE));
        free(window(TUE.atTime(9, 0), TUE.atTime(12, 0)));
        when(chatModelProvider.getIfAvailable()).thenReturn(null);

        assertThat(service.alternatives(USER, ITEM).status()).isEqualTo(RelationBubbleService.Status.FAILED);
        verifyNoInteractions(usage);
    }

    @Test
    void 다른_사용자의_항목은_없는_것이다() {
        when(itemMapper.findByIdAndUserId(ITEM, OTHER)).thenReturn(null);

        assertThatThrownBy(() -> service.alternatives(OTHER, ITEM)).isInstanceOf(NotFoundException.class);
        assertThatThrownBy(() -> service.acknowledge(OTHER, ITEM, List.of("11@2026-12-08T14:00")))
                .isInstanceOf(NotFoundException.class);
        verifyNoInteractions(relationService, availability, chatModelProvider);
    }

    // ===== 그대로 두기 =====

    @Test
    void 그대로_두기는_적은_key만_돌려준다() {
        movedTo(TUE.atTime(19, 0), TUE.atTime(20, 0));
        when(relationService.acknowledge(eq(USER), eq(ITEM), eq(List.of("11@2026-12-08T14:00")), eq(NOW)))
                .thenReturn(List.of("11@2026-12-08T14:00"));

        assertThat(service.acknowledge(USER, ITEM, List.of("11@2026-12-08T14:00")).acknowledged())
                .containsExactly("11@2026-12-08T14:00");
    }

    // ===== 창·후보·문장 (정적) =====

    @Test
    void 창은_지금부터_가장_이른_앞_경계까지고_뒤_관계만_있으면_사흘_멀면_2주에서_자른다() {
        RelationBubbleService.Window before = RelationBubbleService.window(List.of(exam(RelationKind.BEFORE)), NOW.plusMinutes(3));
        assertThat(before.from()).as("창은 지금부터 — 10분 단위로 맞추는 것은 후보마다").isEqualTo(MON.atTime(20, 3));
        assertThat(before.to()).isEqualTo(EXAM);

        ResolvedRelation review = resolved(exam(RelationKind.AFTER).relation(), EXAM, TUE.atTime(17, 0), 12L);
        RelationBubbleService.Window after = RelationBubbleService.window(List.of(review), NOW);
        assertThat(after.from()).as("시험이 끝난 뒤부터").isEqualTo(TUE.atTime(17, 0));
        assertThat(after.to()).isEqualTo(TUE.plusDays(3).atTime(17, 0));

        ResolvedRelation far = resolved(PlanRelation.time(RelationKind.BEFORE, NOW.plusDays(40), "기말", RelationBasis.PLAN_AI),
                NOW.plusDays(40), NOW.plusDays(40), 13L);
        RelationBubbleService.Window capped = RelationBubbleService.window(List.of(far), NOW);
        assertThat(capped.to()).isEqualTo(NOW.plusDays(14));
        assertThat(capped.capped()).isTrue();

        ResolvedRelation past = resolved(PlanRelation.time(RelationKind.BEFORE, NOW.minusHours(1), "지난 시험", RelationBasis.PLAN_AI),
                NOW.minusHours(1), NOW.minusHours(1), 14L);
        assertThat(RelationBubbleService.window(List.of(past, exam(RelationKind.BEFORE)), NOW).to())
                .as("이미 지난 시험은 창을 막지 않는다").isEqualTo(EXAM);
    }

    @Test
    void 후보는_길이가_되는_빈_곳을_창으로_자르고_원래_자리가_비었으면_기본_창_밖이어도_넣는다() {
        RelationBubbleService.Window w = RelationBubbleService.window(List.of(exam(RelationKind.BEFORE)), NOW);
        AvailabilityEstimateResult estimate = new AvailabilityEstimateResult(List.of(
                window(MON.atTime(20, 0), MON.atTime(20, 50)),
                window(MON.atTime(22, 5), TUE.atStartOfDay()),
                window(TUE.atTime(9, 0), TUE.atTime(15, 0))), List.of());
        LocalDateTime[] early = {TUE.atTime(8, 0), TUE.atTime(9, 0)};

        List<RelationBubbleService.Candidate> c = RelationBubbleService.candidates(estimate, w, 60, early, TUE.atTime(19, 0));

        assertThat(c).extracting(RelationBubbleService.Candidate::start, RelationBubbleService.Candidate::end,
                        RelationBubbleService.Candidate::original)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple(MON.atTime(22, 10), TUE.atStartOfDay(), false),
                        org.assertj.core.groups.Tuple.tuple(TUE.atTime(8, 0), TUE.atTime(9, 0), true),
                        org.assertj.core.groups.Tuple.tuple(TUE.atTime(9, 0), EXAM, false));

        BusyWindow breakfast = new BusyWindow(TUE.atTime(8, 30), TUE.atTime(9, 0), "아침 약속", BusySource.COMMITMENT, 1L);
        AvailabilityEstimateResult busy = new AvailabilityEstimateResult(estimate.windows(), List.of(breakfast));
        assertThat(RelationBubbleService.candidates(busy, w, 60, early, TUE.atTime(19, 0)))
                .as("원래 자리에 약속이 생겼으면 넣지 않는다").noneMatch(RelationBubbleService.Candidate::original);
    }

    @Test
    void 후보는_놓은_자리에서_가까운_16개까지_시각_순이고_원래_자리는_늘_남는다() {
        java.util.List<AvailabilityWindow> many = new java.util.ArrayList<>();
        for (int d = 0; d < 20; d++) {
            many.add(window(TUE.plusDays(d).atTime(9, 0), TUE.plusDays(d).atTime(10, 0)));
        }
        RelationBubbleService.Window w = new RelationBubbleService.Window(NOW, NOW.plusDays(30), false, null, null);
        LocalDateTime[] original = {TUE.plusDays(19).atTime(9, 0), TUE.plusDays(19).atTime(10, 0)};

        List<RelationBubbleService.Candidate> c = RelationBubbleService.candidates(
                new AvailabilityEstimateResult(many, List.of()), w, 60, original, TUE.atTime(9, 30));

        assertThat(c).hasSize(RelationBubbleService.MAX_CANDIDATES);
        assertThat(c.get(0).start()).isEqualTo(TUE.atTime(9, 0));
        assertThat(c.get(c.size() - 1).original()).isTrue();
        assertThat(c).isSortedAccordingTo(java.util.Comparator.comparing(RelationBubbleService.Candidate::start));
    }

    @Test
    void 빈_곳의_시작은_10분_단위로_맞추되_그러면_안_들어가면_5분_1분_단위로_맞춘다() {
        assertThat(RelationBubbleService.aligned(TUE.atTime(9, 3), TUE.atTime(12, 0), 60)).isEqualTo(TUE.atTime(9, 10));
        assertThat(RelationBubbleService.aligned(TUE.atTime(9, 11), TUE.atTime(10, 15), 60))
                .as("10:15 수업 전 1시간").isEqualTo(TUE.atTime(9, 15));
        assertThat(RelationBubbleService.aligned(TUE.atTime(9, 11), TUE.atTime(10, 11), 60)).isEqualTo(TUE.atTime(9, 11));
        assertThat(RelationBubbleService.aligned(TUE.atTime(9, 11), TUE.atTime(10, 5), 60)).isNull();

        RelationBubbleService.Window w = new RelationBubbleService.Window(TUE.atTime(9, 11), TUE.atTime(10, 15), false, null, null);
        AvailabilityEstimateResult free = new AvailabilityEstimateResult(List.of(window(TUE.atTime(9, 0), TUE.atTime(12, 0))), List.of());
        assertThat(RelationBubbleService.candidates(free, w, 60, null, TUE.atTime(19, 0)))
                .singleElement().satisfies(c -> assertThat(c.start()).isEqualTo(TUE.atTime(9, 15)));
        LocalDateTime[] odd = {TUE.atTime(9, 12), TUE.atTime(10, 12)};
        assertThat(RelationBubbleService.candidates(free, w, 60, odd, TUE.atTime(19, 0)))
                .as("옮기기 전 자리가 09:12였으면 그 자리부터 고를 수 있다").singleElement()
                .satisfies(c -> {
                    assertThat(c.start()).isEqualTo(TUE.atTime(9, 12));
                    assertThat(c.original()).isTrue();
                });
    }

    @Test
    void 하루가_넘는_일정은_찾지_않는다() {
        movedTo(TUE.atTime(9, 0), TUE.plusDays(1).atTime(10, 0));
        relations(exam(RelationKind.AFTER));

        RelationBubbleService.Answer answer = service.alternatives(USER, ITEM);

        assertThat(answer.status()).isEqualTo(RelationBubbleService.Status.UNSUPPORTED);
        verifyNoInteractions(availability, chatModelProvider);
    }

    @Test
    void 고른_시각은_후보_안으로_맞추고_10분_단위로_내린다() {
        RelationBubbleService.Candidate gap = new RelationBubbleService.Candidate(TUE.atTime(9, 0), TUE.atTime(12, 0), false);
        assertThat(RelationBubbleService.clamp(gap, LocalTime.of(10, 7), 60)).isEqualTo(TUE.atTime(10, 0));
        assertThat(RelationBubbleService.clamp(gap, LocalTime.of(11, 30), 60)).as("끝을 넘으면 마지막 자리").isEqualTo(TUE.atTime(11, 0));
        assertThat(RelationBubbleService.clamp(gap, LocalTime.of(7, 0), 60)).isEqualTo(TUE.atTime(9, 0));
        assertThat(RelationBubbleService.clamp(gap, null, 60)).isEqualTo(TUE.atTime(9, 0));

        RelationBubbleService.Candidate odd = new RelationBubbleService.Candidate(TUE.atTime(9, 5), TUE.atTime(10, 5), true);
        assertThat(RelationBubbleService.clamp(odd, LocalTime.of(9, 5), 60)).as("원래 자리는 9:05 그대로").isEqualTo(TUE.atTime(9, 5));

        RelationBubbleService.Candidate night = new RelationBubbleService.Candidate(MON.atTime(23, 0), TUE.atTime(1, 0), true);
        assertThat(RelationBubbleService.clamp(night, LocalTime.of(0, 0), 60)).as("자정 넘는 후보의 다음 날 시각").isEqualTo(TUE.atStartOfDay());
    }

    @Test
    void 답은_첫_중괄호_묶음을_읽고_번호가_없으면_버린다() {
        ObjectMapper json = new ObjectMapper();
        assertThat(RelationBubbleService.parse("{\"candidate\": 2, \"start\": \"09:30\"}", json))
                .isEqualTo(new RelationBubbleService.Choice(2, LocalTime.of(9, 30)));
        assertThat(RelationBubbleService.parse("답: {\"candidate\": \"3\", \"start\": \"아침\"} 입니다", json))
                .isEqualTo(new RelationBubbleService.Choice(3, null));
        assertThat(RelationBubbleService.parse("{\"start\": \"09:30\"}", json)).isNull();
        assertThat(RelationBubbleService.parse("후보 2", json)).isNull();
        assertThat(RelationBubbleService.parse(null, json)).isNull();
    }

    @Test
    void 문장은_관계가_하나면_그_이름으로_여럿이면_관계를_지키는_빈_곳으로_쓴다() {
        RelationIssue late = new RelationIssue(RelationIssue.LATE, RelationKind.BEFORE, "자료구조 시험", EXAM, "…");
        RelationIssue early = new RelationIssue(RelationIssue.EARLY, RelationKind.AFTER, "알고리즘 시험", EXAM, "…");
        RelationIssue nameless = new RelationIssue(RelationIssue.LATE, RelationKind.BEFORE, null, EXAM, "…");

        assertThat(RelationBubbleService.sentence(List.of(early), TUE.atTime(18, 0), TUE.atTime(19, 30), false))
                .isEqualTo("시험 끝난 뒤 빈 곳: 12/8 화 18:00~19:30. 여기로 옮길까요?");
        assertThat(RelationBubbleService.sentence(List.of(late, early), TUE.atTime(23, 0), TUE.plusDays(1).atStartOfDay(), false))
                .isEqualTo("관계를 지키는 빈 곳: 12/8 화 23:00~24:00. 여기로 옮길까요?");
        assertThat(RelationBubbleService.sentence(List.of(nameless), MON.atTime(23, 30), TUE.atTime(0, 30), true))
                .isEqualTo("정한 시각 전 빈 곳: 12/7 월 23:30~12/8 화 00:30(원래 자리). 여기로 옮길까요?");
        assertThat(RelationBubbleService.lastWord("과제 2")).as("숫자로 끝나면 앞 낱말까지").isEqualTo("과제 2");
        assertThat(RelationBubbleService.lastWord("자료구조 시험")).isEqualTo("시험");
        assertThat(RelationBubbleService.duration(90)).isEqualTo("1시간 30분");
        assertThat(RelationBubbleService.duration(40)).isEqualTo("40분");
    }

    // ===== fixture =====

    private void movedTo(LocalDateTime start, LocalDateTime end) {
        when(itemMapper.findByIdAndUserId(ITEM, USER)).thenReturn(itemAt(start, end));
    }

    private static ExecutionItem itemAt(LocalDateTime start, LocalDateTime end) {
        return ExecutionItem.builder().executionItemId(ITEM).userId(USER).title("자료구조 1차 훑기")
                .status(ExecutionStatus.PLANNED).scheduledDate(start.toLocalDate())
                .scheduledStartAt(start).scheduledEndAt(end).expectedMinutes(60).build();
    }

    private void relations(ResolvedRelation... resolved) {
        when(relationService.resolveForItems(USER, List.of(ITEM))).thenReturn(Map.of(ITEM, List.of(resolved)));
    }

    private void movedFrom(LocalDateTime start, LocalDateTime end) {
        String before = "{\"scheduledDate\":\"" + start.toLocalDate() + "\",\"scheduledStartAt\":\"" + start
                + "\",\"scheduledEndAt\":\"" + end + "\"}";
        when(eventMapper.findByExecutionItemIdAndUserId(ITEM, USER)).thenReturn(List.of(
                ExecutionItemEvent.builder().executionItemId(ITEM).userId(USER).eventType(ExecutionEventType.MOVED)
                        .actorType(ExecutionEventActorType.USER).beforeState(before).build()));
    }

    private void free(AvailabilityWindow... windows) {
        when(availability.estimate(eq(USER), any(), any(), isNull(), isNull(), any(Scenario.class)))
                .thenReturn(new AvailabilityEstimateResult(List.of(windows), List.of()));
    }

    private void answers(String text) {
        when(chatModelProvider.getIfAvailable()).thenReturn(chatModel);
        when(chatModel.call(any(Prompt.class))).thenReturn(new ChatResponse(List.of(new Generation(new AssistantMessage(text)))));
    }

    private static AvailabilityWindow window(LocalDateTime start, LocalDateTime end) {
        return new AvailabilityWindow(start, end, AvailabilitySource.DEFAULT_INFERENCE, AvailabilityConfidence.HIGH, "기본 창");
    }

    /** 12/8 화 14:00~17:00 자료구조 시험. 앞 관계는 시작이, 뒤 관계는 끝이 경계다. */
    private static ResolvedRelation exam(RelationKind kind) {
        PlanRelation relation = new PlanRelation(kind, RelationTargetType.ROUTINE, 3L, TUE, null, null, null,
                EXAM, TUE.atTime(17, 0), "자료구조", "자료구조 시험", RelationBasis.PLAN_AI);
        return resolved(relation, EXAM, TUE.atTime(17, 0), 11L);
    }

    private static ResolvedRelation resolved(PlanRelation relation, LocalDateTime start, LocalDateTime end, Long id) {
        return resolved(relation, start, end, id, null);
    }

    private static ResolvedRelation resolved(PlanRelation relation, LocalDateTime start, LocalDateTime end, Long id,
                                             LocalDateTime acknowledged) {
        return new ResolvedRelation(ITEM, relation, RelationState.RESOLVED, start, end).stored(id, acknowledged);
    }
}
