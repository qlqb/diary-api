package com.jungwoo.project.memo.ai;

import com.fasterxml.jackson.databind.node.TextNode;
import com.jungwoo.project.memo.ai.change.ChangeOp;
import com.jungwoo.project.memo.ai.draft.DraftField;
import com.jungwoo.project.memo.ai.draft.DraftSlotRegistry;
import com.jungwoo.project.memo.ai.draft.DraftState;
import com.jungwoo.project.memo.ai.draft.DraftStatus;
import com.jungwoo.project.memo.ai.draft.DraftTurnResolver;
import com.jungwoo.project.memo.ai.draft.DraftType;
import com.jungwoo.project.memo.ai.draft.FieldSource;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Codex 코드 리뷰 S5(2026-10-26): 도구 단계가 변경을 올린 턴은 일정 후보 승격만 빼고, draft 저장·계획 OFFER는 그대로 둔다.
 * (2026-11-28) 예전에는 변경이 하나라도 있으면 일정·루틴 draft 승격을 전부 뺐다. 이제 묶음과 겹치는 draft만 뺀다.
 */
class ToolTurnDraftPolicyTest {

    private static DraftTurnResolver.Outcome propose(List<DraftState> drafts) {
        return new DraftTurnResolver.Outcome(drafts, Set.of(), DraftTurnResolver.Action.PROPOSE, true, drafts, null,
                "일정 후보를 만들었어요", List.of(), Map.of(), List.of());
    }

    private static ChangeOp op(String type, LocalDate... dates) {
        return new ChangeOp() {
            @Override
            public String type() {
                return type;
            }

            @Override
            public String targetKey() {
                return type + "@" + List.of(dates);
            }

            @Override
            public String summary() {
                return type;
            }

            @Override
            public List<LocalDate> affectedDates() {
                return List.of(dates);
            }
        };
    }

    private static DraftState scheduleOn(String tempId, LocalDate date) {
        DraftState d = DraftState.newDraft(tempId, 1L, 2L, DraftType.CREATE_SCHEDULE, "알바");
        if (date != null) {
            d.getFields().put(DraftSlotRegistry.DATE, new DraftField(TextNode.valueOf(date.toString()), FieldSource.USER, null, false));
        }
        return d;
    }

    @Test
    void 같은_날_만들기_변경과_겹치는_일정_draft는_승격하지_않고_닫으며_모델_답을_쓴다() {
        LocalDate day = LocalDate.of(2026, 11, 30);
        DraftState schedule = scheduleOn("d1", day);
        DraftTurnResolver.Outcome out = AiConversationService.withoutSchedulePromotion(propose(List.of(schedule)),
                List.of(op("COMMITMENT_CREATE", day)));
        assertThat(out.action()).isEqualTo(DraftTurnResolver.Action.CHAT);
        assertThat(out.serverReply()).isNull();
        assertThat(out.touchesDrafts()).isTrue(); // draft 상태는 저장된다
        assertThat(schedule.getStatus()).isEqualTo(DraftStatus.CANCELLED);
    }

    @Test
    void 묶음과_겹치지_않는_일정_draft는_그대로_승격한다() {
        DraftState schedule = scheduleOn("d1", LocalDate.of(2026, 12, 2));
        DraftTurnResolver.Outcome in = propose(List.of(schedule));
        DraftTurnResolver.Outcome out = AiConversationService.withoutSchedulePromotion(in,
                List.of(op("EXECUTION_MOVE", LocalDate.of(2026, 12, 2)), op("COMMITMENT_CREATE", LocalDate.of(2026, 12, 1))));
        assertThat(out).isSameAs(in);
        assertThat(schedule.getStatus()).isNotEqualTo(DraftStatus.CANCELLED);
    }

    @Test
    void 반복_일정_draft는_묶음에_반복_일정_만들기가_있을_때만_뺀다() {
        DraftState routine = DraftState.newDraft("r1", 1L, 2L, DraftType.CREATE_ROUTINE, "알바");
        DraftTurnResolver.Outcome in = propose(List.of(routine));
        assertThat(AiConversationService.withoutSchedulePromotion(in, List.of(op("ROUTINE_SKIP", LocalDate.of(2026, 12, 1)))))
                .isSameAs(in);
        DraftTurnResolver.Outcome out = AiConversationService.withoutSchedulePromotion(in, List.of(op("ROUTINE_CREATE")));
        assertThat(out.action()).isEqualTo(DraftTurnResolver.Action.CHAT);
        assertThat(routine.getStatus()).isEqualTo(DraftStatus.CANCELLED);
    }

    @Test
    void 기간_계획_OFFER는_그대로_둔다() {
        DraftState plan = DraftState.newDraft("d2", 1L, 2L, DraftType.CREATE_PERIOD_PLAN, "계획");
        DraftTurnResolver.Outcome in = propose(List.of(plan));
        assertThat(AiConversationService.withoutSchedulePromotion(in, List.of(op("ROUTINE_CREATE"), op("COMMITMENT_CREATE"))))
                .isSameAs(in);
        assertThat(plan.getStatus()).isNotEqualTo(DraftStatus.CANCELLED);
    }
}
