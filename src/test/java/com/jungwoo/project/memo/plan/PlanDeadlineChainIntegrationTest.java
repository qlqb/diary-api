package com.jungwoo.project.memo.plan;

import com.jungwoo.project.memo.ai.AiProposalMapper;
import com.jungwoo.project.memo.ai.AiProposalService;
import com.jungwoo.project.memo.ai.dto.AiProposalResponse;
import com.jungwoo.project.memo.ai.dto.ProposalItem;
import com.jungwoo.project.memo.execution.ExecutionItemMapper;
import com.jungwoo.project.memo.execution.domain.ExecutionItem;
import com.jungwoo.project.memo.execution.domain.ExecutionOriginType;
import com.jungwoo.project.memo.execution.domain.ExecutionPriority;
import com.jungwoo.project.memo.execution.domain.ExecutionStatus;
import com.jungwoo.project.memo.execution.domain.PlacementType;
import com.jungwoo.project.memo.plan.domain.PlanIntensity;
import com.jungwoo.project.memo.plan.domain.PlanSnapshotItem;
import com.jungwoo.project.memo.plan.domain.PlanStrategy;
import com.jungwoo.project.memo.plan.domain.PlanVersion;
import com.jungwoo.project.memo.plan.domain.StrategySource;
import com.jungwoo.project.memo.plan.domain.Treatment;
import com.jungwoo.project.memo.plan.dto.PlanConfirmRequest;
import com.jungwoo.project.memo.plan.dto.PlanPlacementResponse;
import com.jungwoo.project.memo.relation.PlanRelation;
import com.jungwoo.project.memo.relation.RelationBasis;
import com.jungwoo.project.memo.relation.RelationKind;
import com.jungwoo.project.memo.relation.RelationTargetType;
import com.jungwoo.project.memo.relation.ScheduleRelationService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 마감(이제는 관계)이 제안에서 확정으로, 확정에서 배치까지 살아남는지 실제 DB에 대고 확인한다.
 *
 * <p>이 체인은 한때 확정에서 끊겨 있었다 — 제안 payload의 deadlineDate는 미리보기까지만
 * 쓰였고 execution_items에는 담을 컬럼이 없었으며, 롤링 배치는 항상 deadline=null로 돌았다.
 * 끊긴 자리가 다시 끊기면 증상이 "계획이 조금 이상하다" 정도로만 보이므로, 단계마다 값을
 * 직접 확인한다.
 *
 * <p>(2026-12-08, 설계 23번) 확정은 execution_items.deadline_at을 더 쓰지 않는다. 계획 AI가 건 관계("이 항목은
 * 자료구조 시험 전")를 schedule_relations에 남기고, 배치는 그 관계를 다시 읽어 경계로 쓴다. 근거 없는 마감(AI의 완료
 * 목표·계획 끝날 채움)은 관계로도 남기지 않는다.
 *
 * <p>제약 자체(assignedEnd &gt; deadline이면 HARD)와 순서 제약은 SchedulingConstraintProviderTest가
 * 이미 검증한다. 여기서 보는 것은 <b>값이 그 제약까지 도달하는가</b>이다.
 *
 * <p>스키마가 레포에 없어 CI에서는 -PexcludeDbTests로 제외된다(build.gradle 참고).
 */
@SpringBootTest
class PlanDeadlineChainIntegrationTest {

    private static final String TITLE_PREFIX = "PDC-";

    @Autowired
    private AiProposalService aiProposalService;
    @Autowired
    private AiProposalMapper aiProposalMapper;
    @Autowired
    private PlanConfirmService planConfirmService;
    @Autowired
    private PlanPlacementService planPlacementService;
    @Autowired
    private PlanVersionMapper planVersionMapper;
    @Autowired
    private PlanSnapshotCodec snapshotCodec;
    @Autowired
    private PlanStrategyCodec strategyCodec;
    @Autowired
    private ExecutionItemMapper executionItemMapper;
    @Autowired
    private ScheduleRelationService scheduleRelationService;
    @Autowired
    private DataSource dataSource;

    private Long userId;
    private final List<Long> createdProposalIds = new ArrayList<>();

