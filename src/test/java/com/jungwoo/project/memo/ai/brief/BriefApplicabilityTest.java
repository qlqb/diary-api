package com.jungwoo.project.memo.ai.brief;

import com.jungwoo.project.memo.ai.AiProposalMapper;
import com.jungwoo.project.memo.ai.brief.BriefApplicability.Decision;
import com.jungwoo.project.memo.ai.brief.BriefApplicability.Period;
import com.jungwoo.project.memo.ai.brief.BriefApplicability.Verdict;
import com.jungwoo.project.memo.ai.domain.AiProposal;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * "이번 초안" 합의가 지금 만드는 초안에 해당하는가(2026-11-19).
 *
 * <p>증명하려는 것: 합의는 초안 번호가 아니라 (대화, 계획 기간)을 따라간다 — 대화에서 다시 만든 초안, 버리고 다시 요청한
 * 초안에도 남는다. 다른 기간의 계획에는 넘어가지 않는다. 자정을 넘겨 이어서 하는 하루짜리 계획에는 경계 시각 전까지 남는다.
 */
class BriefApplicabilityTest {

    private static final LocalDate NOV18 = LocalDate.of(2026, 11, 18);
    private static final LocalDate NOV19 = LocalDate.of(2026, 11, 19);
    private static final Period ON_NOV18 = new Period(NOV18, NOV18);
    private static final LocalDateTime CUTOFF_4AM = NOV19.atTime(4, 0);

    private static PlanBriefItem scope(int id, Long flow, LocalDate saidOn) {
        return new PlanBriefItem(id, "SCOPE", "웹서버는 JSTL부터 역순으로 본다", "USER", true, false, false, "THIS_DRAFT", 1L, 1L,
                null, null, null, null, 1, List.of(), LocalDateTime.of(2026, 11, 18, 20, 39), null, null, saidOn, flow);
    }

    private static Decision decide(Long flowOfItem, Long flowRoot, Period bound, LocalDate from, LocalDate to,
                                   LocalDateTime now) {
        return BriefApplicability.thisDraft(scope(1, flowOfItem, NOV18), flowRoot, bound, from, to, now, CUTOFF_4AM, 7);
    }

    // ===== 같은 대화·같은 기간 =====

    @Test
    void 같은_흐름의_다시_만들기에는_적용된다() {
        assertThat(decide(4462L, 4462L, ON_NOV18, NOV18, NOV18, NOV18.atTime(21, 0)).verdict()).isEqualTo(Verdict.APPLY);
        // 흐름이 같으면 기간을 몰라도 적용된다(예전 규칙 그대로).
        assertThat(decide(4462L, 4462L, null, NOV18, NOV18, null).verdict()).isEqualTo(Verdict.APPLY);
    }

    @Test
    void 대화에서_다시_만든_초안은_새_흐름이어도_같은_기간이면_적용된다() {
        Decision decision = decide(4462L, null, ON_NOV18, NOV18, NOV18, NOV18.atTime(22, 10));

        assertThat(decision.verdict()).isEqualTo(Verdict.APPLY);
        assertThat(decision.note()).isNull();
    }

    @Test
    void 초안을_버리고_다시_요청해도_같은_기간이면_적용된다() {
        // 버린 초안(4462)에 묶인 합의 — 새로 만드는 초안의 흐름은 전혀 다른 번호다.
        assertThat(decide(4462L, 4470L, ON_NOV18, NOV18, NOV18, NOV18.atTime(23, 0)).verdict()).isEqualTo(Verdict.APPLY);
    }

    // ===== 다른 기간 =====

    @Test
    void 다른_주의_계획에는_넘어가지_않는다() {
        Decision decision = decide(4462L, null, new Period(LocalDate.of(2026, 11, 16), LocalDate.of(2026, 11, 22)),
                LocalDate.of(2026, 11, 23), LocalDate.of(2026, 11, 29), LocalDate.of(2026, 11, 22).atTime(21, 0));

        assertThat(decision.verdict()).isEqualTo(Verdict.SKIP);
        assertThat(decision.reason()).isEqualTo(BriefApplicability.SKIP_OTHER_PERIOD);
    }

