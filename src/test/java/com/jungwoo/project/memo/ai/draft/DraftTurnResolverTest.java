package com.jungwoo.project.memo.ai.draft;

import com.jungwoo.project.memo.ai.dto.AiTurnStructured;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.List;

import static com.jungwoo.project.memo.ai.draft.DraftFixtures.CONVERSATION_ID;
import static com.jungwoo.project.memo.ai.draft.DraftFixtures.SEMESTER_END;
import static com.jungwoo.project.memo.ai.draft.DraftFixtures.TODAY;
import static com.jungwoo.project.memo.ai.draft.DraftFixtures.byRef;
import static com.jungwoo.project.memo.ai.draft.DraftFixtures.facts;
import static com.jungwoo.project.memo.ai.draft.DraftFixtures.factsWithoutSemesterEnd;
import static com.jungwoo.project.memo.ai.draft.DraftFixtures.input;
import static com.jungwoo.project.memo.ai.draft.DraftFixtures.openPeriodPlan;
import static com.jungwoo.project.memo.ai.draft.DraftFixtures.openRoutine;
import static com.jungwoo.project.memo.ai.draft.DraftFixtures.openSchedule;
import static com.jungwoo.project.memo.ai.draft.DraftFixtures.structured;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * B-8 fixture(실호출 없음). 각 케이스는 "모델 응답 JSON → 서버 결과"를 단언한다. 서버 판정은 순수 함수라
 * DB·Spring 없이 그대로 돈다. 저장·승격은 DraftPromotionServiceTest, 잠금은 AiTurnLifecycleServiceTest.
 */
class DraftTurnResolverTest {

    private static final LocalDateTime T0 = LocalDateTime.of(2026, 9, 8, 1, 0);
    private static final String BASE = "\"decision\":\"ASK_CLARIFICATION\",\"clarifyingQuestion\":\"q?\","
            + "\"proposalItems\":[],\"missingInformation\":[],\"unavailableWindows\":[],\"contextChanges\":[],"
            + "\"scheduleSuggestions\":[]";

    /**
     * #1 첫 문장: create 2개 → 같은 그룹, ROUTINE anchor는 서버 규칙으로 '확인 필요' 표시.
     * (2026-11-28) 확인 필요만 남은 draft도 묻지 않고 함께 제안한다 — 추정 값은 "확인 없이 넣은 값"으로 밝힌다.
     */
    @Test
    void firstUtterance_createsTwoDrafts_proposesBoth_withoutAskingToConfirm() {
        AiTurnStructured s = structured("{" + BASE + ",\"routing\":{\"targets\":[],\"create\":["
                + "{\"draftType\":\"CREATE_ROUTINE\",\"label\":\"수업 전 이동 루틴\",\"sameGroupAs\":null},"
                + "{\"draftType\":\"CREATE_SCHEDULE\",\"label\":\"근무 전 이동 블록\",\"sameGroupAs\":\"new-0\"}]},"
                + "\"draftOps\":["
                + "{\"draftId\":\"new-0\",\"op\":\"SET\",\"field\":\"durationMinutes\",\"value\":60,\"source\":\"USER\"},"
                // 모델은 확인 불필요로 냈지만 발화에 "첫"이 없으므로 서버가 true로 덮는다.
                + "{\"draftId\":\"new-0\",\"op\":\"SET\",\"field\":\"anchor\",\"value\":\"FIRST_CLASS_OF_DAY\",\"source\":\"INFERRED\",\"confirmationRequired\":false},"
                + "{\"draftId\":\"new-1\",\"op\":\"SET\",\"field\":\"durationMinutes\",\"value\":60,\"source\":\"USER\"},"
                + "{\"draftId\":\"new-1\",\"op\":\"SET\",\"field\":\"anchor\",\"value\":\"BEFORE_EACH_WORK_SHIFT\",\"source\":\"INFERRED\",\"confirmationRequired\":false}"
                + "],\"actionHint\":\"ASK\",\"userTriggered\":false}");

        DraftTurnResolver.Outcome out = DraftTurnResolver.resolve(input(List.of(), s, "수업 전마다요?", false, facts()));

        assertThat(out.drafts()).hasSize(2);
        DraftState routine = byRef(out, "new-0");
        DraftState schedule = byRef(out, "new-1");
        assertThat(schedule.getSameGroupAs()).isEqualTo("new-0");
        assertThat(routine.getFields().get(DraftSlotRegistry.ANCHOR).confirmationRequired()).isTrue();
        assertThat(schedule.getFields().get(DraftSlotRegistry.ANCHOR).confirmationRequired()).isFalse();
        assertThat(routine.readiness()).isEqualTo(DraftReadiness.NEEDS_CONFIRM);
        assertThat(schedule.readiness()).isEqualTo(DraftReadiness.READY);
        // 서버가 채운 값
        assertThat(routine.getFields().get(DraftSlotRegistry.START_DATE).source()).isEqualTo(FieldSource.SYSTEM);
        assertThat(routine.getFields().get(DraftSlotRegistry.END_DATE).asLocalDate()).isEqualTo(SEMESTER_END);
        assertThat(routine.getFields().get(DraftSlotRegistry.END_DATE).source()).isEqualTo(FieldSource.DB);
        assertThat(schedule.getFields().get(DraftSlotRegistry.DATE_RANGE).source()).isEqualTo(FieldSource.DEFAULT);

        assertThat(out.action()).isEqualTo(DraftTurnResolver.Action.PROPOSE);
        assertThat(out.proposeDrafts()).containsExactlyInAnyOrder(routine, schedule);
        assertThat(out.askDraft()).isNull();
        assertThat(routine.getAskCount()).isZero();
        assertThat(out.serverReply()).contains("근무 전 이동 블록 후보 2건").contains("확인 없이 넣은 값")
                .doesNotContain("첫 수업 전만요?");
    }

