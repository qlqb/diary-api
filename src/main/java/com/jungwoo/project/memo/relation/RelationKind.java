package com.jungwoo.project.memo.relation;

/**
 * 항목과 다른 일정의 앞뒤 관계(설계 23번).
 *
 * <ul>
 *   <li>BEFORE — 항목이 대상이 <b>시작하기 전</b>에 끝나야 한다("자료구조 시험 전에 훑기").</li>
 *   <li>AFTER — 항목이 대상이 <b>끝난 뒤</b>에 시작해야 한다("수업 듣고 복습").</li>
 * </ul>
 */
public enum RelationKind {
    BEFORE,
    AFTER
}
