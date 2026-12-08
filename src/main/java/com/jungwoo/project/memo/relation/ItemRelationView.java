package com.jungwoo.project.memo.relation;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.time.LocalDateTime;

/**
 * 항목 응답에 싣는 관계 하나(설계 23번 3단계). 일정 탭이 상세의 관계 줄과 블록의 표시("시험 뒤")에 쓴다.
 *
 * @param relationId    저장된 관계 id
 * @param kind          앞/뒤
 * @param targetType    대상 종류
 * @param label         AI가 붙인 이름(예: "자료구조 시험"). 없으면 null
 * @param targetTitle   대상의 원래 이름(스냅숏)
 * @param targetStartAt 대상 시작 — 지금 다시 읽은 값. 대상이 없어졌으면 저장 당시 값
 * @param targetEndAt   대상 끝 — 위와 같다
 * @param state         RESOLVED(대상을 찾음) · MISSING(대상이 없어짐)
 * @param basis         누가 걸었나
 * @param passed        앞 관계의 경계가 이미 지났다(시험이 끝났다) — 더는 어긋남을 말하지 않는다. 상세에 "지남"
 * @param issue         그 항목의 지금 자리가 이 관계를 어기면 그 안내(알고 뒀는지 포함). 시각이 있는 PLANNED 항목만 본다
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record ItemRelationView(Long relationId, RelationKind kind, RelationTargetType targetType, String label,
                               String targetTitle, LocalDateTime targetStartAt, LocalDateTime targetEndAt,
                               RelationState state, RelationBasis basis, boolean passed, RelationIssue issue) {

    static ItemRelationView of(ResolvedRelation rr, RelationIssue issue, LocalDateTime now) {
        PlanRelation r = rr.relation();
        LocalDateTime start = rr.resolved() ? rr.startAt() : r.targetStartAt();
        LocalDateTime end = rr.resolved() ? rr.endAt() : r.targetEndAt();
        LocalDateTime bound = rr.boundOrSnapshot();
        boolean passed = r.kind() == RelationKind.BEFORE && bound != null && now != null && bound.isBefore(now);
        return new ItemRelationView(rr.relationId(), r.kind(), r.targetType(), r.label(), r.targetTitle(), start, end,
                rr.state(), r.basis(), passed, issue);
    }
}