    /** #2 "매일 수업 첫시간에만": anchor USER → 확인 해제 → 종강일 있으면 READY→PROPOSE, 없으면 NEEDS_INPUT. */
    @Test
    void userConfirmsAnchor_readyWithSemesterEnd_needsInputWithout() {
        AiTurnStructured s = structured("{" + BASE + ",\"routing\":{\"targets\":[31],\"create\":[]},"
                + "\"draftOps\":[{\"draftId\":31,\"op\":\"SET\",\"field\":\"anchor\",\"value\":\"FIRST_CLASS_OF_DAY\",\"source\":\"USER\"}],"
                + "\"actionHint\":\"PROPOSE\",\"userTriggered\":false}");

        DraftTurnResolver.Outcome ready = DraftTurnResolver.resolve(
                input(List.of(openRoutine(31, T0, false)), s, "만들게요.", true, facts()));
        assertThat(ready.action()).isEqualTo(DraftTurnResolver.Action.PROPOSE);
        assertThat(byRef(ready, "31").readiness()).isEqualTo(DraftReadiness.READY);
        assertThat(ready.serverReply()).contains("수업 전 이동 루틴 후보 4건");

        DraftState withoutEnd = openRoutine(31, T0, false);
        withoutEnd.getFields().remove(DraftSlotRegistry.END_DATE);
        DraftTurnResolver.Outcome needsInput = DraftTurnResolver.resolve(
                input(List.of(withoutEnd), s, "만들게요.", true, factsWithoutSemesterEnd()));
        assertThat(needsInput.action()).isEqualTo(DraftTurnResolver.Action.ASK);
        assertThat(byRef(needsInput, "31").readiness()).isEqualTo(DraftReadiness.NEEDS_INPUT);
        assertThat(byRef(needsInput, "31").getMissingRequired()).containsExactly(DraftSlotRegistry.END_DATE);
        // 모델 reply가 질문이 아니라 서버 문구로 대체
        assertThat(needsInput.serverReply()).contains("언제까지");
    }

    /** #3 READY인데 모델은 ASK + 질문문 → 서버가 PROPOSE로 뒤집고 모델 reply 폐기. */
    @Test
    void readyDraft_overridesModelAskHint_andDiscardsModelReply() {
        AiTurnStructured s = structured("{" + BASE + ",\"routing\":{\"targets\":[31],\"create\":[]},"
                + "\"draftOps\":[{\"draftId\":31,\"op\":\"SET\",\"field\":\"anchor\",\"value\":\"FIRST_CLASS_OF_DAY\",\"source\":\"USER\"}],"
                + "\"actionHint\":\"ASK\",\"userTriggered\":false}");
        String modelQuestion = "종료일은 언제까지로 할까요?";

        DraftTurnResolver.Outcome out = DraftTurnResolver.resolve(
                input(List.of(openRoutine(31, T0, false)), s, modelQuestion, true, facts()));

        assertThat(out.action()).isEqualTo(DraftTurnResolver.Action.PROPOSE);
        assertThat(out.serverReply()).isNotNull().doesNotContain(modelQuestion);
        assertThat(out.askDraft()).isNull();
    }

