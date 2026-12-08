package com.jungwoo.project.memo.plan.generation;

import com.jungwoo.project.memo.ai.domain.ProposalOperation;
import com.jungwoo.project.memo.ai.dto.ProposalAdjustment;
import com.jungwoo.project.memo.course.domain.Course;
import com.jungwoo.project.memo.execution.domain.ExecutionItem;
import com.jungwoo.project.memo.execution.domain.ExecutionStatus;
import com.jungwoo.project.memo.execution.domain.PlacementType;
import com.jungwoo.project.memo.plan.domain.ActionType;
import com.jungwoo.project.memo.plan.domain.Treatment;
import com.jungwoo.project.memo.plan.dto.PlanDraftAiResult;
import com.jungwoo.project.memo.plan.provenance.PlanProvenance;
import com.jungwoo.project.memo.plan.provenance.ProvenanceCollector;
import com.jungwoo.project.memo.plan.provenance.ProvenanceRepresentation;
import com.jungwoo.project.memo.plan.provenance.ProvenanceSourceType;
import com.jungwoo.project.memo.relation.PlanRelation;
import com.jungwoo.project.memo.relation.RelationBasis;
import com.jungwoo.project.memo.relation.RelationKind;
import com.jungwoo.project.memo.relation.RelationTargetType;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 모델 출력을 서버가 아는 사실과 대조한다. 관계(설계 23번, 2026-12-08)는 이번 회차에 준 일정·수업·과제 줄을 가리키거나 근거 줄이
 * 있는 시각일 때만 받는다 — AI의 완료 목표(targetCompleteAt)는 더 마감이 되지 않는다. 학습 항목 연결은 인용에서 온다. 기존 항목
 * 결정은 이 기간의 계획 항목만 조정한다.
 */
class PlanResultNormalizerTest {

    private static final LocalDate START = LocalDate.of(2026, 9, 14);
    private static final LocalDate END = LocalDate.of(2026, 9, 20);
    private static final LocalDateTime NOW = LocalDateTime.of(2026, 9, 14, 9, 0);
    private static final List<Course> COURSES = List.of(Course.builder().courseId(1L).title("자료구조").build());

    private final ProvenanceCollector collector = new ProvenanceCollector("gen-1", NOW, "Asia/Seoul", START, END, "AI", "m");