    @Test
    void 일부만_겹치면_원래_날짜를_적은_꼬리표와_함께_적용된다() {
        Decision decision = decide(4462L, null, ON_NOV18, NOV18, NOV19, NOV18.atTime(22, 0));

        assertThat(decision.verdict()).isEqualTo(Verdict.APPLY_WITH_NOTE);
        assertThat(decision.note()).isEqualTo("원래 2026-11-18~2026-11-18에만 적용");
    }

    @Test
    void 묶인_흐름의_기간을_모르면_예전처럼_다른_흐름에는_적용하지_않는다() {
        Decision decision = decide(4462L, null, null, NOV18, NOV18, NOV18.atTime(22, 0));

        assertThat(decision.verdict()).isEqualTo(Verdict.SKIP);
        assertThat(decision.reason()).isEqualTo(BriefApplicability.SKIP_OTHER_FLOW);
    }

    @Test
    void 과거나_미래_기간을_요청해도_겹침만으로_판정하고_지금_시각으로_만료시키지_않는다() {
        LocalDateTime weeksLater = LocalDate.of(2026, 12, 10).atTime(9, 0);

        assertThat(decide(4462L, null, ON_NOV18, NOV18, NOV18, weeksLater).verdict()).isEqualTo(Verdict.APPLY);
        assertThat(decide(4462L, null, ON_NOV18, NOV18, NOV18, null).verdict()).isEqualTo(Verdict.APPLY);
    }

    // ===== 자정을 넘겨 이어지는 계획 =====

    @Test
    void 자정을_넘겨_다음_날_하루짜리로_다시_요청하면_경계_시각_전까지_적용된다() {
        Decision before = decide(4462L, null, ON_NOV18, NOV19, NOV19, NOV19.atTime(3, 59));

        assertThat(before.verdict()).isEqualTo(Verdict.APPLY_WITH_NOTE);
        assertThat(before.note()).contains("원래 2026-11-18~2026-11-18").contains("자정을 넘겨");
        assertThat(decide(4462L, null, ON_NOV18, NOV19, NOV19, NOV19.atStartOfDay()).verdict())
                .isEqualTo(Verdict.APPLY_WITH_NOTE);
    }

    @Test
    void 경계_시각은_배타다_정확히_그_시각이면_새_날이다() {
        assertThat(decide(4462L, null, ON_NOV18, NOV19, NOV19, NOV19.atTime(4, 0)).verdict()).isEqualTo(Verdict.SKIP);
        assertThat(decide(4462L, null, ON_NOV18, NOV19, NOV19, NOV19.atTime(9, 0)).verdict()).isEqualTo(Verdict.SKIP);
    }

    @Test
    void 다음_날이_오기_전에_미리_내일_계획을_요청한_것은_이어지는_계획이_아니다() {
        // 11/18 밤에 "내일 계획"을 요청 — 지금이 아직 11/18이다.
        assertThat(decide(4462L, null, ON_NOV18, NOV19, NOV19, NOV18.atTime(23, 30)).verdict()).isEqualTo(Verdict.SKIP);
    }

    @Test
    void 다음_날부터_여러_날짜_계획은_이어지는_계획으로_보지_않는다() {
        Decision decision = decide(4462L, null, ON_NOV18, NOV19, LocalDate.of(2026, 11, 25), NOV19.atTime(1, 0));

        assertThat(decision.verdict()).isEqualTo(Verdict.SKIP);
    }

    @Test
    void 지금_시각이나_경계를_모르면_이어지는_계획_판정을_하지_않는다() {
        assertThat(decide(4462L, null, ON_NOV18, NOV19, NOV19, null).verdict()).isEqualTo(Verdict.SKIP);
        assertThat(BriefApplicability.thisDraft(scope(1, 4462L, NOV18), null, ON_NOV18, NOV19, NOV19, NOV19.atTime(1, 0),
                null, 7).verdict()).isEqualTo(Verdict.SKIP);
    }