    /** #4 "아니다 수업 시작 시각에 맞춰 자동으로": CLEAR startTime + SET anchor 순서 적용. */
    @Test
    void clearThenSetAnchor_appliesInOrder() {
        DraftState fixedTime = openRoutine(31, T0, false);
        fixedTime.getFields().remove(DraftSlotRegistry.ANCHOR);
        fixedTime.getFields().put(DraftSlotRegistry.DAYS_OF_WEEK,
                new DraftField(DraftFixtures.OM.createArrayNode().add("TUESDAY").add("WEDNESDAY"), FieldSource.USER, null, false));
        fixedTime.getFields().put(DraftSlotRegistry.START_TIME,
                new DraftField(com.fasterxml.jackson.databind.node.TextNode.valueOf("09:00"), FieldSource.USER, null, false));
        AiTurnStructured s = structured("{" + BASE + ",\"routing\":{\"targets\":[31],\"create\":[]},\"draftOps\":["
                + "{\"draftId\":31,\"op\":\"CLEAR\",\"field\":\"startTime\"},"
                + "{\"draftId\":31,\"op\":\"SET\",\"field\":\"anchor\",\"value\":\"FIRST_CLASS_OF_DAY\",\"source\":\"INFERRED\",\"confirmationRequired\":true}"
                + "],\"actionHint\":\"ASK\",\"userTriggered\":false}");

        DraftTurnResolver.Outcome out = DraftTurnResolver.resolve(input(List.of(fixedTime), s, "첫 수업 전만요?", false, facts()));

        DraftState d = byRef(out, "31");
        assertThat(d.getFields()).doesNotContainKey(DraftSlotRegistry.START_TIME);
        assertThat(d.getFields().get(DraftSlotRegistry.ANCHOR).asText()).isEqualTo(DraftSlotRegistry.ANCHOR_FIRST_CLASS_OF_DAY);
        assertThat(d.getMissingRequired()).isEmpty();
        assertThat(d.readiness()).isEqualTo(DraftReadiness.NEEDS_CONFIRM);
        // (2026-11-28) 확인만 남았으면 묻지 않고 제안한다.
        assertThat(out.action()).isEqualTo(DraftTurnResolver.Action.PROPOSE);
    }

    /** #5 (가장 중요) PERIOD_PLAN draft에서 "그냥 루틴만 만들어줘" → RETYPE → intensity가 사라진다(모델이 CLEAR를 안 냈어도). */
    @Test
    void retypeToRoutine_dropsIntensity_evenWithoutClear() {
        AiTurnStructured s = structured("{" + BASE + ",\"routing\":{\"targets\":[40],\"create\":[]},\"draftOps\":["
                + "{\"draftId\":40,\"op\":\"RETYPE\",\"draftType\":\"CREATE_ROUTINE\"},"
                + "{\"draftId\":40,\"op\":\"SET\",\"field\":\"durationMinutes\",\"value\":60,\"source\":\"USER\"},"
                + "{\"draftId\":40,\"op\":\"SET\",\"field\":\"anchor\",\"value\":\"FIRST_CLASS_OF_DAY\",\"source\":\"INFERRED\",\"confirmationRequired\":true}"
                + "],\"actionHint\":\"ASK\",\"userTriggered\":false}");

        DraftTurnResolver.Outcome out = DraftTurnResolver.resolve(
                input(List.of(openPeriodPlan(40, T0)), s, "첫 수업 전만요?", false, facts()));

        DraftState d = byRef(out, "40");
        assertThat(d.getType()).isEqualTo(DraftType.CREATE_ROUTINE);
        assertThat(d.getFields()).doesNotContainKey(DraftSlotRegistry.INTENSITY);
        // 새 타입에도 있는 startDate/endDate(USER)는 살아남는다.
        assertThat(d.getFields().get(DraftSlotRegistry.START_DATE).source()).isEqualTo(FieldSource.USER);
        assertThat(d.getMissingRequired()).isEmpty();
        assertThat(out.action()).isEqualTo(DraftTurnResolver.Action.PROPOSE);
    }