    @Test
    void 예전_마감_참조는_앞_관계가_되고_AI_완료_목표와_모르는_참조는_버린다() {
        String classRef = collector.mark(ProvenanceSourceType.NEXT_CLASS, 3L, null, null, ProvenanceRepresentation.SELECTED_FIELDS,
                Map.of(), "다음 수업").refId();
        String topicRef = collector.mark(ProvenanceSourceType.TOPIC, 44L, null, null, ProvenanceRepresentation.SELECTED_FIELDS,
                Map.of("title", "재귀"), "재귀").refId();
        String assignmentRef = collector.mark(ProvenanceSourceType.ASSIGNMENT, 9L, null, null,
                ProvenanceRepresentation.SELECTED_FIELDS, Map.of(), "과제").refId();
        Map<String, PlanResultNormalizer.DeadlineFact> facts = Map.of(
                classRef, new PlanResultNormalizer.DeadlineFact("CLASS", LocalDateTime.of(2026, 9, 16, 14, 0), null,
                        RelationTargetType.ROUTINE, 3L, LocalDate.of(2026, 9, 16), LocalDateTime.of(2026, 9, 16, 17, 0), "자료구조"),
                assignmentRef, new PlanResultNormalizer.DeadlineFact("ASSIGNMENT", null, LocalDate.of(2026, 9, 18),
                        RelationTargetType.ASSIGNMENT, 9L, null, null, "과제 2"));
        PlanDraftAiResult ai = new PlanDraftAiResult("t", null, null, null, null, List.of(
                item("수업 전 재귀", List.of(topicRef), classRef, null),
                item("과제 준비", List.of(topicRef), assignmentRef, null),
                item("제안 목표", List.of(), null, "2026-09-17T21:00"),
                item("지난 목표", List.of(), null, "2026-09-10T21:00"),
                item("없는 참조", List.of(), "s99", null)), null, null);

        PlanResultNormalizer.Normalized out = PlanResultNormalizer.normalize(ai, START, END, NOW, COURSES, collector.build(),
                facts, Map.of(), List.of(), List.of());

        // 수업 줄: 그 회차(반복 일정 3번의 9/16)에 건 앞 관계. 호환 마감은 수업 시작이다.
        assertThat(out.items().get(0).relations()).singleElement().satisfies(r -> {
            assertThat(r.kind()).isEqualTo(RelationKind.BEFORE);
            assertThat(r.targetType()).isEqualTo(RelationTargetType.ROUTINE);
            assertThat(r.routineId()).isEqualTo(3L);
            assertThat(r.sourceDate()).isEqualTo(LocalDate.of(2026, 9, 16));
            assertThat(r.targetStartAt()).isEqualTo(LocalDateTime.of(2026, 9, 16, 14, 0));
            assertThat(r.targetEndAt()).isEqualTo(LocalDateTime.of(2026, 9, 16, 17, 0));
            assertThat(r.basis()).isEqualTo(RelationBasis.PLAN_AI);
        });
        assertThat(out.items().get(0).deadlineAt()).isEqualTo(LocalDateTime.of(2026, 9, 16, 14, 0));
        assertThat(out.items().get(0).deadlineSource()).isEqualTo("CLASS");
        assertThat(out.items().get(0).topicId()).isEqualTo(44L);
        assertThat(out.items().get(0).courseId()).isEqualTo(1L);
        // 날짜만 있는 과제: 그다음 날 0시 전. 계획 끝날로 채우던 deadlineDate는 배치 구간 힌트일 뿐이다.
        assertThat(out.items().get(1).relations()).singleElement().satisfies(r -> {
            assertThat(r.targetType()).isEqualTo(RelationTargetType.ASSIGNMENT);
            assertThat(r.assignmentId()).isEqualTo(9L);
            assertThat(r.targetStartAt()).isEqualTo(LocalDateTime.of(2026, 9, 19, 0, 0));
        });
        assertThat(out.items().get(1).deadlineAt()).isEqualTo(LocalDateTime.of(2026, 9, 19, 0, 0));
        assertThat(out.items().get(1).deadlineSource()).isEqualTo("ASSIGNMENT");
        // AI의 완료 목표는 근거가 아니다 — 마감도 관계도 만들지 않는다.
        assertThat(out.items().get(2).relations()).isEmpty();
        assertThat(out.items().get(2).deadlineAt()).isNull();
        assertThat(out.items().get(2).deadlineSource()).isNull();
        assertThat(out.evidence().get(2).aiEstimates()).noneMatch(e -> e.contains("완료 목표"));
        assertThat(out.items().get(3).deadlineAt()).isNull();
        assertThat(out.items().get(3).deadlineSource()).isNull();
        assertThat(out.items().get(4).relations()).isEmpty();
        assertThat(out.items().get(4).deadlineAt()).isNull();
        assertThat(out.evidence().get(4).unknownRefCount()).isEqualTo(1);
    }