    // ===== 아직 묶이지 않은 합의 =====

    @Test
    void 묶이지_않은_합의는_말한_지_7일_이내면_적용되고_그보다_오래되면_빠진다() {
        LocalDateTime now = LocalDate.of(2026, 11, 25).atTime(10, 0);

        // 정확히 7일 전(11/18)은 적용, 8일 전(11/17)은 제외.
        assertThat(BriefApplicability.thisDraft(scope(1, null, NOV18), null, null, NOV18, NOV18, now, null, 7).verdict())
                .isEqualTo(Verdict.APPLY);
        Decision stale = BriefApplicability.thisDraft(scope(1, null, LocalDate.of(2026, 11, 17)), null, null, NOV18, NOV18,
                now, null, 7);
        assertThat(stale.verdict()).isEqualTo(Verdict.SKIP);
        assertThat(stale.reason()).isEqualTo(BriefApplicability.SKIP_STALE_UNBOUND);
    }

    @Test
    void 말한_날을_모르거나_미래로_적혀_있거나_지금을_모르면_묶이지_않은_합의는_적용된다() {
        LocalDateTime now = LocalDate.of(2026, 11, 25).atTime(10, 0);

        assertThat(BriefApplicability.thisDraft(scope(1, null, null), null, null, NOV18, NOV18, now, null, 7).verdict())
                .isEqualTo(Verdict.APPLY);
        assertThat(BriefApplicability.thisDraft(scope(1, null, LocalDate.of(2026, 12, 1)), null, null, NOV18, NOV18, now,
                null, 7).verdict()).isEqualTo(Verdict.APPLY);
        assertThat(BriefApplicability.thisDraft(scope(1, null, LocalDate.of(2026, 1, 1)), null, null, NOV18, NOV18, null,
                null, 7).verdict()).isEqualTo(Verdict.APPLY);
    }

    // ===== 뷰: 흐름의 기간을 읽어 판정한다 =====

    private static PlanBriefService.View view(List<PlanBriefItem> items, Map<Long, Period> flows, LocalDateTime now) {
        return new PlanBriefService.View(1L, 12L, 3, items, null, flows, now, LocalTime.of(4, 0), 7);
    }

    /** 대화 2170: 범위 합의가 첫 초안(4462)에 묶였고, 대화에서 다시 만든 초안은 새 흐름이었다. */
    @Test
    void 대화_2170처럼_첫_초안에_묶인_범위_합의가_같은_날_다시_만든_초안에도_실린다() {
        PlanBriefService.View view = view(List.of(scope(1, 4462L, NOV18), scope(2, 4462L, NOV18)),
                Map.of(4462L, ON_NOV18), NOV18.atTime(22, 10));

        assertThat(view.effectiveFor(NOV18, NOV18, null)).extracting(a -> a.item().id()).containsExactly(1, 2);
        // 예전 규칙(흐름의 기간을 모름)에서는 둘 다 빠졌다.
        assertThat(new PlanBriefService.View(1L, 12L, 3, List.of(scope(1, 4462L, NOV18)), null)
                .effectiveFor(NOV18, NOV18, null)).isEmpty();
    }

    @Test
    void 같은_대화의_같은_기간_초안_둘은_합의를_공유한다() {
        PlanBriefService.View view = view(List.of(scope(1, 4462L, NOV18)), Map.of(4462L, ON_NOV18), NOV18.atTime(21, 0));

        assertThat(view.effectiveFor(NOV18, NOV18, 4470L)).hasSize(1);
        assertThat(view.effectiveFor(NOV18, NOV18, 4480L)).hasSize(1);
    }

