package com.jungwoo.project.memo.relation;

/**
 * 관계가 가리키는 대상의 종류. 시각을 베끼지 않고 대상을 가리켜 두면, 대상이 옮겨져도 관계는 새 시각을 따라간다.
 *
 * <ul>
 *   <li>ROUTINE — 반복 일정의 한 회차. 반복 일정 id + 원래 날짜(옮겨진 회차도 원래 날짜로 찾는다).</li>
 *   <li>COMMITMENT — 한 번뿐인 일정(약속·근무).</li>
 *   <li>ASSIGNMENT — 과제 마감(마감 시각, 날짜만 있으면 그다음 날 0시).</li>
 *   <li>ITEM — 시각이 정해진 다른 실행 항목.</li>
 *   <li>TIME — 일정이 아닌 그냥 시각("목요일 18시까지 내야 해"). 시각 자체를 저장한다.</li>
 * </ul>
 */
public enum RelationTargetType {
    ROUTINE,
    COMMITMENT,
    ASSIGNMENT,
    ITEM,
    TIME
}