    /** #6 userTriggered + NEEDS_CONFIRM 1개 → PROPOSE, assumedFields=anchor, fieldNotes=DB/SYSTEM. 정상 READY는 assumed 비어 있음. */
    @Test
    void userTriggered_proposesUnconfirmed_withAssumedFields() {
        AiTurnStructured s = structured("{" + BASE + ",\"routing\":{\"targets\":[31],\"create\":[]},\"draftOps\":[],"
                + "\"actionHint\":\"PROPOSE\",\"userTriggered\":true}");
        DraftTurnResolver.Outcome out = DraftTurnResolver.resolve(
                input(List.of(openRoutine(31, T0, false)), s, "만들게요.", false, facts()));

        assertThat(out.action()).isEqualTo(DraftTurnResolver.Action.PROPOSE);
        DraftState d = byRef(out, "31");
        assertThat(out.proposeDrafts()).containsExactly(d);
        assertThat(out.serverReply()).contains("확인 없이 넣은 값");
        var built = DraftProposalBuilder.build(d, facts(), DraftFixtures.OM);
        assertThat(built).hasSize(4);
        var payload = built.get(0).payload();
        assertThat(payload.get(DraftProposalBuilder.ASSUMED_FIELDS_KEY)).hasSize(1);
        assertThat(payload.get(DraftProposalBuilder.ASSUMED_FIELDS_KEY).get(0).get("field").asText()).isEqualTo("anchor");
        assertThat(payload.get(DraftProposalBuilder.FIELD_NOTES_KEY).findValuesAsText("field"))
                .containsExactlyInAnyOrder("title", "startDate", "endDate", "classDaysOnly");
        assertThat(payload.get(DraftProposalBuilder.FIELD_NOTES_KEY).findValuesAsText("reason"))
                .contains(DraftSlotRegistry.REASON_ACTIVE_SEMESTER_END, DraftSlotRegistry.REASON_CURRENT_DATE);

        // 정상 READY 경로(#2): assumedFields 빈 배열, fieldNotes에 endDate/startDate
        DraftState confirmed = openRoutine(31, T0, true);
        DraftTurnResolver.Outcome readyOut = DraftTurnResolver.resolve(input(List.of(confirmed), structured(
                "{" + BASE + ",\"routing\":{\"targets\":[31],\"create\":[]},\"draftOps\":[],\"actionHint\":\"PROPOSE\",\"userTriggered\":false}"),
                "만들게요.", true, facts()));
        assertThat(readyOut.action()).isEqualTo(DraftTurnResolver.Action.PROPOSE);
        var readyPayload = DraftProposalBuilder.build(byRef(readyOut, "31"), facts(), DraftFixtures.OM).get(0).payload();
        assertThat(readyPayload.get(DraftProposalBuilder.ASSUMED_FIELDS_KEY)).isEmpty();
        assertThat(readyPayload.get(DraftProposalBuilder.FIELD_NOTES_KEY).findValuesAsText("field"))
                .contains("startDate", "endDate");
    }

    /** #7 userTriggered + NEEDS_INPUT → PROPOSE 안 함, 서버 문구로 누락만 되물음. */
    @Test
    void userTriggered_needsInput_asksOnlyMissing() {
        DraftState noDuration = openRoutine(31, T0, true);
        noDuration.getFields().remove(DraftSlotRegistry.DURATION_MINUTES);
        AiTurnStructured s = structured("{" + BASE + ",\"routing\":{\"targets\":[31],\"create\":[]},\"draftOps\":[],"
                + "\"actionHint\":\"PROPOSE\",\"userTriggered\":true}");

        DraftTurnResolver.Outcome out = DraftTurnResolver.resolve(input(List.of(noDuration), s, "만들게요.", true, facts()));

        assertThat(out.action()).isEqualTo(DraftTurnResolver.Action.ASK);
        assertThat(out.proposeDrafts()).isEmpty();
        assertThat(out.serverReply()).contains("길이만 알려주시면 이어서 만들게요");
        assertThat(byRef(out, "31").getAskCount()).isEqualTo(1);
    }