    private static PlanBriefItem time(int id, Long flow, StudyTimeCondition condition) {
        return new PlanBriefItem(id, "TIME_BUDGET", "9시부터 새벽 2시까지 공부할게", "USER", true, false, false, "THIS_DRAFT", 1L,
                1L, null, null, null, null, 1, List.of(), LocalDateTime.of(2026, 11, 18, 20, 39), null, null, NOV18, flow,
                "9시부터 새벽 2시까지", 1L, "9시부터 새벽 2시까지 공부할게", condition);
    }

    private static StudyTimeCondition window(LocalTime start, LocalTime end, boolean endsNextDay) {
        return new StudyTimeCondition(StudyTimeCondition.ADOPTED,
                List.of(new StudyTimeCondition.Range(null, start, end, endsNextDay, null)), List.of(), null, null, "FILL",
                List.of(), List.of(), List.of());
    }

    @Test
    void 말한_공부_시간이_자정을_넘으면_시간_합의는_그_끝까지이고_범위_합의는_새벽_경계까지다() {
        PlanBriefItem timeItem = time(1, 4462L, window(LocalTime.of(21, 0), LocalTime.of(2, 0), true));
        PlanBriefItem scopeItem = scope(2, 4462L, NOV18);

        // 01:59 — 둘 다 이어진다.
        PlanBriefService.View at0159 = view(List.of(timeItem, scopeItem), Map.of(4462L, ON_NOV18), NOV19.atTime(1, 59));
        assertThat(at0159.effectiveFor(NOV19, NOV19, null)).extracting(a -> a.item().id()).containsExactly(1, 2);
        // 02:00 — 공부 시간은 끝났다. "무엇부터 볼지"는 새벽 4시 전까지 남는다.
        PlanBriefService.View at0200 = view(List.of(timeItem, scopeItem), Map.of(4462L, ON_NOV18), NOV19.atTime(2, 0));
        assertThat(at0200.effectiveFor(NOV19, NOV19, null)).extracting(a -> a.item().id()).containsExactly(2);
        // 04:00 — 새 날이다.
        PlanBriefService.View at0400 = view(List.of(timeItem, scopeItem), Map.of(4462L, ON_NOV18), NOV19.atTime(4, 0));
        assertThat(at0400.effectiveFor(NOV19, NOV19, null)).isEmpty();
    }

    @Test
    void 말한_공부_시간이_새벽_경계보다_늦게_끝나면_범위_합의도_그_끝까지_이어진다() {
        PlanBriefItem timeItem = time(1, 4462L, window(LocalTime.of(23, 0), LocalTime.of(5, 0), true));
        PlanBriefItem scopeItem = scope(2, 4462L, NOV18);

        PlanBriefService.View at0430 = view(List.of(timeItem, scopeItem), Map.of(4462L, ON_NOV18), NOV19.atTime(4, 30));
        assertThat(at0430.effectiveFor(NOV19, NOV19, null)).extracting(a -> a.item().id()).containsExactly(1, 2);
        PlanBriefService.View at0500 = view(List.of(timeItem, scopeItem), Map.of(4462L, ON_NOV18), NOV19.atTime(5, 0));
        assertThat(at0500.effectiveFor(NOV19, NOV19, null)).isEmpty();
    }

    /** 대화에서 다시 만든 초안은 흐름이 다르다 — 범위 합의는 첫 초안(4462), 시간 합의는 다시 만든 초안(4463)에 묶인 경우. */
    @Test
    void 시간_합의가_다른_흐름에_묶여_있어도_같은_날의_계획이면_범위_합의의_경계에_반영된다() {
        PlanBriefItem timeItem = time(1, 4463L, window(LocalTime.of(23, 0), LocalTime.of(5, 0), true));
        PlanBriefItem scopeItem = scope(2, 4462L, NOV18);
        Map<Long, Period> flows = Map.of(4462L, ON_NOV18, 4463L, ON_NOV18);

        PlanBriefService.View at0430 = view(List.of(timeItem, scopeItem), flows, NOV19.atTime(4, 30));
        assertThat(at0430.effectiveFor(NOV19, NOV19, null)).extracting(a -> a.item().id()).containsExactly(1, 2);
        PlanBriefService.View at0500 = view(List.of(timeItem, scopeItem), flows, NOV19.atTime(5, 0));
        assertThat(at0500.effectiveFor(NOV19, NOV19, null)).isEmpty();
    }

