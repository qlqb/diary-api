package com.jungwoo.project.memo.execution.dto;

import com.jungwoo.project.memo.execution.domain.ExecutionItem;
import com.jungwoo.project.memo.execution.domain.ExecutionOriginType;
import com.jungwoo.project.memo.execution.domain.ExecutionPriority;
import com.jungwoo.project.memo.execution.domain.ExecutionStatus;
import com.jungwoo.project.memo.execution.domain.PlacementType;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDate;
import java.time.LocalDateTime;

@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class ExecutionItemResponse {

    private Long executionItemId;
    private Long userId;
    private Long topicId;
    /** 이 조각이 속한 프로젝트. 화면에서 프로젝트 이름표를 붙이는 데 쓴다. */
    private Long courseId;
    private Long sourceExecutionItemId;
    private String title;
    private String description;
    private PlacementType placementType;
    private LocalDate scheduledDate;
    private LocalDateTime scheduledStartAt;
    private LocalDateTime scheduledEndAt;
    private Integer expectedMinutes;
    private ExecutionStatus status;
    private ExecutionPriority priority;
    private Integer orderIndex;
    private Long routineId;
    private ExecutionOriginType originType;
    private Boolean modifiedAfterCreation;
    private Long version;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
    /**
     * (2026-12-08) 옮긴 자리에서 어긋난 관계(설계 23번) — 옮기기 응답에만 싣는다. 막지 않고 알려만 준다("자료구조 시험(12/8 화
     * 14:00) 뒤예요"). 비었으면 JSON에서 빠진다.
     */
    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_EMPTY)
    private java.util.List<com.jungwoo.project.memo.relation.RelationIssue> relationIssues;
    /**
     * (2026-12-08, 3단계) 이 항목의 관계 — 일정 탭 범위 조회(withRelations=true)와 옮기기 응답에만 싣는다. 상세의 관계 줄과
     * 블록의 표시("시험 뒤")가 쓴다. 싣지 않은 응답에서는 JSON에서 빠지고, 실었는데 관계가 없으면 빈 목록이다.
     */
    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    private java.util.List<com.jungwoo.project.memo.relation.ItemRelationView> relations;

    public static ExecutionItemResponse from(ExecutionItem item) {
        return ExecutionItemResponse.builder()
                .executionItemId(item.getExecutionItemId())
                .userId(item.getUserId())
                .topicId(item.getTopicId())
                .courseId(item.getCourseId())
                .sourceExecutionItemId(item.getSourceExecutionItemId())
                .title(item.getTitle())
                .description(item.getDescription())
                .placementType(item.getPlacementType())
                .scheduledDate(item.getScheduledDate())
                .scheduledStartAt(item.getScheduledStartAt())
                .scheduledEndAt(item.getScheduledEndAt())
                .expectedMinutes(item.getExpectedMinutes())
                .status(item.getStatus())
                .priority(item.getPriority())
                .orderIndex(item.getOrderIndex())
                .routineId(item.getRoutineId())
                .originType(item.getOriginType())
                .modifiedAfterCreation(item.getModifiedAfterCreation())
                .version(item.getVersion())
                .createdAt(item.getCreatedAt())
                .updatedAt(item.getUpdatedAt())
                .build();
    }
}