    @Test
    void 등록된_일정_줄을_가리키면_그_일정에_앞뒤_관계를_걸고_AI가_붙인_이름을_쓴다() {
        // 12/7 실험의 사례: 사용자가 "시간표 그대로 시험"이라고 해서 AI가 수업 칸(=시험)을 가리켰는데 예전 서버는 버렸다.
        String examRef = collector.mark(ProvenanceSourceType.ROUTINE_OCCURRENCE, 3L, null, null,
                ProvenanceRepresentation.SELECTED_FIELDS, Map.of(), "9/17 수 14:00~17:00 자료구조").refId();
        String meetupRef = collector.mark(ProvenanceSourceType.COMMITMENT, 5L, null, null,
                ProvenanceRepresentation.SELECTED_FIELDS, Map.of(), "9/18 목 19:00~21:00 스터디").refId();
        Map<String, PlanResultNormalizer.DeadlineFact> facts = Map.of(
                examRef, new PlanResultNormalizer.DeadlineFact("SCHEDULE", LocalDateTime.of(2026, 9, 17, 14, 0), null,
                        RelationTargetType.ROUTINE, 3L, LocalDate.of(2026, 9, 17), LocalDateTime.of(2026, 9, 17, 17, 0), "자료구조"),
                meetupRef, new PlanResultNormalizer.DeadlineFact("SCHEDULE", LocalDateTime.of(2026, 9, 18, 19, 0), null,
                        RelationTargetType.COMMITMENT, 5L, null, LocalDateTime.of(2026, 9, 18, 21, 0), "스터디"));
        PlanDraftAiResult ai = new PlanDraftAiResult("t", null, null, null, null, List.of(
                withRelations("시험 대비 총정리", new PlanDraftAiResult.RawRelation("BEFORE", examRef, null, null, "자료구조 시험")),
                withRelations("스터디 뒤 정리", new PlanDraftAiResult.RawRelation("AFTER", meetupRef, null, null, null))), null, null);

        PlanResultNormalizer.Normalized out = PlanResultNormalizer.normalize(ai, START, END, NOW, COURSES, collector.build(),
                facts, Map.of(), List.of(), List.of());

        PlanRelation exam = out.items().get(0).relations().get(0);
        assertThat(exam.label()).isEqualTo("자료구조 시험");
        assertThat(exam.targetTitle()).isEqualTo("자료구조");
        assertThat(exam.targetKey()).isEqualTo("ROUTINE:3:2026-09-17");
        assertThat(out.items().get(0).deadlineAt()).isEqualTo(LocalDateTime.of(2026, 9, 17, 14, 0));
        assertThat(out.items().get(0).deadlineSource()).isEqualTo("SCHEDULE");
        assertThat(out.evidence().get(0).aiEstimates()).anyMatch(e -> e.contains("자료구조 시험(9/17 목 14:00) 전에 끝내야 한다고 봄"));

        PlanRelation after = out.items().get(1).relations().get(0);
        assertThat(after.kind()).isEqualTo(RelationKind.AFTER);
        assertThat(after.commitmentId()).isEqualTo(5L);
        assertThat(after.displayName()).as("이름이 없으면 일정의 원래 제목").isEqualTo("스터디");
        // 뒤 관계만 있으면 마감은 없다.
        assertThat(out.items().get(1).deadlineAt()).isNull();
        assertThat(out.items().get(1).deadlineSource()).isNull();
    }

    @Test
    void 일정이_아닌_시각은_그_시각을_말한_입력_줄이_있을_때만_관계가_된다() {
        String saidRef = collector.mark(ProvenanceSourceType.USER_CONTEXT, 70L, null, null,
                ProvenanceRepresentation.SELECTED_FIELDS, Map.of(), "금요일 18시에 발표 리허설").refId();
        PlanDraftAiResult ai = new PlanDraftAiResult("t", null, null, null, null, List.of(
                withRelations("리허설 전 슬라이드", new PlanDraftAiResult.RawRelation("BEFORE", null, "2026-09-18T18:00", saidRef, "발표 리허설")),
                withRelations("근거 없는 시각", new PlanDraftAiResult.RawRelation("BEFORE", null, "2026-09-18T18:00", null, "목표")),
                withRelations("모르는 근거", new PlanDraftAiResult.RawRelation("BEFORE", null, "2026-09-18T18:00", "s77", null))), null, null);

        PlanResultNormalizer.Normalized out = PlanResultNormalizer.normalize(ai, START, END, NOW, COURSES, collector.build(),
                Map.of(), Map.of(), List.of(), List.of());

        assertThat(out.items().get(0).relations()).singleElement().satisfies(r -> {
            assertThat(r.targetType()).isEqualTo(RelationTargetType.TIME);
            assertThat(r.targetStartAt()).isEqualTo(LocalDateTime.of(2026, 9, 18, 18, 0));
            assertThat(r.label()).isEqualTo("발표 리허설");
        });
        assertThat(out.items().get(0).deadlineSource()).isEqualTo("TIME");
        assertThat(out.items().get(1).relations()).as("네가 정한 완료 목표를 마감으로 만들지 않는다").isEmpty();
        assertThat(out.evidence().get(1).unknownRefCount()).isZero();
        assertThat(out.items().get(2).relations()).isEmpty();
        assertThat(out.evidence().get(2).unknownRefCount()).isEqualTo(1);
    }

