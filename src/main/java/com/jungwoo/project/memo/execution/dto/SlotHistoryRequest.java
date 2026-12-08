package com.jungwoo.project.memo.execution.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;
import java.util.List;

/**
 * "이 과목을 이 시각의 자리에 놓으면, 지난 4주 같은 자리에서는 실제로 얼마나 했나"를 묻는 요청.
 *
 * <p>자리는 화면이 지금 보고 있는 배치에서 보낸다. 저장된 일정 미리보기를 서버가 읽지 않는 이유: 초안을 끌어
 * 옮긴 자리는 화면에만 있고 아직 저장되지 않았을 수 있다. 같은 조회를 오늘 화면(틀어진 자리의 근거)에서도 쓴다.
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class SlotHistoryRequest {

    /** 한 번에 물을 자리들. 계획 하나 분량(최대 30개 항목)에 여유를 둔 상한. */
    @NotNull
    @Size(max = 60)
    @Valid
    private List<@NotNull @Valid Slot> slots;

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    @Builder
    public static class Slot {
        /** 응답을 요청과 짝짓는 키(예: proposalItemId). 서버는 해석하지 않고 그대로 돌려준다. */
        @NotNull
        @Size(max = 64)
        private String key;
        /** 과목(프로젝트). 없으면 비교할 기준이 없어 빈 기록을 돌려준다. */
        private Long courseId;
        /** 놓인 시작 시각. 요일과 시간대를 여기서 정한다. */
        @NotNull
        private LocalDateTime startAt;
        /** 이번에 잡은 분량(분). 응답의 비교 문장에 쓴다. */
        @Min(0)
        @Max(1440)
        private Integer plannedMinutes;
    }
}
