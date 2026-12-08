package com.jungwoo.project.memo.relation;

/** 관계를 누가 걸었나. 시각의 정확성을 증명하는 값이 아니라 출처 표시다. */
public enum RelationBasis {
    /** 계획 AI가 입력 줄(등록된 일정·다음 수업·과제·사용자 말)을 근거로 건 관계 */
    PLAN_AI,
    /** 사용자가 직접 정한 관계(예전 초안의 수업·과제 마감을 옮긴 것 포함) */
    USER
}
