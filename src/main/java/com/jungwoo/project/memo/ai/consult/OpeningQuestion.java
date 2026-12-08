package com.jungwoo.project.memo.ai.consult;

import java.util.List;

/**
 * 계획 상담 첫머리의 질문 하나. 막막함("이번 주 어떻게 하지")을 데이터에서 나온 구체적인 질문으로 바꾼다
 * (handoff plan-experience-plan-2026-11-20 §1 5단계).
 *
 * <p>선택지를 누르면 화면은 {@code message}를 그대로 사용자 발화로 보낸다. 답이 초안에 닿는 길은 새로 만들지 않는다 —
 * 대화에 남은 사용자 발화는 이미 계획 생성기까지 간다(21-plan-intent-preservation).
 *
 * @param kind     OVERLAP(약속·반복 일정 겹침) · DEADLINE(가까운 과제 마감) · STUDY_TIME(쓸 시간)
 * @param question 화면에 보일 질문
 * @param choices  고를 답. {@code message}가 null이면 보내지 않고 입력창을 연다("직접 말할게요")
 */
public record OpeningQuestion(String id, String kind, String question, List<Choice> choices) {

    public record Choice(String label, String message) {
    }
}