    @AfterEach
    void cleanUp() throws Exception {
        try (Connection conn = dataSource.getConnection()) {
            exec(conn, "DELETE FROM schedule_relations WHERE execution_item_id IN "
                    + "(SELECT execution_item_id FROM execution_items WHERE title LIKE '" + TITLE_PREFIX + "%')");
            exec(conn, "DELETE FROM execution_item_events WHERE execution_item_id IN "
                    + "(SELECT execution_item_id FROM execution_items WHERE title LIKE '" + TITLE_PREFIX + "%')");
            exec(conn, "DELETE FROM execution_items WHERE title LIKE '" + TITLE_PREFIX + "%'");
            exec(conn, "DELETE FROM plan_versions WHERE title LIKE '" + TITLE_PREFIX + "%'");
            for (Long proposalId : createdProposalIds) {
                exec(conn, "DELETE FROM ai_proposal_items WHERE proposal_id = " + proposalId);
                exec(conn, "DELETE FROM ai_proposals WHERE proposal_id = " + proposalId);
            }
        }
        createdProposalIds.clear();
    }

    // ===== 확정: 제안의 관계가 실행 조각으로 넘어온다 =====

    @Test
    @DisplayName("RL-1: 확정하면 제안의 관계가 schedule_relations에 남고, 마감 칸(deadline_at)은 쓰지 않는다")
    void confirm_savesRelationsInsteadOfDeadlineAt() {
        LocalDate start = today().plusDays(7);
        LocalDate end = start.plusDays(6);
        LocalDateTime exam = start.plusDays(2).atTime(10, 0);

        Long proposalId = givenProposal(start, end,
                itemWithRelations("관계 있는 조각", 40,
                        List.of(PlanRelation.time(RelationKind.BEFORE, exam, "발표", RelationBasis.PLAN_AI))),
                itemWithRelations("관계 없는 조각", 40, List.of()));

        PlanVersion plan = planConfirmService.confirm(userId(), proposalId,
                PlanConfirmRequest.builder().title(TITLE_PREFIX + "관계 저장").build());

        List<ExecutionItem> items = itemsOf(plan);
        ExecutionItem related = byTitle(items, "관계 있는 조각");
        ExecutionItem plain = byTitle(items, "관계 없는 조각");
        Map<Long, List<PlanRelation>> saved = scheduleRelationService.findForItems(userId(),
                List.of(related.getExecutionItemId(), plain.getExecutionItemId()));
        assertThat(saved.get(related.getExecutionItemId()))
                .as("이 행이 없으면 롤링 배치와 옮긴 뒤 안내가 관계를 영영 모른다")
                .singleElement().satisfies(r -> {
                    assertThat(r.kind()).isEqualTo(RelationKind.BEFORE);
                    assertThat(r.targetType()).isEqualTo(RelationTargetType.TIME);
                    assertThat(r.targetStartAt()).isEqualTo(exam);
                    assertThat(r.label()).isEqualTo("발표");
                    assertThat(r.basis()).isEqualTo(RelationBasis.PLAN_AI);
                });
        assertThat(saved.get(plain.getExecutionItemId())).as("근거 없는 관계를 만들어내지 않는다").isNullOrEmpty();
        assertThat(related.getDeadlineAt()).as("마감 칸은 더 쓰지 않는다 — 관계가 대신한다").isNull();
        assertThat(plain.getDeadlineAt()).isNull();
    }

