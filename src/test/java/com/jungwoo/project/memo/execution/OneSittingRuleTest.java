package com.jungwoo.project.memo.execution;

import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * (2026-11-29) 시각이 정해진 실행 항목은 자정을 넘어도 한 항목이다(초안 4475의 23:40~00:40이 확정에서 통째로 거절됐다).
 * 시작은 그 날짜, 끝은 시작보다 뒤, 길이는 24시간 이하.
 */
class OneSittingRuleTest {

    private static final LocalDate DAY = LocalDate.of(2026, 12, 3);

    @Test
    void 자정을_넘는_항목도_한_항목이다() {
        assertThat(ExecutionItemService.fitsOneSitting(DAY, DAY.atTime(23, 40), DAY.plusDays(1).atTime(0, 40))).isTrue();
        assertThat(ExecutionItemService.fitsOneSitting(DAY, DAY.atTime(23, 0), DAY.plusDays(1).atStartOfDay())).isTrue();
        assertThat(ExecutionItemService.fitsOneSitting(DAY, DAY.atTime(10, 0), DAY.atTime(11, 0))).isTrue();
    }

    @Test
    void 시작이_다른_날이거나_끝이_앞이거나_24시간을_넘으면_아니다() {
        assertThat(ExecutionItemService.fitsOneSitting(DAY, DAY.plusDays(1).atTime(0, 10), DAY.plusDays(1).atTime(1, 0))).isFalse();
        assertThat(ExecutionItemService.fitsOneSitting(DAY, DAY.atTime(23, 40), DAY.atTime(0, 40))).isFalse();
        assertThat(ExecutionItemService.fitsOneSitting(DAY, DAY.atTime(10, 0), DAY.plusDays(1).atTime(10, 1))).isFalse();
        LocalDateTime start = DAY.atTime(9, 0);
        assertThat(ExecutionItemService.fitsOneSitting(DAY, start, start)).isFalse();
    }
}