    @Test
    void 끝나는_날이_달라도_이_계획의_마지막_날을_포함하는_계획의_시간_합의는_경계에_반영된다() {
        // 범위 합의는 11/18 하루 계획에, 시간 합의는 11/18~11/19 이틀 계획에 묶였다. 구간 날짜를 정하지 않은 시간 합의라
        // 11/18 밤에도 해당한다.
        PlanBriefItem timeItem = time(1, 4463L, window(LocalTime.of(23, 0), LocalTime.of(5, 0), true));
        PlanBriefItem scopeItem = scope(2, 4462L, NOV18);
        Map<Long, Period> flows = Map.of(4462L, ON_NOV18, 4463L, new Period(NOV18, NOV19));

        PlanBriefService.View view = view(List.of(timeItem, scopeItem), flows, NOV19.atTime(4, 30));

        assertThat(view.cutoffOf(scopeItem, ON_NOV18)).isEqualTo(NOV19.atTime(5, 0));
        assertThat(view.effectiveFor(NOV19, NOV19, null)).extracting(a -> a.item().id()).contains(2);
    }

    @Test
    void 다른_날의_계획에_묶인_시간_합의는_이_계획의_경계를_늘리지_않는다() {
        PlanBriefItem otherDayTime = time(1, 4400L, window(LocalTime.of(23, 0), LocalTime.of(5, 0), true));
        PlanBriefItem scopeItem = scope(2, 4462L, NOV18);
        Map<Long, Period> flows = Map.of(4462L, ON_NOV18,
                4400L, new Period(LocalDate.of(2026, 11, 10), LocalDate.of(2026, 11, 10)));

        PlanBriefService.View view = view(List.of(otherDayTime, scopeItem), flows, NOV19.atTime(4, 30));
        assertThat(view.cutoffOf(scopeItem, ON_NOV18)).isEqualTo(NOV19.atTime(4, 0));
        assertThat(view.effectiveFor(NOV19, NOV19, null)).isEmpty();
    }

    @Test
    void 오래된_미결_시간_합의와_다른_날짜의_기간_시간_합의는_경계를_늘리지_않는다() {
        // 묶이지 않은 채 8일 넘게 지난 시간 합의.
        PlanBriefItem staleUnbound = new PlanBriefItem(1, "TIME_BUDGET", "23시부터 새벽 5시까지", "USER", true, false, false,
                "THIS_DRAFT", 1L, 1L, null, null, null, null, 1, List.of(), LocalDateTime.of(2026, 11, 1, 10, 0), null, null,
                LocalDate.of(2026, 11, 1), null, "23시부터 새벽 5시까지", 1L, "23시부터 새벽 5시까지",
                window(LocalTime.of(23, 0), LocalTime.of(5, 0), true));
        // 지난주에만 해당하는 기간 시간 합의.
        PlanBriefItem otherWeekPeriod = new PlanBriefItem(3, "TIME_BUDGET", "지난주는 23시부터 새벽 5시까지", "USER", true, false,
                false, "PERIOD", 1L, 1L, null, null, null, null, 1, List.of(), LocalDateTime.of(2026, 11, 9, 10, 0),
                LocalDate.of(2026, 11, 9), LocalDate.of(2026, 11, 15), LocalDate.of(2026, 11, 9), null, "23시부터 새벽 5시까지",
                1L, "지난주는 23시부터 새벽 5시까지", window(LocalTime.of(23, 0), LocalTime.of(5, 0), true));
        PlanBriefItem scopeItem = scope(2, 4462L, NOV18);

        PlanBriefService.View view = view(List.of(staleUnbound, otherWeekPeriod, scopeItem), Map.of(4462L, ON_NOV18),
                NOV19.atTime(4, 30));

        assertThat(view.cutoffOf(scopeItem, ON_NOV18)).isEqualTo(NOV19.atTime(4, 0));
        assertThat(view.effectiveFor(NOV19, NOV19, null)).isEmpty();
    }