    @Test
    void 이미_시작한_대상의_앞_관계는_버리고_같은_대상은_한_번만_항목당_넷까지() {
        Map<String, PlanResultNormalizer.DeadlineFact> facts = new java.util.LinkedHashMap<>();
        List<PlanDraftAiResult.RawRelation> raws = new java.util.ArrayList<>();
        String pastRef = collector.mark(ProvenanceSourceType.COMMITMENT, 1L, null, null,
                ProvenanceRepresentation.SELECTED_FIELDS, Map.of(), "지난 약속").refId();
        facts.put(pastRef, new PlanResultNormalizer.DeadlineFact("SCHEDULE", NOW.minusHours(1), null,
                RelationTargetType.COMMITMENT, 1L, null, NOW, "지난 약속"));
        raws.add(new PlanDraftAiResult.RawRelation("BEFORE", pastRef, null, null, null));
        for (long id = 2; id <= 7; id++) {
            String ref = collector.mark(ProvenanceSourceType.COMMITMENT, id, null, null,
                    ProvenanceRepresentation.SELECTED_FIELDS, Map.of(), "약속 " + id).refId();
            facts.put(ref, new PlanResultNormalizer.DeadlineFact("SCHEDULE", NOW.plusDays(id), null,
                    RelationTargetType.COMMITMENT, id, null, NOW.plusDays(id).plusHours(1), "약속 " + id));
            raws.add(new PlanDraftAiResult.RawRelation("BEFORE", ref, null, null, null));
            raws.add(new PlanDraftAiResult.RawRelation("BEFORE", ref, null, null, "같은 대상 두 번"));
        }
        PlanDraftAiResult ai = new PlanDraftAiResult("t", null, null, null, null, List.of(
                withRelations("관계 많은 항목", raws.toArray(PlanDraftAiResult.RawRelation[]::new))), null, null);

        PlanResultNormalizer.Normalized out = PlanResultNormalizer.normalize(ai, START, END, NOW, COURSES, collector.build(),
                facts, Map.of(), List.of(), List.of());

        assertThat(out.items().get(0).relations()).extracting(PlanRelation::commitmentId).containsExactly(2L, 3L, 4L, 5L);
        assertThat(out.items().get(0).deadlineAt()).isEqualTo(NOW.plusDays(2));
    }

    @Test
    void 구간만_인용하면_그_구간이_실린_학습_항목으로_연결하고_완료_기준은_나눠_둔다() {
        String topicRef = collector.mark(ProvenanceSourceType.TOPIC, 44L, null, null, ProvenanceRepresentation.SELECTED_FIELDS,
                Map.of("title", "재귀"), "재귀").refId();
        String sectionRef = collector.mark(ProvenanceSourceType.MATERIAL_SECTION, 101L, null, null, ProvenanceRepresentation.EXCERPT,
                Map.of(), "구간", 44L, null).refId();
        PlanDraftAiResult ai = new PlanDraftAiResult("t", null, null, null, null, List.of(
                new PlanDraftAiResult.PlanDraftAiItem("재귀 문제", "문제 3개 풀기 · 완료: 3개 중 2개 설명", null, "practice", 30,
                        "MUST", 1L, null, "이유", List.of(sectionRef), null, null, "지난주 일부 수행 반영"),
                new PlanDraftAiResult.PlanDraftAiItem("재귀 개념", "설명 읽기", "핵심 3가지 말하기", "READ", 20, "SHOULD", 1L, null,
                        null, List.of(topicRef), null, null, null)), null, null);

        PlanResultNormalizer.Normalized out = PlanResultNormalizer.normalize(ai, START, END, NOW, COURSES, collector.build(),
                Map.of(), Map.of(), List.of(), List.of());

        assertThat(out.items().get(0).topicId()).isEqualTo(44L);
        assertThat(out.items().get(0).doneCriteria()).isEqualTo("3개 중 2개 설명");
        assertThat(out.items().get(0).description()).isEqualTo("문제 3개 풀기 · 완료: 3개 중 2개 설명");
        assertThat(out.items().get(0).actionType()).isEqualTo(ActionType.PRACTICE);
        assertThat(out.evidence().get(0).aiEstimates()).anyMatch(s -> s.contains("이전 실행 결과에서 반영"));
        assertThat(out.items().get(1).description()).isEqualTo("설명 읽기 · 완료: 핵심 3가지 말하기");
        assertThat(out.items().get(1).doneCriteria()).isEqualTo("핵심 3가지 말하기");
        assertThat(out.items().get(1).topicId()).isEqualTo(44L);
    }