    /**
     * #8 (2026-11-28) 확인만 남은 draft(NEEDS_CONFIRM)는 첫 턴부터 제안한다 — 예전에는 세 번 묻고 나서야 승격했다(대화 2181:
     * "시작일을 2026-11-28로 하면 될까요?" ×3). 값이 아예 없는 NEEDS_INPUT은 여전히 묻는다.
     */
    @Test
    void needsConfirm_isProposedRightAway_needsInputStillAsks() {
        AiTurnStructured both = structured("{" + BASE + ",\"routing\":{\"targets\":[31,32],\"create\":[]},\"draftOps\":[],"
                + "\"actionHint\":\"ASK\",\"userTriggered\":false}");
        DraftState a = openRoutine(31, T0, false);
        DraftState b = openRoutine(32, T0.plusMinutes(1), false);
        b.setLabel("두 번째 루틴");
        DraftTurnResolver.Outcome out = DraftTurnResolver.resolve(input(List.of(a, b), both, "네", false, facts()));
        assertThat(out.action()).isEqualTo(DraftTurnResolver.Action.PROPOSE);
        assertThat(out.proposeDrafts()).containsExactlyInAnyOrder(a, b);
        assertThat(out.askDraft()).isNull();
        assertThat(a.getAskCount()).isZero();

        DraftState noDuration = openRoutine(33, T0, true);
        noDuration.getFields().remove(DraftSlotRegistry.DURATION_MINUTES);
        AiTurnStructured one = structured("{" + BASE + ",\"routing\":{\"targets\":[33],\"create\":[]},\"draftOps\":[],"
                + "\"actionHint\":\"ASK\",\"userTriggered\":false}");
        DraftTurnResolver.Outcome stillAsk = DraftTurnResolver.resolve(input(List.of(noDuration), one, "몇 분?", true, facts()));
        assertThat(stillAsk.action()).isEqualTo(DraftTurnResolver.Action.ASK);
        assertThat(stillAsk.proposeDrafts()).isEmpty();
    }

    /** #9 "둘 다 30분으로": targets=[31,32], 두 draft 모두 durationMinutes=30. */
    @Test
    void bothTargets_updateBothDrafts() {
        AiTurnStructured s = structured("{" + BASE + ",\"routing\":{\"targets\":[31,32],\"create\":[]},\"draftOps\":["
                + "{\"draftId\":31,\"op\":\"SET\",\"field\":\"durationMinutes\",\"value\":30,\"source\":\"USER\"},"
                + "{\"draftId\":32,\"op\":\"SET\",\"field\":\"durationMinutes\",\"value\":30,\"source\":\"USER\"}"
                + "],\"actionHint\":\"PROPOSE\",\"userTriggered\":false}");

        DraftTurnResolver.Outcome out = DraftTurnResolver.resolve(
                input(List.of(openRoutine(31, T0, true), openSchedule(32, T0)), s, "네.", true, facts()));

        assertThat(byRef(out, "31").getFields().get(DraftSlotRegistry.DURATION_MINUTES).asInt()).isEqualTo(30);
        assertThat(byRef(out, "32").getFields().get(DraftSlotRegistry.DURATION_MINUTES).asInt()).isEqualTo(30);
        assertThat(out.effectiveTargets()).containsExactlyInAnyOrder("31", "32");
        assertThat(out.action()).isEqualTo(DraftTurnResolver.Action.PROPOSE);
        assertThat(out.proposeDrafts()).hasSize(2);
    }

    /** §7: targets를 비우고 draftOps에만 draftId → draftOps 참조를 targets로 간주. 없는 draftId는 그 op만 버린다. */
    @Test
    void emptyTargets_useDraftOpsRefs_andDropUnknownIds() {
        AiTurnStructured s = structured("{" + BASE + ",\"routing\":{\"targets\":[],\"create\":[]},\"draftOps\":["
                + "{\"draftId\":31,\"op\":\"SET\",\"field\":\"durationMinutes\",\"value\":45,\"source\":\"USER\"},"
                + "{\"draftId\":999,\"op\":\"SET\",\"field\":\"durationMinutes\",\"value\":45,\"source\":\"USER\"},"
                // 모델이 낼 수 없는 출처 → 버림
                + "{\"draftId\":31,\"op\":\"SET\",\"field\":\"endDate\",\"value\":\"2026-11-30\",\"source\":\"DB\"}"
                + "],\"actionHint\":\"PROPOSE\",\"userTriggered\":false}");

        DraftTurnResolver.Outcome out = DraftTurnResolver.resolve(input(List.of(openRoutine(31, T0, true)), s, "네.", true, facts()));

        assertThat(out.effectiveTargets()).containsExactly("31");
        assertThat(byRef(out, "31").getFields().get(DraftSlotRegistry.DURATION_MINUTES).asInt()).isEqualTo(45);
        assertThat(byRef(out, "31").getFields().get(DraftSlotRegistry.END_DATE).asLocalDate()).isEqualTo(SEMESTER_END);
        assertThat(out.notes()).anyMatch(n -> n.contains("999")).anyMatch(n -> n.contains("DB"));
    }

