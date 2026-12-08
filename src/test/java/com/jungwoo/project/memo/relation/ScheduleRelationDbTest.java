package com.jungwoo.project.memo.relation;

import com.jungwoo.project.memo.ai.change.ChangeBundleService;
import com.jungwoo.project.memo.ai.change.ChangeBundleView;
import com.jungwoo.project.memo.ai.change.ChangeCheck;
import com.jungwoo.project.memo.ai.change.ChangeOp;
import com.jungwoo.project.memo.execution.ExecutionItemMapper;
import com.jungwoo.project.memo.execution.ExecutionItemService;
import com.jungwoo.project.memo.execution.ai.ExecutionChangeModule;
import com.jungwoo.project.memo.execution.domain.ExecutionItem;
import com.jungwoo.project.memo.execution.dto.ExecutionItemCreateRequest;
import com.jungwoo.project.memo.execution.dto.ExecutionItemMoveRequest;
import com.jungwoo.project.memo.execution.dto.ExecutionItemPartialRequest;
import com.jungwoo.project.memo.execution.dto.ExecutionItemResponse;
import com.jungwoo.project.memo.relation.domain.ScheduleRelation;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 관계 행을 실제 테이블(memo_test)로 확인한다(설계 23번, 2026-12-08): 같은 관계는 한 번만, 다른 사용자는 못 읽음, 남은 분량으로 복사,
 * 사람이 옮기면 막지 않고 안내만, 상담의 변경 카드에도 같은 안내.
 *
 * <p>실제 사례를 먼 날짜로 옮겨 쓴다: "자료구조 1차 훑기"는 화 14:00 자료구조 시험 전에 끝나야 한다.
 */
@SpringBootTest
class ScheduleRelationDbTest {

    /** 실행 항목은 users FK가 있다 — memo_test의 합성 사용자를 빌리고, 이 테스트가 만든 행만 지운다. */
    private static final Long USER = 900_000_001L;
    private static final Long OTHER = 900_000_002L;
    private static final String PREFIX = "SRD-";
    private static final LocalDate EXAM_DAY = LocalDate.of(2027, 4, 6); // 화요일, 다른 테스트 데이터와 겹치지 않는 먼 날
    private static final LocalDateTime EXAM = EXAM_DAY.atTime(14, 0);

    @Autowired private ScheduleRelationService relations;
    @Autowired private ScheduleRelationMapper relationMapper;
    @Autowired private ExecutionItemService executionItemService;
    @Autowired private ExecutionItemMapper executionItemMapper;
    @Autowired private ChangeBundleService bundles;
    @Autowired private DataSource dataSource;
    @Autowired private RelationBubbleService bubbles;

    @AfterEach
    void cleanUp() throws Exception {
        String mine = "(SELECT execution_item_id FROM execution_items WHERE title LIKE '" + PREFIX + "%')";
        try (Connection conn = dataSource.getConnection()) {
            for (String sql : List.of(
                    "DELETE FROM schedule_relations WHERE execution_item_id IN " + mine,
                    "DELETE FROM ai_change_bundle_items WHERE user_id = " + USER + " AND bundle_id IN "
                            + "(SELECT bundle_id FROM ai_change_bundles WHERE conversation_id = 999000077)",
                    "DELETE FROM ai_change_bundles WHERE user_id = " + USER + " AND conversation_id = 999000077",
                    "DELETE FROM execution_records WHERE execution_item_id IN " + mine,
                    "DELETE FROM execution_item_events WHERE execution_item_id IN " + mine,
                    "DELETE FROM execution_items WHERE title LIKE '" + PREFIX + "%' AND source_execution_item_id IS NOT NULL",
                    "DELETE FROM execution_items WHERE title LIKE '" + PREFIX + "%'")) {
                try (PreparedStatement ps = conn.prepareStatement(sql)) {
                    ps.executeUpdate();
                }
            }
        }
    }

    @Test
    void 같은_관계는_한_번만_저장되고_다른_사용자는_읽지_못한다() {
        Long id = studyItem("자료구조 1차 훑기", EXAM_DAY.minusDays(1), 20, 21);

        assertThat(relations.saveForItem(USER, id, List.of(exam()), 77L)).isEqualTo(1);
        assertThat(relations.saveForItem(USER, id, List.of(exam()), 78L)).as("다시 돌려도 중복되지 않는다").isZero();

        Map<Long, List<PlanRelation>> mine = relations.findForItems(USER, List.of(id));
        assertThat(mine.get(id)).singleElement().satisfies(r -> {
            assertThat(r.label()).isEqualTo("자료구조 시험");
            assertThat(r.targetStartAt()).isEqualTo(EXAM);
            assertThat(r.basis()).isEqualTo(RelationBasis.PLAN_AI);
        });
        List<ScheduleRelation> rows = relationMapper.findByItemIds(USER, List.of(id));
        assertThat(rows).singleElement().satisfies(row -> {
            assertThat(row.getPlanVersionId()).as("처음 건 판이 남는다").isEqualTo(77L);
            assertThat(row.getTargetKey()).isEqualTo("TIME:" + EXAM);
        });
        assertThat(relations.findForItems(OTHER, List.of(id))).as("다른 사용자의 항목 관계는 없는 것이다").isEmpty();
    }

