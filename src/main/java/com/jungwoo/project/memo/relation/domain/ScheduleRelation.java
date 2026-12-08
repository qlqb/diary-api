package com.jungwoo.project.memo.relation.domain;

import com.jungwoo.project.memo.relation.PlanRelation;
import com.jungwoo.project.memo.relation.RelationBasis;
import com.jungwoo.project.memo.relation.RelationKind;
import com.jungwoo.project.memo.relation.RelationTargetType;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDate;
import java.time.LocalDateTime;

/** schedule_relations 행 하나(설계 23번, docs/sql/2026-12-08-schedule-relations.sql). */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ScheduleRelation {
    private Long relationId;
    private Long userId;
    private Long executionItemId;
    private RelationKind kind;
    private RelationTargetType targetType;
    private String targetKey;
    private Long targetRoutineId;
    private LocalDate targetSourceDate;
    private Long targetCommitmentId;
    private Long targetAssignmentId;
    private Long targetExecutionItemId;
    private LocalDateTime targetStartAt;
    private LocalDateTime targetEndAt;
    private String targetTitle;
    private String label;
    private RelationBasis basis;
    private Long planVersionId;
    /** [그대로 두기] 때의 경계(3단계). 지금 경계가 이것과 같으면 다시 알리지 않는다. 없으면 null. */
    private LocalDateTime acknowledgedBoundAt;
    private LocalDateTime acknowledgedAt;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;

    public PlanRelation toPlanRelation() {
        return new PlanRelation(kind, targetType, targetRoutineId, targetSourceDate, targetCommitmentId,
                targetAssignmentId, targetExecutionItemId, targetStartAt, targetEndAt, targetTitle, label, basis);
    }

    public static ScheduleRelation of(Long userId, Long executionItemId, PlanRelation r, Long planVersionId) {
        return ScheduleRelation.builder()
                .userId(userId)
                .executionItemId(executionItemId)
                .kind(r.kind())
                .targetType(r.targetType())
                .targetKey(r.targetKey())
                .targetRoutineId(r.routineId())
                .targetSourceDate(r.sourceDate())
                .targetCommitmentId(r.commitmentId())
                .targetAssignmentId(r.assignmentId())
                .targetExecutionItemId(r.executionItemId())
                .targetStartAt(r.targetStartAt())
                .targetEndAt(r.targetEndAt())
                .targetTitle(r.targetTitle())
                .label(r.label())
                .basis(r.basis())
                .planVersionId(planVersionId)
                .build();
    }
}