    /** 일정 요청과 무관한 턴: targets도 create도 없음 → CHAT, 저장할 draft 없음. */
    @Test
    void noRoutingSignals_isChat() {
        AiTurnStructured s = structured("{" + BASE + ",\"routing\":{\"targets\":[],\"create\":[]},\"draftOps\":[],"
                + "\"actionHint\":\"CHAT\",\"userTriggered\":false}");
        DraftTurnResolver.Outcome out = DraftTurnResolver.resolve(input(List.of(openRoutine(31, T0, false)), s, "안녕!", false, facts()));
        assertThat(out.action()).isEqualTo(DraftTurnResolver.Action.CHAT);
        assertThat(out.touchesDrafts()).isFalse();
    }

    /** CANCEL은 즉시 CANCELLED이고 그 draft는 readiness 검사에서 빠진다. */
    @Test
    void cancel_marksCancelled() {
        AiTurnStructured s = structured("{" + BASE + ",\"routing\":{\"targets\":[32],\"create\":[]},\"draftOps\":["
                + "{\"draftId\":32,\"op\":\"CANCEL\"}],\"actionHint\":\"CHAT\",\"userTriggered\":false}");
        DraftTurnResolver.Outcome out = DraftTurnResolver.resolve(input(List.of(openSchedule(32, T0)), s, "알겠어요.", false, facts()));
        assertThat(byRef(out, "32").getStatus()).isEqualTo(DraftStatus.CANCELLED);
        assertThat(out.action()).isEqualTo(DraftTurnResolver.Action.CHAT);
        assertThat(out.touchesDrafts()).isTrue();
    }

    /** READY 기간 계획 draft → PROPOSE(OFFER 경로). conversationId는 fixture 그대로. */
    @Test
    void periodPlanReady_isProposedAsOffer() {
        DraftState plan = openPeriodPlan(40, T0);
        plan.getFields().put(DraftSlotRegistry.INTENSITY, new DraftField(
                com.fasterxml.jackson.databind.node.TextNode.valueOf("NORMAL"), FieldSource.USER, null, false));
        AiTurnStructured s = structured("{" + BASE + ",\"routing\":{\"targets\":[40],\"create\":[]},\"draftOps\":[],"
                + "\"actionHint\":\"PROPOSE\",\"userTriggered\":false}");
        DraftTurnResolver.Outcome out = DraftTurnResolver.resolve(input(List.of(plan), s, "네.", false, facts()));
        assertThat(out.action()).isEqualTo(DraftTurnResolver.Action.PROPOSE);
        assertThat(out.periodPlanProposal()).isSameAs(byRef(out, "40"));
        assertThat(out.serverReply()).contains(DraftTurnResolver.PERIOD_PLAN_OFFER_LINE);
        assertThat(plan.getConversationId()).isEqualTo(CONVERSATION_ID);
        assertThat(plan.getFields().get(DraftSlotRegistry.START_DATE).asLocalDate()).isEqualTo(TODAY);
    }

    // ---- 강도(2026-11-29): 상담 AI가 추정하고, 확신이 낮을 때만 한 번 묻는다 ----

    private static DraftState planWithIntensity(String value, FieldSource source, String reason, boolean lowConfidence) {
        DraftState plan = openPeriodPlan(40, T0);
        plan.getFields().put(DraftSlotRegistry.INTENSITY, new DraftField(
                com.fasterxml.jackson.databind.node.TextNode.valueOf(value), source, reason, lowConfidence));
        return plan;
    }

    private static AiTurnStructured targetPlan40() {
        return structured("{" + BASE + ",\"routing\":{\"targets\":[40],\"create\":[]},\"draftOps\":[],"
                + "\"actionHint\":\"PROPOSE\",\"userTriggered\":false}");
    }