    @Test
    void 이_계획의_날에_걸치는_기간_시간_합의는_경계에_반영된다() {
        PlanBriefItem thisWeekPeriod = new PlanBriefItem(3, "TIME_BUDGET", "이번 주는 23시부터 새벽 5시까지", "USER", true, false,
                false, "PERIOD", 1L, 1L, null, null, null, null, 1, List.of(), LocalDateTime.of(2026, 11, 16, 10, 0),
                LocalDate.of(2026, 11, 16), LocalDate.of(2026, 11, 22), LocalDate.of(2026, 11, 16), null, "23시부터 새벽 5시까지",
                1L, "이번 주는 23시부터 새벽 5시까지", window(LocalTime.of(23, 0), LocalTime.of(5, 0), true));
        PlanBriefItem scopeItem = scope(2, 4462L, NOV18);

        PlanBriefService.View view = view(List.of(thisWeekPeriod, scopeItem), Map.of(4462L, ON_NOV18), NOV19.atTime(4, 30));

        assertThat(view.cutoffOf(scopeItem, ON_NOV18)).isEqualTo(NOV19.atTime(5, 0));
    }

    @Test
    void 자정을_넘지_않는_낮_시간_구간은_경계를_바꾸지_않는다() {
        PlanBriefItem timeItem = time(1, 4462L, window(LocalTime.of(9, 0), LocalTime.of(12, 0), false));

        PlanBriefService.View view = view(List.of(timeItem), Map.of(4462L, ON_NOV18), NOV19.atTime(3, 0));
        assertThat(view.cutoffOf(timeItem, ON_NOV18)).isEqualTo(NOV19.atTime(4, 0));
    }

    @Test
    void 아직_답하지_않은_범위_제안도_같은_기준으로_이_초안의_것인지_가린다() {
        PlanBriefItem pending = new PlanBriefItem(1, "SCOPE", "센서활용은 적외선 센서 활용부터 역순으로 본다", "ASSISTANT", false, false,
                false, "THIS_DRAFT", 5405L, null, null, null, null, null, 1, List.of(), null, null, null, NOV18, 4462L);
        PlanBriefService.View view = view(List.of(pending), Map.of(4462L, ON_NOV18), NOV18.atTime(22, 10));

        assertThat(view.effectiveFor(NOV18, NOV18, null)).isEmpty();
        assertThat(view.pendingScopesFor(NOV18, NOV18, null)).hasSize(1);
        assertThat(view.pendingScopesFor(LocalDate.of(2026, 11, 25), LocalDate.of(2026, 11, 25), null)).isEmpty();
        assertThat(view.skippedFor(NOV18, NOV18, null)).containsEntry("NOT_ACCEPTED", 1);
    }

    // ===== 서비스: 흐름의 기간은 읽을 때만 계산하고 저장하지 않는다 =====

    private static AiProposal proposal(long id, Long conversationId, LocalDate start, LocalDate end) {
        AiProposal proposal = new AiProposal();
        proposal.setProposalId(id);
        proposal.setConversationId(conversationId);
        proposal.setPlanStartDate(start);
        proposal.setPlanEndDate(end);
        return proposal;
    }

    private static PlanBriefService service(PlanBriefMapper mapper, AiProposalMapper proposals, String nowUtc) {
        PlanBriefService service = new PlanBriefService(mapper, Clock.fixed(Instant.parse(nowUtc), ZoneId.of("Asia/Seoul")));
        service.setProposalMapper(proposals);
        return service;
    }

