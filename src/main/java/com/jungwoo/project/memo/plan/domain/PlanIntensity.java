package com.jungwoo.project.memo.plan.domain;

import lombok.Getter;
import lombok.RequiredArgsConstructor;

/**
 * 계획 강도 — 쓸 수 있는 시간을 얼마나 채울지. (2026-11-29) 네 단계다. 이름은 무엇을 비워 두는지로 정한다:
 *
 * <pre>
 *   LIGHT    널널하게   하루 1~2덩어리, 핵심만
 *   NORMAL   적당히     하루의 절반쯤 공부하고 나머지는 비운다
 *   HIGH     많이       꽉 채우기에서 하루 한두 번 긴 휴식과 하루 중 한 덩어리(예: 저녁)를 더 비운다
 *   FOCUSED  꽉 채우기  잠·식사·이동·등록 일정·짧은 휴식만 비운다
 * </pre>
 *
 * 순서는 LIGHT &lt; NORMAL &lt; HIGH &lt; FOCUSED(선언 순서 = ordinal). 예전에는 셋(가볍게·보통·집중)이었고, 상담 AI가
 * "시험이 가깝다 → 집중"처럼 상황별로 정해진 규칙으로 골랐다. 이제 프롬프트는 단계의 뜻만 주고, 상담 AI가 대화와
 * 사용자에 대해 아는 것으로 추정한다(확신이 없을 때만 한 번 묻는다 — DraftTurnResolver).
 *
 * ★ 기존 이름(LIGHT/NORMAL/FOCUSED)은 바꾸지 않는다. ai_proposals.plan_intensity·plan_versions.intensity에 저장된
 * 값이 계속 읽혀야 한다. HIGH를 저장하려면 docs/sql/2026-11-29-plan-intensity-high.sql로 CHECK 제약을 넓혀야 한다.
 *
 * ★ 비율(fillPercent)은 이제 계획 AI에게 주지 않는다(계획 프롬프트는 뜻만 준다 — PeriodPlanDraftGenerator.intensityWord).
 * 화면·기록에 보이는 학습 예산 숫자(target_minutes)를 만드는 데만 쓴다. 예산은 "추정 남는 시간 × 비율"이다(고정
 * 시간이 아닌 이유는 11-period-plan.md §5-1-1). 100% 모드는 없다.
 *
 * ★ 과거 PlanVersion.target_minutes는 그때 저장된 값이다. 다시 계산하지 않는다.
 */
@Getter
@RequiredArgsConstructor
public enum PlanIntensity {

    /** 널널하게 — 하루 1~2덩어리, 핵심만. */
    LIGHT(40, "널널하게"),
    /** 적당히 — 하루의 절반쯤 공부하고 나머지는 비운다. */
    NORMAL(65, "적당히"),
    /** 많이 — 꽉 채우기에서 긴 휴식 한두 번과 하루 중 한 덩어리(예: 저녁)를 더 비운다. (2026-11-29) 새로 생겼다. */
    HIGH(75, "많이"),
    /** 꽉 채우기 — 잠·식사·이동·등록 일정·짧은 휴식만 비운다. */
    FOCUSED(85, "꽉 채우기");

    /** 학습 예산은 이 단위로 내림한다 — 배치 격자(15분)와 맞춘다. */
    public static final int TARGET_ROUNDING_MINUTES = 15;

    /** 강도가 지정되지 않았고 직전 계획도 없을 때 쓰는 값. */
    public static final PlanIntensity DEFAULT = NORMAL;

    /** 추정 가용시간 중 학습에 배정하는 비율(%). */
    private final int fillPercent;

    /** 사용자에게 보이는 이름. 상담의 빠른 답 버튼 문구와 같다(상담 AI가 이 말을 enum으로 읽는다). */
    private final String label;

    /**
     * 이 강도로 주어진 가용시간을 계획할 때의 학습 예산(분).
     *
     * <p>가용시간 × 비율을 15분 단위로 내린다. 예: 600분이면 LIGHT 240, NORMAL 390, HIGH 450,
     * FOCUSED 510. 가용시간이 0이면 0이고, 그때 호출부는 항목을 억지로 만들지 않는다.
     *
     * @param estimatedAvailableMinutes 계획 기간의 AvailabilityWindow 분 합계(0 이상)
     */
    public int targetMinutesFor(int estimatedAvailableMinutes) {
        if (estimatedAvailableMinutes < 0) {
            throw new IllegalArgumentException("가용시간은 0 이상이어야 한다: " + estimatedAvailableMinutes);
        }
        int raw = Math.toIntExact(Math.floorDiv((long) estimatedAvailableMinutes * fillPercent, 100L));
        return raw - raw % TARGET_ROUNDING_MINUTES;
    }

    /** 화면에 "남는 시간의 65%"처럼 보여줄 값. */
    public double fillRatio() {
        return fillPercent / 100.0;
    }
}