    @Test
    void 기존_항목_결정은_계획_항목만_조정하고_전략에도_남는다() {
        ExecutionItem planned = ExecutionItem.builder().executionItemId(70L).title("연결 리스트").status(ExecutionStatus.PLANNED)
                .placementType(PlacementType.DATE_ONLY).scheduledDate(LocalDate.of(2026, 9, 15)).expectedMinutes(60).build();
        ExecutionItem done = ExecutionItem.builder().executionItemId(71L).title("배열").status(ExecutionStatus.DONE)
                .placementType(PlacementType.DATE_ONLY).scheduledDate(LocalDate.of(2026, 9, 15)).expectedMinutes(30).build();
        ExecutionItem unscheduled = ExecutionItem.builder().executionItemId(72L).title("스택").status(ExecutionStatus.PLANNED)
                .placementType(PlacementType.UNSCHEDULED).expectedMinutes(30).build();
        String r70 = collector.mark(ProvenanceSourceType.EXECUTION_ITEM_PLANNED, 70L, null, null,
                ProvenanceRepresentation.SELECTED_FIELDS, Map.of(), "70").refId();
        String r71 = collector.mark(ProvenanceSourceType.EXECUTION_ITEM_PLANNED, 71L, null, null,
                ProvenanceRepresentation.SELECTED_FIELDS, Map.of(), "71").refId();
        String r72 = collector.mark(ProvenanceSourceType.EXECUTION_ITEM_PLANNED, 72L, null, null,
                ProvenanceRepresentation.SELECTED_FIELDS, Map.of(), "72").refId();
        PlanDraftAiResult ai = new PlanDraftAiResult("t", null, null, null,
                new PlanDraftAiResult.StrategyOut("목표", "도달", "요약", List.of("결정"),
                        List.of(new PlanDraftAiResult.CourseOut(1L, 1, "집중", "이유"), new PlanDraftAiResult.CourseOut(9L, 2, "x", "y")),
                        List.of(new PlanDraftAiResult.DeferredOut("영어", "시간", List.of())),
                        List.of("가정"), List.of("질문 1", "질문 2"), List.of(), List.of()),
                List.of(item("새 항목", List.of(), null, null)),
                List.of(new PlanDraftAiResult.ExistingItemOut(r70, "REDUCE", 30, null, "겹침"),
                        new PlanDraftAiResult.ExistingItemOut(r71, "DROP", null, null, "끝남"),
                        new PlanDraftAiResult.ExistingItemOut(r72, "MOVE", null, "2026-09-18", "날짜 없음"),
                        new PlanDraftAiResult.ExistingItemOut(r70, "DROP", null, null, "중복 결정")), null);

        PlanResultNormalizer.Normalized out = PlanResultNormalizer.normalize(ai, START, END, NOW, COURSES, collector.build(),
                Map.of(), Map.of(r70, planned, r71, done, r72, unscheduled), List.of("서버 미읽음"), List.of("가용 시간이 달라졌다"));

        assertThat(out.adjustments()).hasSize(1);
        assertThat(out.adjustments().get(0).operation()).isEqualTo(ProposalOperation.REDUCE);
        assertThat(out.adjustments().get(0).expectedMinutes()).isEqualTo(30);
        assertThat(out.existingDecisions()).extracting(d -> d.executionItemId() + ":" + d.action()).containsExactly("70:REDUCE");
        assertThat(out.strategy().courses()).extracting(c -> c.courseId()).containsExactly(1L);
        assertThat(out.strategy().deferred()).extracting(d -> d.title()).containsExactly("영어");
        assertThat(out.strategy().openQuestions()).containsExactly("질문 1");
        assertThat(out.strategy().unreadNotes()).contains("서버 미읽음");
        assertThat(out.strategy().changes()).extracting(c -> c.what()).contains("가용 시간이 달라졌다");
        assertThat(out.strategy().existingDecisions()).hasSize(1);
    }