    @Test
    void 합의를_읽을_때_묶인_초안들의_기간을_한_번에_조회하고_합의는_고쳐_쓰지_않는다() {
        PlanBriefMapper mapper = mock(PlanBriefMapper.class);
        AiProposalMapper proposals = mock(AiProposalMapper.class);
        // 2026-11-18 22:10 KST
        PlanBriefService service = service(mapper, proposals, "2026-11-18T13:10:00Z");
        PlanBrief brief = PlanBrief.builder().briefId(27L).userId(2L).conversationId(2170L).version(9).status("OPEN")
                .items(service.serialize(List.of(scope(1, 4462L, NOV18), scope(2, 4463L, NOV18), scope(3, null, NOV18))))
                .build();
        when(mapper.findByConversationIdAndUserId(2170L, 2L)).thenReturn(brief);
        when(proposals.findPlanPeriodsByIds(eq(2L), anyCollection())).thenReturn(List.of(
                proposal(4462L, 2170L, NOV18, NOV18), proposal(4463L, 2170L, NOV18, NOV18)));

        PlanBriefService.View view = service.load(2L, 2170L);

        assertThat(view.flowPeriods()).containsOnlyKeys(4462L, 4463L);
        assertThat(view.now()).isEqualTo(NOV18.atTime(22, 10));
        assertThat(view.effectiveFor(NOV18, NOV18, null)).extracting(a -> a.item().id()).containsExactly(1, 2, 3);
        verify(proposals).findPlanPeriodsByIds(eq(2L), anyCollection());
        verify(mapper, never()).updateItems(any(), any(), any(Integer.class), any(), any());
    }

    @Test
    void 다른_대화의_초안이거나_초안이_없으면_그_흐름의_합의는_예전_규칙으로_남는다() {
        PlanBriefMapper mapper = mock(PlanBriefMapper.class);
        AiProposalMapper proposals = mock(AiProposalMapper.class);
        PlanBriefService service = service(mapper, proposals, "2026-11-18T13:10:00Z");
        PlanBrief brief = PlanBrief.builder().briefId(27L).userId(2L).conversationId(2170L).version(9).status("OPEN")
                .items(service.serialize(List.of(scope(1, 4462L, NOV18), scope(2, 9000L, NOV18)))).build();
        when(mapper.findByConversationIdAndUserId(2170L, 2L)).thenReturn(brief);
        // 4462는 다른 대화의 초안으로 돌아오고, 9000은 지워져서 없다.
        when(proposals.findPlanPeriodsByIds(eq(2L), anyCollection())).thenReturn(List.of(proposal(4462L, 999L, NOV18, NOV18)));

        PlanBriefService.View view = service.load(2L, 2170L);

        assertThat(view.flowPeriods()).isEmpty();
        assertThat(view.effectiveFor(NOV18, NOV18, null)).isEmpty();
        assertThat(view.effectiveFor(NOV18, NOV18, 4462L)).extracting(a -> a.item().id()).containsExactly(1);
        assertThat(view.skippedFor(NOV18, NOV18, null)).containsEntry(BriefApplicability.SKIP_OTHER_FLOW, 2);
    }

    @Test
    void 초안_기간_조회가_실패하면_예전_규칙으로_돈다() {
        PlanBriefMapper mapper = mock(PlanBriefMapper.class);
        AiProposalMapper proposals = mock(AiProposalMapper.class);
        PlanBriefService service = service(mapper, proposals, "2026-11-18T13:10:00Z");
        PlanBrief brief = PlanBrief.builder().briefId(27L).userId(2L).conversationId(2170L).version(9).status("OPEN")
                .items(service.serialize(List.of(scope(1, 4462L, NOV18)))).build();
        when(mapper.findByConversationIdAndUserId(2170L, 2L)).thenReturn(brief);
        when(proposals.findPlanPeriodsByIds(eq(2L), anyCollection())).thenThrow(new IllegalStateException("db"));

        PlanBriefService.View view = service.load(2L, 2170L);

        assertThat(view.flowPeriods()).isEmpty();
        assertThat(view.effectiveFor(NOV18, NOV18, null)).isEmpty();
    }
}