    /**
     * (2026-11-29) 예전(11-28)에는 확인만 남은 draft를 전부 바로 제안했다. 이제 기간 계획의 강도가 확신 낮은 추정이면 제안하지 않고
     * 한 번 묻는다 — 추정이 첫 버튼이고, 근거가 질문 앞에 붙는다.
     */
    @Test
    void lowConfidenceInferredIntensity_asksOnce_withGuessFirst() {
        DraftState plan = planWithIntensity("HIGH", FieldSource.INFERRED, "시험 대비라", true);

        DraftTurnResolver.Outcome out = DraftTurnResolver.resolve(input(List.of(plan), targetPlan40(), "네.", false, facts()));

        assertThat(out.action()).isEqualTo(DraftTurnResolver.Action.ASK);
        assertThat(out.proposeDrafts()).isEmpty();
        assertThat(out.serverReply()).isEqualTo("시험 대비라 '많이'로 보려는데 어떻게 할까요?");
        assertThat(out.quickReplies()).containsExactly("많이", "꽉 채우기", "적당히", "널널하게");
        assertThat(DraftTurnResolver.intensityAsked(byRef(out, "40"))).isTrue();
    }

    /** 모델이 질문을 냈어도 강도 질문은 서버 문구다(버튼과 맞아야 한다). */
    @Test
    void lowConfidenceIntensity_ignoresModelQuestion() {
        DraftState plan = planWithIntensity("LIGHT", FieldSource.INFERRED, null, true);

        DraftTurnResolver.Outcome out = DraftTurnResolver.resolve(
                input(List.of(plan), targetPlan40(), "얼마나 할래요?", false, facts()));

        assertThat(out.serverReply()).isEqualTo("'널널하게'로 보려는데 어떻게 할까요?");
        assertThat(out.quickReplies()).containsExactly("널널하게", "꽉 채우기", "많이", "적당히");
    }

    /** 한 번 물은 뒤에는 추정이 여전히 확신 낮음이어도 다시 묻지 않고 제안한다. 강도는 근거와 함께 한 줄로 밝힌다. */
    @Test
    void afterAskedOnce_proposesWithoutAskingAgain() {
        DraftState plan = planWithIntensity("HIGH", FieldSource.INFERRED, "시험 대비라", true);
        DraftTurnResolver.markIntensityAsked(plan);

        DraftTurnResolver.Outcome out = DraftTurnResolver.resolve(input(List.of(plan), targetPlan40(), "음.", false, facts()));

        assertThat(out.action()).isEqualTo(DraftTurnResolver.Action.PROPOSE);
        assertThat(out.periodPlanProposal()).isSameAs(byRef(out, "40"));
        assertThat(out.serverReply()).contains(DraftTurnResolver.PERIOD_PLAN_OFFER_LINE)
                .contains("시험 대비라 '많이'로 봤어요.")
                .doesNotContain("어떻게 할까요?");
    }

    /** 확신 높은 추정은 묻지 않고 제안하고, 근거와 함께 한 줄로 밝힌다("시험 대비라 '꽉 채우기'로 봤어요."). */
    @Test
    void highConfidenceInferredIntensity_proposesAndSaysWhy() {
        DraftState plan = planWithIntensity("FOCUSED", FieldSource.INFERRED, "시험 대비라", false);

        DraftTurnResolver.Outcome out = DraftTurnResolver.resolve(input(List.of(plan), targetPlan40(), "네.", false, facts()));

        assertThat(out.action()).isEqualTo(DraftTurnResolver.Action.PROPOSE);
        assertThat(out.serverReply()).contains("시험 대비라 '꽉 채우기'로 봤어요.");
        assertThat(DraftTurnResolver.intensityAsked(byRef(out, "40"))).isFalse();
    }

    /** 사용자가 고른 강도(USER)는 묻지도, 따로 밝히지도 않는다. */
    @Test
    void userChosenIntensity_isNotAskedNorAnnounced() {
        DraftState plan = planWithIntensity("HIGH", FieldSource.USER, null, false);

        DraftTurnResolver.Outcome out = DraftTurnResolver.resolve(input(List.of(plan), targetPlan40(), "많이", false, facts()));

        assertThat(out.action()).isEqualTo(DraftTurnResolver.Action.PROPOSE);
        assertThat(out.serverReply()).doesNotContain("봤어요").doesNotContain("어떻게 할까요?");
    }

    /** "바로 만들어"(userTriggered)면 확신이 낮아도 묻지 않는다. */
    @Test
    void userTriggered_skipsIntensityAsk() {
        DraftState plan = planWithIntensity("NORMAL", FieldSource.INFERRED, null, true);
        AiTurnStructured s = structured("{" + BASE + ",\"routing\":{\"targets\":[40],\"create\":[]},\"draftOps\":[],"
                + "\"actionHint\":\"PROPOSE\",\"userTriggered\":true}");

        DraftTurnResolver.Outcome out = DraftTurnResolver.resolve(input(List.of(plan), s, "그냥 만들어", false, facts()));

        assertThat(out.action()).isEqualTo(DraftTurnResolver.Action.PROPOSE);
        assertThat(out.serverReply()).contains("강도는 '적당히'로 봤어요.");
    }

