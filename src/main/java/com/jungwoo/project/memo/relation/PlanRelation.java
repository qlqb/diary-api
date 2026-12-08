package com.jungwoo.project.memo.relation;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;

import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * 항목 하나의 관계 하나 — 제안 payload·응답·저장 행이 같은 모양을 쓴다(설계 23번).
 *
 * <p>대상은 종류별 키(반복 일정 id+원래 날짜, 약속 id, 과제 id, 항목 id)로 가리키고, 시각은 스냅숏으로 함께 둔다.
 * 스냅숏은 표시와 "대상이 없어졌을 때 무엇이었나"를 말하는 데만 쓴다 — 확인·배치는 대상을 다시 읽는다.
 * 앞(BEFORE)은 대상의 <b>시작</b>, 뒤(AFTER)는 대상의 <b>끝</b>이 경계다. 과제·그냥 시각은 시작=끝이다.
 *
 * @param kind            앞/뒤
 * @param targetType      대상 종류
 * @param routineId       ROUTINE: 반복 일정 id
 * @param sourceDate      ROUTINE: 그 회차의 원래 날짜
 * @param commitmentId    COMMITMENT: 약속 id
 * @param assignmentId    ASSIGNMENT: 과제 id
 * @param executionItemId ITEM: 대상 항목 id
 * @param targetStartAt   대상 시작(스냅숏, TIME이면 그 시각 자체)
 * @param targetEndAt     대상 끝(스냅숏, TIME·과제는 시작과 같다)
 * @param targetTitle     대상의 원래 이름(스냅숏, 예: "자료구조")
 * @param label           AI가 붙인 이름(예: "자료구조 시험"). 없으면 targetTitle을 쓴다
 * @param basis           누가 걸었나
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonIgnoreProperties(ignoreUnknown = true)
public record PlanRelation(
        RelationKind kind,
        RelationTargetType targetType,
        Long routineId,
        LocalDate sourceDate,
        Long commitmentId,
        Long assignmentId,
        Long executionItemId,
        LocalDateTime targetStartAt,
        LocalDateTime targetEndAt,
        String targetTitle,
        String label,
        RelationBasis basis
) {

    public static final int MAX_LABEL = 60;

    /** 같은 대상을 두 번 걸지 않게 묶는 키. 저장 행의 UNIQUE(execution_item_id, kind, target_key)에 쓰인다. */
    @JsonIgnore
    public String targetKey() {
        if (targetType == null) {
            return null;
        }
        return switch (targetType) {
            case ROUTINE -> "ROUTINE:" + routineId + ":" + sourceDate;
            case COMMITMENT -> "COMMITMENT:" + commitmentId;
            case ASSIGNMENT -> "ASSIGNMENT:" + assignmentId;
            case ITEM -> "ITEM:" + executionItemId;
            case TIME -> "TIME:" + targetStartAt;
        };
    }

    /** 종류별 필수 키가 다 있고 나머지 키는 비어 있는가. 아니면 저장·확인하지 않는다. */
    @JsonIgnore
    public boolean wellFormed() {
        if (kind == null || targetType == null || basis == null) {
            return false;
        }
        int keys = (routineId != null ? 1 : 0) + (commitmentId != null ? 1 : 0) + (assignmentId != null ? 1 : 0)
                + (executionItemId != null ? 1 : 0);
        boolean dateOnlyForRoutine = targetType == RelationTargetType.ROUTINE ? sourceDate != null : sourceDate == null;
        if (keys > 1 || !dateOnlyForRoutine) {
            return false;
        }
        return switch (targetType) {
            case ROUTINE -> routineId != null;
            case COMMITMENT -> commitmentId != null;
            case ASSIGNMENT -> assignmentId != null;
            case ITEM -> executionItemId != null;
            case TIME -> keys == 0 && targetStartAt != null;
        };
    }

    /** 스냅숏 기준 경계: 앞이면 대상 시작, 뒤면 대상 끝. */
    @JsonIgnore
    public LocalDateTime snapshotBound() {
        if (kind == RelationKind.AFTER) {
            return targetEndAt != null ? targetEndAt : targetStartAt;
        }
        return targetStartAt;
    }

    /** 화면·맥락에 부를 이름. AI가 붙인 이름이 먼저, 없으면 대상의 원래 이름. 둘 다 없으면 null(그냥 시각). */
    @JsonIgnore
    public String displayName() {
        if (label != null && !label.isBlank()) {
            return label.strip();
        }
        return targetTitle == null || targetTitle.isBlank() ? null : targetTitle.strip();
    }

    public static PlanRelation time(RelationKind kind, LocalDateTime at, String label, RelationBasis basis) {
        return new PlanRelation(kind, RelationTargetType.TIME, null, null, null, null, null, at, at, null,
                cut(label), basis);
    }

    public PlanRelation withSnapshot(LocalDateTime startAt, LocalDateTime endAt) {
        return new PlanRelation(kind, targetType, routineId, sourceDate, commitmentId, assignmentId, executionItemId,
                startAt, endAt, targetTitle, label, basis);
    }

    public PlanRelation withBasis(RelationBasis newBasis) {
        return new PlanRelation(kind, targetType, routineId, sourceDate, commitmentId, assignmentId, executionItemId,
                targetStartAt, targetEndAt, targetTitle, label, newBasis);
    }

    static String cut(String value) {
        if (value == null) {
            return null;
        }
        String s = value.strip();
        if (s.isEmpty()) {
            return null;
        }
        return s.length() <= MAX_LABEL ? s : s.substring(0, MAX_LABEL);
    }
}
