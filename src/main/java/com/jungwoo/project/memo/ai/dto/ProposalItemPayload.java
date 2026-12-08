package com.jungwoo.project.memo.ai.dto;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.jungwoo.project.memo.ai.domain.ProposalOperation;
import com.jungwoo.project.memo.execution.domain.PlacementType;
import com.jungwoo.project.memo.plan.domain.ActionType;
import com.jungwoo.project.memo.plan.domain.DoneCriteriaSource;

import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * ai_proposal_items.original_payload / edited_payload에 저장되는 JSON의 자바 표현.
 * targetDate는 서버가 요청의 targetDate로 확정해 넣는다 — 모델 출력에 맡기지 않는다.
 *
 * placementType이 DATE_ONLY면 scheduledStartAt/scheduledEndAt은 항상 null이고,
 * TIME_FIXED면 둘 다 not null이며 그 날짜가 targetDate와 같아야 한다 (execution_items의
 * 배치 무결성 조건과 동일). UNSCHEDULED면 scheduledStartAt/scheduledEndAt이 모두 null이고
 * targetDate는 아직 확정되지 않은 최초 추정값(대개 오늘)일 뿐이며, 7일 범위 배치 미리보기가
 * 실제 날짜를 결정한 뒤 적용 시점에 최종 날짜로 교체된다.
 *
 * 이 JSON은 스키마 없는 컬럼에 그대로 저장되므로 필드가 늘어날 수 있다 — 예전에 저장된 행이
 * 새 코드에서 읽히지 않는 상황(=적용 불가)을 막기 위해 모르는 필드는 무시하고 읽는다.
 *
 * earliestStartDate/deadlineDate는 UNSCHEDULED 후보를 Timefold가 배치할 때 참고하는
 * 선택적 힌트다. AI_INFERRED 값이며 사용자가 직접 확정한 사실이 아니므로 HARD 제약으로
 * 승격하지 않는다(마감일만 예외 — 사용자가 명시한 마감은 강한 제약으로 다룬다).
 *
 * deadlineAt은 그 힌트와 다른 값이다. 근거가 있을 때만 채워지는 시각이고, 확정 시
 * execution_items.deadline_at으로 복사돼 롤링 배치까지 살아남는다. deadlineDate는
 * 확정에서 끊기므로 둘의 수명이 다르다 — 둘 다 있으면 deadlineAt이 이긴다.
 *
 * operation부터 뒤쪽 필드는 기존 조각을 조정하는 제안(REDUCE/MOVE/DROP) 전용이다. 이 값들이
 * 없는(=이 기능 이전에 저장된) JSON은 Jackson이 전부 null로 읽고, operation이 null이면
 * CREATE로 취급하므로 기존 제안이 그대로 동작한다. before* 값은 화면에 "30분 -> 20분"처럼
 * 변경 전후를 보여주기 위해 제안 생성 시점의 대상 조각 상태를 복사해 둔 것이다(실제 적용
 * 안전성은 before 값이 아니라 base_version이 보장한다).
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record ProposalItemPayload(
        String title,
        String description,
        Integer expectedMinutes,
        String priority,
        LocalDate targetDate,
        PlacementType placementType,
        LocalDateTime scheduledStartAt,
        LocalDateTime scheduledEndAt,
        LocalDate earliestStartDate,
        LocalDate deadlineDate,
        ProposalOperation operation,
        Long targetExecutionItemId,
        Long targetBaseVersion,
        String beforeTitle,
        Integer beforeExpectedMinutes,
        LocalDate beforeScheduledDate,
        String reason,
        /**
         * 이 항목이 속한 프로젝트. 기간 계획 경로에서만 값이 있고, 없으면(=이 필드가 생기기
         * 전에 저장된 JSON 포함) 적용 시 제안이 달린 대화의 프로젝트를 따른다.
         */
        Long courseId,

        /**
         * 근거 있는 마감 시각. 확정 시 execution_items.deadline_at으로 복사된다.
         * 이 필드가 생기기 전에 저장된 JSON은 Jackson이 null로 읽는다.
         */
        LocalDateTime deadlineAt,

        /** 이 항목이 다루는 학습 항목. 확정 시 execution_items.topic_id로 남는다. */
        Long topicId,

        /**
         * 계획 경로가 채우는 학습 정보. 다른 제안 경로에는 채울 근거가 없어 전부 null이다.
         *
         * <p>doneCriteria와 sourceLocator는 description에도 합쳐져 저장되지만(스냅샷 보존),
         * 화면이 그 문자열을 다시 쪼개게 두지 않으려고 따로 싣는다 — 표시 형식이 바뀔 때마다
         * 파싱이 깨지는 계약은 계약이 아니다.
         */
        ActionType actionType,
        String doneCriteria,
        DoneCriteriaSource doneCriteriaSource,
        String sourceLocator,

        /**
         * 마감의 출처(CLASS / ASSIGNMENT / AI_PROPOSED / USER, 2026-12-08부터 SCHEDULE / TIME). 이 필드가 생기기 전 payload는 null로
         * 읽힌다. 2026-12-08부터 deadlineAt은 관계(relations) 중 가장 이른 "전" 경계를 화면 호환용으로 옮겨 둔 값이고, 확정은 이 값을
         * 마감으로 쓰지 않는다 — 관계를 저장한다. AI_PROPOSED(근거 없는 완료 목표)는 더 만들지 않는다.
         */
        String deadlineSource,

        /**
         * (2026-11-28) 계획 AI가 제안한 시작 시각. 배치 미리보기가 검사해 통과하면 이 시각을 쓰고, 아니면 배치기가 옮긴다.
         * 사용자가 말한 고정 시각(TIME_FIXED)과 다르다 — 이건 제안이라 placementType은 UNSCHEDULED로 남는다.
         */
        LocalDateTime suggestedStartAt,
        /** 그 시각을 고른 이유 한 줄. 저장만 한다. */
        String timeReason,
        /**
         * (2026-12-08) 이 항목과 다른 일정의 앞뒤 관계(설계 23번). 확정이 이 값으로 schedule_relations를 쓴다.
         * null이면 이 필드가 생기기 전 payload(예전 초안)이고, 빈 목록이면 관계가 없는 항목이다 — 둘을 구분한다.
         */
        java.util.List<com.jungwoo.project.memo.relation.PlanRelation> relations
) {

    /** 계획 AI의 시각 제안을 함께 담은 새 후보(기간 계획 경로). */
    public static ProposalItemPayload create(
            String title, String description, Integer expectedMinutes, String priority, LocalDate targetDate,
            PlacementType placementType, LocalDateTime scheduledStartAt, LocalDateTime scheduledEndAt,
            LocalDate earliestStartDate, LocalDate deadlineDate, Long courseId, LocalDateTime deadlineAt,
            Long topicId, ActionType actionType, String doneCriteria,
            DoneCriteriaSource doneCriteriaSource, String sourceLocator, String deadlineSource,
            LocalDateTime suggestedStartAt, String timeReason
    ) {
        return create(title, description, expectedMinutes, priority, targetDate, placementType, scheduledStartAt,
                scheduledEndAt, earliestStartDate, deadlineDate, courseId, deadlineAt, topicId, actionType,
                doneCriteria, doneCriteriaSource, sourceLocator, deadlineSource, suggestedStartAt, timeReason, null);
    }

    /** 관계까지 담은 새 후보(2026-12-08, 기간 계획 경로). */
    public static ProposalItemPayload create(
            String title, String description, Integer expectedMinutes, String priority, LocalDate targetDate,
            PlacementType placementType, LocalDateTime scheduledStartAt, LocalDateTime scheduledEndAt,
            LocalDate earliestStartDate, LocalDate deadlineDate, Long courseId, LocalDateTime deadlineAt,
            Long topicId, ActionType actionType, String doneCriteria,
            DoneCriteriaSource doneCriteriaSource, String sourceLocator, String deadlineSource,
            LocalDateTime suggestedStartAt, String timeReason,
            java.util.List<com.jungwoo.project.memo.relation.PlanRelation> relations
    ) {
        return new ProposalItemPayload(title, description, expectedMinutes, priority, targetDate,
                placementType, scheduledStartAt, scheduledEndAt, earliestStartDate, deadlineDate,
                ProposalOperation.CREATE, null, null, null, null, null, null, courseId, deadlineAt, topicId,
                actionType, doneCriteria, doneCriteriaSource, sourceLocator, deadlineSource,
                suggestedStartAt, timeReason, relations);
    }

    /** 새 실행 조각을 만드는(기존 흐름 그대로인) 후보. */
    public static ProposalItemPayload create(
            String title, String description, Integer expectedMinutes, String priority, LocalDate targetDate,
            PlacementType placementType, LocalDateTime scheduledStartAt, LocalDateTime scheduledEndAt,
            LocalDate earliestStartDate, LocalDate deadlineDate
    ) {
        return create(title, description, expectedMinutes, priority, targetDate,
                placementType, scheduledStartAt, scheduledEndAt, earliestStartDate, deadlineDate, null, null);
    }

    /** 프로젝트가 지정된 새 후보(기간 계획 경로). */
    public static ProposalItemPayload create(
            String title, String description, Integer expectedMinutes, String priority, LocalDate targetDate,
            PlacementType placementType, LocalDateTime scheduledStartAt, LocalDateTime scheduledEndAt,
            LocalDate earliestStartDate, LocalDate deadlineDate, Long courseId
    ) {
        return create(title, description, expectedMinutes, priority, targetDate,
                placementType, scheduledStartAt, scheduledEndAt, earliestStartDate, deadlineDate,
                courseId, null, null, null, null, null, null);
    }

    /** 마감 시각까지 가진 새 후보(판단층 경로). */
    public static ProposalItemPayload create(
            String title, String description, Integer expectedMinutes, String priority, LocalDate targetDate,
            PlacementType placementType, LocalDateTime scheduledStartAt, LocalDateTime scheduledEndAt,
            LocalDate earliestStartDate, LocalDate deadlineDate, Long courseId, LocalDateTime deadlineAt
    ) {
        return create(title, description, expectedMinutes, priority, targetDate, placementType,
                scheduledStartAt, scheduledEndAt, earliestStartDate, deadlineDate, courseId, deadlineAt, null);
    }

    /** 학습 항목까지 아는 새 후보(조각 생성 경로). */
    public static ProposalItemPayload create(
            String title, String description, Integer expectedMinutes, String priority, LocalDate targetDate,
            PlacementType placementType, LocalDateTime scheduledStartAt, LocalDateTime scheduledEndAt,
            LocalDate earliestStartDate, LocalDate deadlineDate, Long courseId, LocalDateTime deadlineAt,
            Long topicId
    ) {
        return create(title, description, expectedMinutes, priority, targetDate, placementType,
                scheduledStartAt, scheduledEndAt, earliestStartDate, deadlineDate, courseId, deadlineAt,
                topicId, null, null, null, null);
    }

    /** 조각 생성이 채운 학습 정보까지 담은 후보. */
    public static ProposalItemPayload create(
            String title, String description, Integer expectedMinutes, String priority, LocalDate targetDate,
            PlacementType placementType, LocalDateTime scheduledStartAt, LocalDateTime scheduledEndAt,
            LocalDate earliestStartDate, LocalDate deadlineDate, Long courseId, LocalDateTime deadlineAt,
            Long topicId, ActionType actionType, String doneCriteria,
            DoneCriteriaSource doneCriteriaSource, String sourceLocator
    ) {
        return create(title, description, expectedMinutes, priority, targetDate, placementType,
                scheduledStartAt, scheduledEndAt, earliestStartDate, deadlineDate, courseId, deadlineAt,
                topicId, actionType, doneCriteria, doneCriteriaSource, sourceLocator, null);
    }

    public static ProposalItemPayload create(
            String title, String description, Integer expectedMinutes, String priority, LocalDate targetDate,
            PlacementType placementType, LocalDateTime scheduledStartAt, LocalDateTime scheduledEndAt,
            LocalDate earliestStartDate, LocalDate deadlineDate, Long courseId, LocalDateTime deadlineAt,
            Long topicId, ActionType actionType, String doneCriteria,
            DoneCriteriaSource doneCriteriaSource, String sourceLocator, String deadlineSource
    ) {
        return create(title, description, expectedMinutes, priority, targetDate, placementType,
                scheduledStartAt, scheduledEndAt, earliestStartDate, deadlineDate, courseId, deadlineAt,
                topicId, actionType, doneCriteria, doneCriteriaSource, sourceLocator, deadlineSource, null, null);
    }

    /** 기존 조각을 조정하는 후보. */
    public static ProposalItemPayload adjust(
            ProposalOperation operation, Long targetExecutionItemId, Long targetBaseVersion,
            String title, Integer expectedMinutes, String priority, LocalDate targetDate,
            String beforeTitle, Integer beforeExpectedMinutes, LocalDate beforeScheduledDate, String reason
    ) {
        return adjust(operation, targetExecutionItemId, targetBaseVersion, title, expectedMinutes, priority,
                targetDate, null, null, beforeTitle, beforeExpectedMinutes, beforeScheduledDate, reason);
    }

    /**
     * 시각까지 함께 옮기는 조정 후보(MOVE). scheduledStartAt/scheduledEndAt은 "옮긴 뒤"의
     * 시각이며, 시각이 정해진(TIME_FIXED) 대상에만 채워진다 — 그 외에는 null이고 이때 payload는
     * 위 축약 생성자와 동일하다.
     */
    public static ProposalItemPayload adjust(
            ProposalOperation operation, Long targetExecutionItemId, Long targetBaseVersion,
            String title, Integer expectedMinutes, String priority, LocalDate targetDate,
            LocalDateTime scheduledStartAt, LocalDateTime scheduledEndAt,
            String beforeTitle, Integer beforeExpectedMinutes, LocalDate beforeScheduledDate, String reason
    ) {
        return new ProposalItemPayload(title, null, expectedMinutes, priority, targetDate,
                null, scheduledStartAt, scheduledEndAt, null, null,
                operation, targetExecutionItemId, targetBaseVersion,
                beforeTitle, beforeExpectedMinutes, beforeScheduledDate, reason, null, null, null,
                null, null, null, null, null, null, null, null);
    }

    /**
     * operation이 비어 있는 예전 payload는 CREATE로 읽는다.
     *
     * 아래 두 메서드에는 @JsonIgnore가 반드시 필요하다 — 특히 isAdjustment()는 Jackson이
     * boolean getter로 인식해 "adjustment" 필드를 JSON에 함께 써버리고, 그렇게 저장된 JSON을
     * 다시 읽을 때 알 수 없는 필드로 역직렬화가 실패한다(저장은 되는데 적용이 안 되는 상태).
     */
    @JsonIgnore
    public ProposalOperation effectiveOperation() {
        return operation != null ? operation : ProposalOperation.CREATE;
    }

    @JsonIgnore
    public boolean isAdjustment() {
        return effectiveOperation() != ProposalOperation.CREATE;
    }
}