    @Test
    @DisplayName("RL-5: 관계 행에 확정한 판(plan_version_id)과 그때의 대상 시각이 남는다 — 나중에 대상이 바뀌어도 그때 판단이 남는다")
    void relationRowKeepsThePlanVersionAndTheSnapshot() throws Exception {
        LocalDate start = today().plusDays(7);
        LocalDate end = start.plusDays(6);
        LocalDateTime exam = start.plusDays(2).atTime(10, 0);

        Long proposalId = givenProposal(start, end, itemWithRelations("스냅샷 대상", 40,
                List.of(PlanRelation.time(RelationKind.BEFORE, exam, "발표", RelationBasis.PLAN_AI))));

        PlanVersion plan = planConfirmService.confirm(userId(), proposalId,
                PlanConfirmRequest.builder().title(TITLE_PREFIX + "스냅샷").build());

        Long itemId = itemsOf(plan).get(0).getExecutionItemId();
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement(
                     "SELECT plan_version_id, target_start_at, target_key FROM schedule_relations WHERE execution_item_id = ?")) {
            ps.setLong(1, itemId);
            try (ResultSet rs = ps.executeQuery()) {
                assertThat(rs.next()).isTrue();
                assertThat(rs.getLong(1)).isEqualTo(plan.getPlanVersionId());
                assertThat(rs.getTimestamp(2).toLocalDateTime()).isEqualTo(exam);
                assertThat(rs.getString(3)).startsWith("TIME:");
                assertThat(rs.next()).as("관계는 하나다").isFalse();
            }
        }
        // 확정 스냅샷의 마감은 비어 있다(관계 행이 그때 판단을 갖는다).
        assertThat(snapshotCodec.fromJson(plan.getItemsSnapshot()).get(0).deadlineAt()).isNull();
    }

    @Test
    @DisplayName("예전 초안: 과제 날짜 마감(deadlineDate)만 있으면 그 날의 다음날 00:00 '전' 관계로 옮긴다")
    void legacyDateOnlyAssignmentDeadlineBecomesARelation() {
        LocalDate start = today().plusDays(7);
        LocalDate end = start.plusDays(6);
        LocalDate deadlineDate = start.plusDays(3);

        Long proposalId = givenProposal(start, end, legacyItem("날짜 마감 조각", 40, null, deadlineDate, "ASSIGNMENT"));

        PlanVersion plan = planConfirmService.confirm(userId(), proposalId,
                PlanConfirmRequest.builder().title(TITLE_PREFIX + "날짜 마감").build());

        assertThat(relationsOf(itemsOf(plan).get(0)))
                .as("'그 날까지'는 그 날 안에 끝내면 된다는 뜻이므로 경계는 다음날 00:00이다")
                .singleElement().satisfies(r -> {
                    assertThat(r.kind()).isEqualTo(RelationKind.BEFORE);
                    assertThat(r.targetStartAt()).isEqualTo(deadlineDate.plusDays(1).atStartOfDay());
                    assertThat(r.label()).isEqualTo("과제 마감");
                });
    }

    @Test
    @DisplayName("예전 초안: 두 값이 다 있으면 시각(deadlineAt)이 이긴다 — 근거가 더 구체적인 쪽이다")
    void legacyDeadlineAtWinsOverDeadlineDate() {
        LocalDate start = today().plusDays(7);
        LocalDate end = start.plusDays(6);
        LocalDateTime deadline = start.plusDays(2).atTime(10, 0);

        Long proposalId = givenProposal(start, end, legacyItem("둘 다 있는 조각", 40, deadline, start.plusDays(5), "CLASS"));

        PlanVersion plan = planConfirmService.confirm(userId(), proposalId,
                PlanConfirmRequest.builder().title(TITLE_PREFIX + "우선순위").build());

        assertThat(relationsOf(itemsOf(plan).get(0))).singleElement()
                .satisfies(r -> assertThat(r.targetStartAt()).isEqualTo(deadline));
    }

    @Test
    @DisplayName("예전 초안: AI의 완료 목표(AI_PROPOSED)와 출처 없는 마감(계획 끝날 채움)은 관계로 옮기지 않는다")
    void legacyBaselessDeadlinesAreNotCarried() {
        LocalDate start = today().plusDays(7);
        LocalDate end = start.plusDays(6);

        Long proposalId = givenProposal(start, end,
                legacyItem("AI 목표 조각", 40, start.plusDays(1).atTime(21, 0), null, "AI_PROPOSED"),
                legacyItem("채운 날짜 조각", 40, null, end, null));

        PlanVersion plan = planConfirmService.confirm(userId(), proposalId,
                PlanConfirmRequest.builder().title(TITLE_PREFIX + "근거 없음").build());

        for (ExecutionItem item : itemsOf(plan)) {
            assertThat(relationsOf(item)).as(item.getTitle()).isEmpty();
            assertThat(item.getDeadlineAt()).as(item.getTitle()).isNull();
        }
    }

    // ===== 배치: 마감이 Timefold까지 도달한다 =====

    @Test
    @DisplayName("DL-1: 배치된 조각은 '전' 관계의 시각을 넘겨 끝나지 않는다")
    void placement_neverEndsAfterTheDeadline() {
        LocalDate start = today().plusDays(7);
        LocalDate end = start.plusDays(6);
        LocalDateTime deadline = start.plusDays(3).atTime(10, 0);

        Long proposalId = givenProposal(start, end,
                itemWithRelations("마감 있는 조각", 40,
                        List.of(PlanRelation.time(RelationKind.BEFORE, deadline, "발표", RelationBasis.PLAN_AI))),
                itemWithRelations("마감 없는 조각 A", 40, List.of()),
                itemWithRelations("마감 없는 조각 B", 40, List.of()));

        PlanVersion plan = planConfirmService.confirm(userId(), proposalId,
                PlanConfirmRequest.builder().title(TITLE_PREFIX + "마감 배치").build());
        PlanPlacementResponse result = planPlacementService.place(userId(), plan.getPlanVersionId(), start);

        result.getPlaced().stream()
                .filter(p -> p.getTitle().equals(TITLE_PREFIX + "마감 있는 조각"))
                .forEach(p -> assertThat(p.getScheduledEndAt())
                        .as("마감을 넘겨 배치하면 '수업 전에 끝낸다'는 전제가 조용히 깨진다")
                        .isBeforeOrEqualTo(deadline));
    }

    @Test
    @DisplayName("DL-2: 마감 전에 넣을 자리가 없으면 억지로 넣지 않고 미배치로 남긴다")
    void placement_leavesTheItemUnplacedRatherThanMissingTheDeadline() {
        LocalDate start = today().plusDays(7);
        LocalDate end = start.plusDays(6);
        LocalDate deadlineDay = start.plusDays(2);
        LocalDateTime deadline = deadlineDay.atTime(10, 0);

        Long proposalId = givenProposal(start, end, itemWithRelations("들어갈 자리 없는 조각", 60,
                List.of(PlanRelation.time(RelationKind.BEFORE, deadline, "발표", RelationBasis.PLAN_AI))));
        PlanVersion plan = planConfirmService.confirm(userId(), proposalId,
                PlanConfirmRequest.builder().title(TITLE_PREFIX + "자리 없음").build());

        // 마감까지의 모든 날을 통째로 막는다. 마감 이후에는 자리가 남아 있다 —
        // 그런데도 들어가면 안 된다는 것이 이 테스트의 요지다.
        for (LocalDate day = start; !day.isAfter(deadlineDay); day = day.plusDays(1)) {
            insertTimeFixed(TITLE_PREFIX + "막기 " + day, day, day.atTime(0, 0), day.atTime(23, 59));
        }

        PlanPlacementResponse result = planPlacementService.place(userId(), plan.getPlanVersionId(), start);

        assertThat(result.getPlaced()).isEmpty();
        assertThat(result.getUnplaced()).hasSize(1);
        assertThat(executionItemMapper.findByIdsForReview(userId(),
                List.of(result.getUnplaced().get(0).getExecutionItemId())).get(0).getPlacementType())
                .as("다음 창에서 다시 시도할 수 있도록 미배치로 남는다")
                .isEqualTo(PlacementType.UNSCHEDULED);
        assertThat(result.getUnplaced().get(0).getReason())
                .as("왜 못 넣었는지 관계 이름으로 말한다")
                .contains("발표");
    }

    @Test
    @DisplayName("RL-7: '뒤' 관계가 있으면 그 일정이 끝나기 전에는 놓지 않는다")
    void placement_neverStartsBeforeAnAfterRelation() {
        LocalDate start = today().plusDays(7);
        LocalDate end = start.plusDays(6);
        LocalDateTime classEnd = start.plusDays(2).atTime(17, 0);

        Long proposalId = givenProposal(start, end, itemWithRelations("수업 뒤 복습", 40,
                List.of(PlanRelation.time(RelationKind.AFTER, classEnd, "자료구조 수업", RelationBasis.PLAN_AI))));
        PlanVersion plan = planConfirmService.confirm(userId(), proposalId,
                PlanConfirmRequest.builder().title(TITLE_PREFIX + "뒤 관계").build());

        PlanPlacementResponse result = planPlacementService.place(userId(), plan.getPlanVersionId(), start);

        assertThat(result.getPlaced()).singleElement()
                .satisfies(p -> assertThat(p.getScheduledStartAt())
                        .as("수업 내용을 복습하는 항목이 수업 전에 놓이면 관계가 깨진다")
                        .isAfterOrEqualTo(classEnd));
    }

    @Test
    @DisplayName("RL-8: '뒤' 관계 때문에 넣을 자리가 없으면 그 관계 이름을 이유로 말한다(Codex 리뷰 2026-12-08)")
    void placement_namesTheAfterRelationWhenItLeavesNoRoom() {
        LocalDate start = today().plusDays(7);
        LocalDate end = start.plusDays(6);
        LocalDateTime classEnd = end.plusDays(1).atTime(17, 0); // 계획 기간이 끝난 다음 날 끝나는 수업

        Long proposalId = givenProposal(start, end, itemWithRelations("기간 뒤 수업의 복습", 40,
                List.of(PlanRelation.time(RelationKind.AFTER, classEnd, "자료구조 수업", RelationBasis.PLAN_AI))));
        PlanVersion plan = planConfirmService.confirm(userId(), proposalId,
                PlanConfirmRequest.builder().title(TITLE_PREFIX + "뒤 관계 자리 없음").build());

        PlanPlacementResponse result = planPlacementService.place(userId(), plan.getPlanVersionId(), start);

        assertThat(result.getPlaced()).isEmpty();
        assertThat(result.getUnplaced()).singleElement()
                .satisfies(u -> assertThat(u.getReason()).as("뒤 관계가 막았다고 이름으로 말한다").contains("자료구조 수업"));
    }

    // ===== 판단 =====

    @Test
    @DisplayName("ST-1: 초안의 판단이 plan_versions.strategy_json으로 넘어온다")
    void confirm_copiesTheStrategyOntoThePlanVersion() {
        LocalDate start = today().plusDays(7);
        LocalDate end = start.plusDays(6);
        PlanStrategy strategy = new PlanStrategy(
                "다음 수업을 따라갈 수 있을 만큼 되돌리기",
                "밀린 두 주 중 다음 수업에 필요한 것만 고른다",
                StrategySource.NEW, null, List.of(1L),
                List.of(new PlanStrategy.CourseStrategy(36L, 1, "화요일 수업 전까지", "다음 수업이 가장 빠르다")),
                List.of(new PlanStrategy.TopicTreatment(217L, Treatment.FULL, 1, "아직 시작하지 않았다", List.of())),
                List.of("다음 수업 전 선수내용 완료"));

        Long proposalId = givenProposal(start, end, strategy, itemWithRelations("판단 있는 조각", 40, List.of()));

        PlanVersion plan = planConfirmService.confirm(userId(), proposalId,
                PlanConfirmRequest.builder().title(TITLE_PREFIX + "판단 복사").build());

        PlanStrategy saved = strategyCodec.fromJson(plan.getStrategyJson());
        assertThat(saved).isNotNull();
        assertThat(saved.strategySource()).isEqualTo(StrategySource.NEW);
        assertThat(saved.goal()).isEqualTo("다음 수업을 따라갈 수 있을 만큼 되돌리기");
        assertThat(saved.topics()).singleElement()
                .satisfies(t -> assertThat(t.treatment()).isEqualTo(Treatment.FULL));

        // DB에서 다시 읽어도 같아야 한다.
        PlanVersion reloaded = planVersionMapper.findByIdAndUserId(plan.getPlanVersionId(), userId());
        assertThat(strategyCodec.fromJson(reloaded.getStrategyJson()).planningRules())
                .containsExactly("다음 수업 전 선수내용 완료");
    }

    @Test
    @DisplayName("판단 없이 만든 초안은 strategy_json이 비어 있다 — 없는 판단을 지어내지 않는다")
    void confirm_leavesStrategyNullWhenThereWasNone() {
        LocalDate start = today().plusDays(7);
        Long proposalId = givenProposal(start, start.plusDays(6), itemWithRelations("판단 없는 조각", 40, List.of()));

        PlanVersion plan = planConfirmService.confirm(userId(), proposalId,
                PlanConfirmRequest.builder().title(TITLE_PREFIX + "판단 없음").build());

        assertThat(plan.getStrategyJson()).isNull();
        assertThat(strategyCodec.fromJson(plan.getStrategyJson())).isNull();
    }

    // ===== fixture =====

    /** 새 초안의 항목: 관계를 가진다(없으면 빈 목록). 호환 마감은 가장 이른 '전' 관계 시각이다(정규화와 같은 규칙). */
    private ProposalItem itemWithRelations(String title, int minutes, List<PlanRelation> relations) {
        LocalDateTime deadlineAt = relations.stream().filter(r -> r.kind() == RelationKind.BEFORE)
                .map(PlanRelation::targetStartAt).min(Comparator.naturalOrder()).orElse(null);
        return new ProposalItem(TITLE_PREFIX + title, "이유", minutes, "SHOULD",
                PlacementType.UNSCHEDULED, null, null,
                null, null, null, null, null, deadlineAt, null, null, null, null, null,
                deadlineAt == null ? null : "TIME", null, null, relations);
    }

    /** 예전 초안의 항목: relations 필드가 없고 마감·출처만 있다. */
    private ProposalItem legacyItem(String title, int minutes, LocalDateTime deadlineAt, LocalDate deadlineDate,
                                    String deadlineSource) {
        return new ProposalItem(TITLE_PREFIX + title, "이유", minutes, "SHOULD",
                PlacementType.UNSCHEDULED, null, null,
                null, deadlineDate, null, null, null, deadlineAt, null, null, null, null, null,
                deadlineSource, null, null, null);
    }

    private List<PlanRelation> relationsOf(ExecutionItem item) {
        return scheduleRelationService.findForItems(userId(), List.of(item.getExecutionItemId()))
                .getOrDefault(item.getExecutionItemId(), List.of());
    }

    private Long givenProposal(LocalDate start, LocalDate end, ProposalItem... items) {
        return givenProposal(start, end, null, items);
    }

    private Long givenProposal(LocalDate start, LocalDate end, PlanStrategy strategy, ProposalItem... items) {
        AiProposalResponse proposal = aiProposalService.createFromItems(
                userId(), null, null, List.of(items), List.of(), start, List.of(), 30);
        createdProposalIds.add(proposal.getProposalId());
        aiProposalMapper.updatePlanMetadata(proposal.getProposalId(), userId(), start, end,
                PlanIntensity.NORMAL, 600, strategyCodec.toJson(strategy), null);
        return proposal.getProposalId();
    }

    private List<ExecutionItem> itemsOf(PlanVersion plan) {
        List<Long> ids = snapshotCodec.fromJson(plan.getItemsSnapshot()).stream()
                .map(PlanSnapshotItem::executionItemId).toList();
        return executionItemMapper.findByIdsForReview(userId(), ids);
    }

    private ExecutionItem byTitle(List<ExecutionItem> items, String title) {
        return items.stream()
                .filter(i -> i.getTitle().equals(TITLE_PREFIX + title))
                .findFirst()
                .orElseThrow(() -> new AssertionError("조각을 찾지 못했다: " + title));
    }

    private void insertTimeFixed(String title, LocalDate date, LocalDateTime from, LocalDateTime to) {
        ExecutionItem item = ExecutionItem.builder()
                .userId(userId()).title(title)
                .placementType(PlacementType.TIME_FIXED)
                .scheduledDate(date).scheduledStartAt(from).scheduledEndAt(to)
                .expectedMinutes(60)
                .status(ExecutionStatus.PLANNED).priority(ExecutionPriority.MUST)
                .orderIndex(0).originType(ExecutionOriginType.MANUAL)
                .modifiedAfterCreation(false).version(0L).isDeleted(false)
                .build();
        executionItemMapper.insert(item);
    }

    private LocalDate today() {
        return LocalDate.now();
    }

    private Long userId() {
        if (userId != null) {
            return userId;
        }
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement("SELECT user_id FROM users ORDER BY user_id LIMIT 1");
             ResultSet rs = ps.executeQuery()) {
            if (!rs.next()) {
                throw new IllegalStateException("users 테이블이 비어 있어 테스트할 수 없다");
            }
            userId = rs.getLong(1);
            return userId;
        } catch (Exception e) {
            throw new IllegalStateException("테스트 준비 실패", e);
        }
    }

    private void exec(Connection conn, String sql) throws Exception {
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.executeUpdate();
        }
    }
}
