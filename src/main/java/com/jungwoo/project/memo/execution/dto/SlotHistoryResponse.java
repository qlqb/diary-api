package com.jungwoo.project.memo.execution.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.List;

/**
 * 한 자리의 지난 기록. 분량 3층(사실 → 제안 → 관점) 중 사실과 관점 조건의 근거다
 * (handoff plan-experience-plan-2026-11-20 §1 4단계).
 *
 * <p>기록이 없으면 {@code weeks}가 비고 {@code averageActualMinutes}·{@code suggestedMinutes}가 null이다.
 * 첫 주에 무엇을 보여줄지는 미해결이라(같은 문서 §4) 서버는 빈 사실을 지어 채우지 않는다.
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class SlotHistoryResponse {

    private String key;
    private Long courseId;
    private DayOfWeek dayOfWeek;
    /** 시간대: MORNING(06~12) · AFTERNOON(12~18) · EVENING(18~24) · NIGHT(00~06). 시작 시각 기준. */
    private String band;
    /** 비교한 기간(지난 4주, 오늘은 뺀다). */
    private LocalDate from;
    private LocalDate to;
    /** 같은 요일·같은 시간대·같은 과목으로 놓였고 실제 시간이 기록된 날들. 오래된 날부터. */
    private List<Week> weeks;
    /** weeks의 실제 시간 평균(분, 반올림). 기록이 없으면 null. */
    private Integer averageActualMinutes;
    /** 실제가 잡은 시간의 80% 미만이었던 날 수. 관점 문장은 이 값이 3 이상일 때만 꺼낸다(화면 규칙). */
    private int underestimateCount;
    /**
     * 이 자리의 크기 — 정확한 평균(반올림 전)을 30분 단위로 올린 값. 화면은 잡은 분량이 이보다 클 때 이 값으로 두자고
     * 제안한다(분량을 고칠 때마다 서버를 다시 부르지 않으려고 기준값을 내려준다). 기록이 없거나 평균이 0이면 null.
     */
    private Integer sizeMinutes;
    /** 이번 요청의 plannedMinutes 기준 제안값(sizeMinutes보다 클 때만). 화면은 sizeMinutes로 다시 비교한다. */
    private Integer suggestedMinutes;

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    @Builder
    public static class Week {
        private LocalDate date;
        private Integer plannedMinutes;
        private Integer actualMinutes;
    }
}