    @Test
    void 사람이_시험_뒤로_옮기면_옮기기는_되고_안내가_붙는다() {
        Long id = studyItem("자료구조 1차 훑기", EXAM_DAY.minusDays(1), 20, 21);
        relations.saveForItem(USER, id, List.of(exam()), null);
        ExecutionItem before = executionItemMapper.findByIdAndUserId(id, USER);

        ExecutionItemResponse moved = executionItemService.move(id, USER, ExecutionItemMoveRequest.builder()
                .toDate(EXAM_DAY).startTime(LocalTime.of(19, 0)).endTime(LocalTime.of(20, 0))
                .version(before.getVersion()).build());

        assertThat(moved.getScheduledStartAt()).as("막지 않는다").isEqualTo(EXAM_DAY.atTime(19, 0));
        assertThat(moved.getRelationIssues()).singleElement().satisfies(issue -> {
            assertThat(issue.code()).isEqualTo(RelationIssue.LATE);
            assertThat(issue.message()).isEqualTo("자료구조 시험(4/6 화 14:00) 뒤예요");
        });

        ExecutionItemResponse back = executionItemService.move(id, USER, ExecutionItemMoveRequest.builder()
                .toDate(EXAM_DAY).startTime(LocalTime.of(9, 0)).endTime(LocalTime.of(10, 0))
                .version(moved.getVersion()).build());
        assertThat(back.getRelationIssues()).as("시험 전으로 돌려 놓으면 안내가 없다").isNullOrEmpty();
    }

    @Test
    void 시각_없이_날짜만_옮기면_그날_가장_이른_자리로_본다() {
        Long id = executionItemService.create(USER, ExecutionItemCreateRequest.builder().title(PREFIX + "날짜만 있는 복습")
                .scheduledDate(EXAM_DAY.minusDays(2)).expectedMinutes(60).build()).getExecutionItemId();
        relations.saveForItem(USER, id, List.of(exam()), null);
        ExecutionItem before = executionItemMapper.findByIdAndUserId(id, USER);

        ExecutionItemResponse sameDay = executionItemService.move(id, USER, ExecutionItemMoveRequest.builder()
                .toDate(EXAM_DAY).version(before.getVersion()).build());
        assertThat(sameDay.getRelationIssues()).as("시험 날 아침에 하면 되므로 말하지 않는다").isNullOrEmpty();

        ExecutionItemResponse nextDay = executionItemService.move(id, USER, ExecutionItemMoveRequest.builder()
                .toDate(EXAM_DAY.plusDays(1)).version(sameDay.getVersion()).build());
        assertThat(nextDay.getRelationIssues()).singleElement()
                .satisfies(issue -> assertThat(issue.code()).isEqualTo(RelationIssue.LATE));
    }

    @Test
    void 일부만_하고_남긴_분량도_같은_시험_전에_끝나야_한다() {
        Long id = studyItem("트리 문제", EXAM_DAY.minusDays(1), 20, 21);
        relations.saveForItem(USER, id, List.of(exam()), 77L);
        ExecutionItem before = executionItemMapper.findByIdAndUserId(id, USER);

        executionItemService.recordPartial(id, USER, ExecutionItemPartialRequest.builder()
                .version(before.getVersion()).completionPercent(50).actualMinutes(30).build());

        Long remainder = executionItemMapper.findByUserIdAndPlanningRange(USER, EXAM_DAY.minusDays(1), EXAM_DAY.minusDays(1))
                .stream().filter(i -> id.equals(i.getSourceExecutionItemId())).map(ExecutionItem::getExecutionItemId)
                .findFirst().orElseThrow();
        assertThat(relations.findForItems(USER, List.of(remainder)).get(remainder)).singleElement()
                .satisfies(r -> assertThat(r.targetStartAt()).isEqualTo(EXAM));
    }