    @Test
    void 미룬_범위가_학습_항목을_가리키면_SKIP_취급으로도_남는다() {
        String topicRef = collector.mark(ProvenanceSourceType.TOPIC, 44L, null, null, ProvenanceRepresentation.SELECTED_FIELDS,
                Map.of("title", "재귀"), "재귀").refId();
        PlanDraftAiResult ai = new PlanDraftAiResult("t", "요약", null, null,
                new PlanDraftAiResult.StrategyOut(null, null, null, null, null,
                        List.of(new PlanDraftAiResult.DeferredOut("재귀는 다음 주", "시간이 적다", List.of(topicRef))),
                        null, null, null, null),
                List.of(item("항목", List.of(), null, null)), null, null);

        PlanResultNormalizer.Normalized out = PlanResultNormalizer.normalize(ai, START, END, NOW, COURSES, collector.build(),
                Map.of(), Map.of(), List.of(), List.of());

        assertThat(out.strategy().goal()).isEqualTo("요약");
        assertThat(out.strategy().topics()).hasSize(1);
        assertThat(out.strategy().topics().get(0).treatment()).isEqualTo(Treatment.SKIP);
        assertThat(out.strategy().topics().get(0).topicTitle()).isEqualTo("재귀");
        assertThat(out.strategy().deferred().get(0).topicId()).isEqualTo(44L);
    }

    @Test
    void 매일_반복은_날짜마다_따로_남고_같은_제목이라도_합쳐지지_않는다() {
        List<PlanDraftAiResult.PlanDraftAiItem> daily = new java.util.ArrayList<>();
        for (int d = 14; d <= 20; d++) {
            daily.add(new PlanDraftAiResult.PlanDraftAiItem("영어회화 · 15분 말하기", "한다 · 완료: 끝", null, "PRACTICE", 15,
                    "SHOULD", 1L, "2026-09-" + d, "매일 15분 합의", List.of(), null, null, null));
        }
        PlanDraftAiResult ai = new PlanDraftAiResult("t", null, null, null, null, daily, null, null);

        PlanResultNormalizer.Normalized out = PlanResultNormalizer.normalize(ai, START, END, NOW, COURSES, collector.build(),
                Map.of(), Map.of(), List.of(), List.of());

        assertThat(out.items()).hasSize(7);
        assertThat(out.items()).allSatisfy(i -> assertThat(i.placementType()).isEqualTo(PlacementType.DATE_ONLY));
        assertThat(out.items()).extracting(i -> i.earliestStartDate()).doesNotHaveDuplicates();
        assertThat(out.items()).extracting(i -> i.earliestStartDate())
                .containsExactly(LocalDate.of(2026, 9, 14), LocalDate.of(2026, 9, 15), LocalDate.of(2026, 9, 16),
                        LocalDate.of(2026, 9, 17), LocalDate.of(2026, 9, 18), LocalDate.of(2026, 9, 19), LocalDate.of(2026, 9, 20));
    }

    /*
     * (2026-11-28) 계획 AI가 날짜와 시각을 함께 정하면 그 시각은 "제안"으로 실린다. 항목은 배치 대상(UNSCHEDULED)으로 남아
     * 미리보기가 검사하고, 걸리면 배치기가 그 날부터 기간 끝 사이에서 옮긴다. 날짜만 있으면 예전처럼 그날로 묶는다.
     */
    @Test
    void 날짜와_시각을_함께_정하면_시각_제안으로_싣고_배치_대상으로_남긴다() {
        PlanDraftAiResult ai = new PlanDraftAiResult("t", null, null, null, null, List.of(
                timed("월 수업 뒤 회상", "2026-09-15", "13:30", "자료구조 수업이 12시에 끝난 뒤"),
                timed("시각 형식 오류", "2026-09-16", "오후 2시", "?"),
                timed("기간 밖 날짜", "2026-09-30", "10:00", "?"),
                new PlanDraftAiResult.PlanDraftAiItem("날짜만", "한다 · 완료: 끝", null, null, 30, "SHOULD", 1L,
                        "2026-09-17", "이유", List.of(), null, null, null)), null, null);

        PlanResultNormalizer.Normalized out = PlanResultNormalizer.normalize(ai, START, END, NOW, COURSES, collector.build(),
                Map.of(), Map.of(), List.of(), List.of());

        var timed = out.items().get(0);
        assertThat(timed.placementType()).isEqualTo(PlacementType.UNSCHEDULED);
        assertThat(timed.suggestedStartAt()).isEqualTo(LocalDateTime.of(2026, 9, 15, 13, 30));
        assertThat(timed.timeReason()).isEqualTo("자료구조 수업이 12시에 끝난 뒤");
        // 걸렸을 때 옮길 범위: 모델이 고른 날부터 기간 끝까지(첫날로 되돌리지 않는다)
        assertThat(timed.earliestStartDate()).isEqualTo(LocalDate.of(2026, 9, 15));
        assertThat(timed.deadlineDate()).isEqualTo(END);

        var badTime = out.items().get(1);
        assertThat(badTime.suggestedStartAt()).isNull();
        assertThat(badTime.timeReason()).isNull();
        assertThat(badTime.placementType()).isEqualTo(PlacementType.DATE_ONLY);

        var outOfRange = out.items().get(2);
        assertThat(outOfRange.suggestedStartAt()).isNull();
        assertThat(outOfRange.placementType()).isEqualTo(PlacementType.UNSCHEDULED);

        var dateOnly = out.items().get(3);
        assertThat(dateOnly.placementType()).isEqualTo(PlacementType.DATE_ONLY);
        assertThat(dateOnly.suggestedStartAt()).isNull();
    }

