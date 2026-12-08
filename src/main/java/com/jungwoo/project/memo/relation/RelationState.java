package com.jungwoo.project.memo.relation;

/**
 * 관계 대상을 지금 다시 읽은 결과.
 *
 * <p>DB 오류는 여기 담지 않는다 — 삼키지 않고 그대로 실패시킨다(오류를 "대상 없음"으로 바꾸면 제약이 조용히 사라진다).
 */
public enum RelationState {
    /** 대상이 있고 지금 시각을 안다 */
    RESOLVED,
    /** 대상이 없어졌다 — 삭제, 그 회차 취소(SKIP), 다른 사용자의 id, 시각이 없는 항목 */
    MISSING
}