    @Test
    void 상담의_옮기기_카드도_새_자리가_관계를_어기면_경고_한_줄을_단다() {
        Long late = studyItem("자료구조 1차 훑기", EXAM_DAY.minusDays(1), 20, 21);
        Long fine = studyItem("자료구조 2차 훑기", EXAM_DAY.minusDays(1), 21, 22);
        relations.saveForItem(USER, late, List.of(exam()), null);
        relations.saveForItem(USER, fine, List.of(exam()), null);

        ChangeOp toAfter = checked(new ExecutionChangeModule.MoveItem(executionItemMapper.findByIdAndUserId(late, USER),
                EXAM_DAY, LocalTime.of(19, 0), LocalTime.of(20, 0)));
        ChangeOp toBefore = checked(new ExecutionChangeModule.MoveItem(executionItemMapper.findByIdAndUserId(fine, USER),
                EXAM_DAY, LocalTime.of(9, 0), LocalTime.of(10, 0)));
        ChangeBundleView view = bundles.create(USER, 999_000_077L, 1L, List.of(
                new ChangeBundleService.Staged(toAfter, List.of(), true, "PROPOSED"),
                new ChangeBundleService.Staged(toBefore, List.of(), true, "PROPOSED")));

        assertThat(view.items()).extracting(i -> i.move().relationWarning())
                .containsExactly("자료구조 시험(4/6 화 14:00) 뒤예요", null);
    }

    @Test
    void 그대로_두기는_그_경계를_적고_일정_탭_조회에_알고_둔_표시로_실린다() {
        Long id = studyItem("자료구조 1차 훑기", EXAM_DAY.minusDays(1), 20, 21);
        relations.saveForItem(USER, id, List.of(exam()), null);
        ExecutionItem before = executionItemMapper.findByIdAndUserId(id, USER);

        ExecutionItemResponse moved = executionItemService.move(id, USER, ExecutionItemMoveRequest.builder()
                .toDate(EXAM_DAY).startTime(LocalTime.of(19, 0)).endTime(LocalTime.of(20, 0))
                .version(before.getVersion()).build());
        assertThat(moved.getRelations()).as("옮기기 응답에도 관계 줄이 실린다").singleElement().satisfies(v -> {
            assertThat(v.label()).isEqualTo("자료구조 시험");
            assertThat(v.issue().code()).isEqualTo(RelationIssue.LATE);
            assertThat(v.issue().acknowledged()).isFalse();
        });
        String key = moved.getRelationIssues().get(0).key();
        assertThat(key).endsWith("@" + EXAM);
        assertThat(bubbles.originalSlot(USER, id, 60)).as("옮기기 전 자리는 옮긴 사건에서 읽는다(배열로 저장돼 있다)")
                .containsExactly(EXAM_DAY.minusDays(1).atTime(20, 0), EXAM_DAY.minusDays(1).atTime(21, 0));

        assertThat(relations.acknowledge(OTHER, id, List.of(key), LocalDateTime.now())).as("다른 사용자는 못 적는다").isEmpty();
        assertThat(relations.acknowledge(USER, id, List.of(key), LocalDateTime.now())).containsExactly(key);
        assertThat(relationMapper.findByItemIds(USER, List.of(id))).singleElement().satisfies(row -> {
            assertThat(row.getAcknowledgedBoundAt()).isEqualTo(EXAM);
            assertThat(row.getAcknowledgedAt()).isNotNull();
        });

        ExecutionItemResponse onWeek = executionItemService.getByDateRange(USER, EXAM_DAY, EXAM_DAY, false, true).stream()
                .filter(r -> id.equals(r.getExecutionItemId())).findFirst().orElseThrow();
        assertThat(onWeek.getRelations()).singleElement().satisfies(v -> {
            assertThat(v.targetStartAt()).isEqualTo(EXAM);
            assertThat(v.issue().acknowledged()).as("같은 경계를 알고 뒀다 — 화면은 흐린 표시만").isTrue();
        });
        assertThat(executionItemService.getByDateRange(USER, EXAM_DAY, EXAM_DAY, false, false).stream()
                .filter(r -> id.equals(r.getExecutionItemId())).findFirst().orElseThrow().getRelations())
                .as("다른 화면의 조회에는 싣지 않는다").isNull();
    }

    // ===== fixture =====

    private ChangeOp checked(ChangeOp op) {
        ChangeCheck check = bundles.safeCheck(USER, op);
        assertThat(check.code()).as(op.summary()).isEqualTo(ChangeCheck.OK);
        return check.op();
    }

    private Long studyItem(String title, LocalDate day, int fromHour, int toHour) {
        return executionItemService.create(USER, ExecutionItemCreateRequest.builder().title(PREFIX + title)
                .scheduledDate(day).scheduledStartAt(day.atTime(fromHour, 0)).scheduledEndAt(day.atTime(toHour, 0))
                .expectedMinutes((toHour - fromHour) * 60).build()).getExecutionItemId();
    }

    private static PlanRelation exam() {
        return PlanRelation.time(RelationKind.BEFORE, EXAM, "자료구조 시험", RelationBasis.PLAN_AI);
    }
}