    /*
     * (2026-11-29) 예전에는 기간 마지막 날 밤에서 자정을 넘긴 시각(다음 날 00:20)이 기간 밖 날짜라 버려졌다(대화 2182의 "1시까지").
     * 이제 시각까지 정한 항목은 기간 다음 날 날짜도 받는다. 이틀 뒤는 여전히 버린다.
     */
    @Test
    void 시각까지_정한_항목은_기간_다음_날_새벽도_받는다() {
        PlanDraftAiResult ai = new PlanDraftAiResult("t", null, null, null, null, List.of(
                timed("자정 넘어 마무리", "2026-09-21", "00:20", "1시까지 하겠다고 함"),
                timed("이틀 뒤", "2026-09-22", "00:20", "?")), null, null);

        PlanResultNormalizer.Normalized out = PlanResultNormalizer.normalize(ai, START, END, NOW, COURSES, collector.build(),
                Map.of(), Map.of(), List.of(), List.of());

        assertThat(out.items().get(0).suggestedStartAt()).isEqualTo(LocalDateTime.of(2026, 9, 21, 0, 20));
        assertThat(out.items().get(0).deadlineDate()).isEqualTo(LocalDate.of(2026, 9, 21));
        assertThat(out.items().get(1).suggestedStartAt()).isNull();
    }

    @Test
    void 시각_문자열은_HH_mm만_읽는다() {
        LocalDate d = LocalDate.of(2026, 9, 15);
        assertThat(PlanResultNormalizer.suggestedStartOf(d, "9:05")).isEqualTo(d.atTime(9, 5));
        assertThat(PlanResultNormalizer.suggestedStartOf(d, " 21:30 ")).isEqualTo(d.atTime(21, 30));
        assertThat(PlanResultNormalizer.suggestedStartOf(d, "24:00")).isNull();
        assertThat(PlanResultNormalizer.suggestedStartOf(d, "21:3")).isNull();
        assertThat(PlanResultNormalizer.suggestedStartOf(null, "10:00")).isNull();
        assertThat(PlanResultNormalizer.suggestedStartOf(d, null)).isNull();
    }

    private static PlanDraftAiResult.PlanDraftAiItem timed(String title, String date, String time, String why) {
        return new PlanDraftAiResult.PlanDraftAiItem(title, "한다 · 완료: 끝", null, null, 40, "SHOULD", 1L, date, "이유",
                List.of(), null, null, null, null, null, time, why);
    }

    private static PlanDraftAiResult.PlanDraftAiItem item(String title, List<String> refs, String deadlineRef, String target) {
        return new PlanDraftAiResult.PlanDraftAiItem(title, "한다 · 완료: 끝", null, null, 30, "SHOULD", 1L, null, "이유", refs,
                deadlineRef, target, null);
    }

    private static PlanDraftAiResult.PlanDraftAiItem withRelations(String title, PlanDraftAiResult.RawRelation... relations) {
        return new PlanDraftAiResult.PlanDraftAiItem(title, "한다 · 완료: 끝", null, null, 30, "SHOULD", 1L, null, "이유",
                List.of(), null, null, null, null, null, null, null, List.of(relations));
    }
}
