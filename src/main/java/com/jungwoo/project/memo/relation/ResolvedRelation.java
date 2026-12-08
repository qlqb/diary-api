package com.jungwoo.project.memo.relation;

import java.time.LocalDateTime;

/**
 * 관계 하나를 지금 다시 읽은 결과. RESOLVED면 대상의 지금 시작·끝, MISSING이면 둘 다 null.
 *
 * @param itemId              관계를 가진 항목(제안 단계에서는 null)
 * @param relationId          저장된 관계의 id(3단계 — [그대로 두기]와 안내의 key에 쓴다). 제안 단계에서는 null
 * @param acknowledgedBoundAt [그대로 두기] 때의 경계. 없으면 null
 */
public record ResolvedRelation(Long itemId, PlanRelation relation, RelationState state,
                               LocalDateTime startAt, LocalDateTime endAt,
                               Long relationId, LocalDateTime acknowledgedBoundAt) {

    public ResolvedRelation(Long itemId, PlanRelation relation, RelationState state,
                            LocalDateTime startAt, LocalDateTime endAt) {
        this(itemId, relation, state, startAt, endAt, null, null);
    }

    /** 저장된 행에서 읽은 관계라면 그 id와 알고 둔 경계를 붙인다. */
    public ResolvedRelation stored(Long id, LocalDateTime acknowledgedBound) {
        return new ResolvedRelation(itemId, relation, state, startAt, endAt, id, acknowledgedBound);
    }

    /** 앞이면 대상 시작, 뒤면 대상 끝. MISSING이면 null. */
    public LocalDateTime bound() {
        if (state != RelationState.RESOLVED) {
            return null;
        }
        return relation.kind() == RelationKind.AFTER ? (endAt != null ? endAt : startAt) : startAt;
    }

    /** 지금 경계. 대상이 없어졌으면 저장 당시 경계 — [그대로 두기]가 무엇을 알고 뒀는지 가리킬 때 쓴다. */
    public LocalDateTime boundOrSnapshot() {
        if (resolved()) {
            return bound();
        }
        return relation == null ? null : relation.snapshotBound();
    }

    public boolean resolved() {
        return state == RelationState.RESOLVED;
    }
}