    /**
     * 추정조차 없으면(강도 비어 있음) 네 단계를 기본 순서로 묻는다. (2026-11-29) 예전에는 꽉 채우기 / 적당히 / 널널하게 셋이었다.
     */
    @Test
    void missingIntensity_asksWithDefaultOrder_thenFallsBackToDefaultInsteadOfAskingAgain() {
        DraftState plan = openPeriodPlan(40, T0);
        plan.getFields().remove(DraftSlotRegistry.INTENSITY);

        DraftTurnResolver.Outcome first = DraftTurnResolver.resolve(input(List.of(plan), targetPlan40(), "계획 짜줘", false, facts()));

        assertThat(first.action()).isEqualTo(DraftTurnResolver.Action.ASK);
        assertThat(first.serverReply()).isEqualTo(
                "이번 계획은 시간을 얼마나 채울까요? 꽉 채우기 / 많이 / 적당히 / 널널하게 중에 골라 주세요.");
        assertThat(first.quickReplies()).containsExactly("꽉 채우기", "많이", "적당히", "널널하게");
        DraftState asked = byRef(first, "40");
        assertThat(DraftTurnResolver.intensityAsked(asked)).isTrue();

        // 다음 턴에도 답이 없으면 다시 묻지 않고 기본 강도(적당히)로 채워 제안한다.
        DraftTurnResolver.Outcome second = DraftTurnResolver.resolve(input(List.of(asked), targetPlan40(), "글쎄", false, facts()));

        assertThat(second.action()).isEqualTo(DraftTurnResolver.Action.PROPOSE);
        DraftField filled = byRef(second, "40").getFields().get(DraftSlotRegistry.INTENSITY);
        assertThat(filled.asText()).isEqualTo("NORMAL");
        assertThat(filled.source()).isEqualTo(FieldSource.DEFAULT);
        assertThat(second.serverReply()).contains("강도는 답이 없어서 '적당히'로 잡았어요.");
    }

    /** 모델이 SET에 실은 근거(reason)는 draft 필드에 남는다 — 질문과 제안 문구가 그 근거를 쓴다. */
    @Test
    void setOp_keepsReason() {
        DraftState plan = openPeriodPlan(40, T0);
        plan.getFields().remove(DraftSlotRegistry.INTENSITY);
        AiTurnStructured s = structured("{" + BASE + ",\"routing\":{\"targets\":[40],\"create\":[]},\"draftOps\":["
                + "{\"draftId\":40,\"op\":\"SET\",\"field\":\"intensity\",\"value\":\"HIGH\",\"source\":\"INFERRED\","
                + "\"confirmationRequired\":true,\"reason\":\"기말 대비라\"}],"
                + "\"actionHint\":\"PROPOSE\",\"userTriggered\":false}");

        DraftTurnResolver.Outcome out = DraftTurnResolver.resolve(input(List.of(plan), s, "음.", false, facts()));

        assertThat(byRef(out, "40").getFields().get(DraftSlotRegistry.INTENSITY).reason()).isEqualTo("기말 대비라");
        assertThat(out.serverReply()).isEqualTo("기말 대비라 '많이'로 보려는데 어떻게 할까요?");
    }

    /** 강도를 물었다는 표시는 모델이 SET할 수 없고, 같은 타입으로 RETYPE해도 남는다. */
    @Test
    void intensityAskedMarker_isServerOnly() {
        assertThat(DraftSlotRegistry.allowedFields(DraftType.CREATE_PERIOD_PLAN))
                .doesNotContain(DraftSlotRegistry.INTENSITY_ASKED);
        DraftState plan = openPeriodPlan(40, T0);
        DraftTurnResolver.markIntensityAsked(plan);
        plan.retype(DraftType.CREATE_PERIOD_PLAN);
        assertThat(DraftTurnResolver.intensityAsked(plan)).isTrue();
        plan.retype(DraftType.CREATE_ROUTINE);
        assertThat(plan.getFields()).doesNotContainKey(DraftSlotRegistry.INTENSITY_ASKED);
    }
}
