package com.jungwoo.project.memo.execution.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/** 자리 기록 조회의 원재료 한 줄(실행 조각 + 그 조각의 기록). 매퍼 결과용이다. */
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class SlotHistoryRow {
    private Long executionItemId;
    private Long courseId;
    private LocalDateTime scheduledStartAt;
    private LocalDateTime scheduledEndAt;
    private Integer expectedMinutes;
    private Long executionRecordId;
    /** COMPLETED / PARTIAL / NOT_DONE */
    private String outcome;
    private Integer actualMinutes;
    private LocalDateTime recordedAt;
}
