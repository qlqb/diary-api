package com.jungwoo.project.memo.execution;

import com.jungwoo.project.memo.execution.dto.SlotHistoryRequest;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

/** 자리 기록 요청의 입력 검증 — 잘못된 요청은 서비스까지 가지 않고 400이 된다(@Valid). */
class SlotHistoryRequestValidationTest {

    private final Validator validator = Validation.buildDefaultValidatorFactory().getValidator();

    private static SlotHistoryRequest.Slot slot(String key, Integer minutes) {
        return SlotHistoryRequest.Slot.builder().key(key).courseId(1L)
                .startAt(LocalDateTime.parse("2026-11-19T19:00:00")).plannedMinutes(minutes).build();
    }

    private boolean valid(List<SlotHistoryRequest.Slot> slots) {
        return validator.validate(SlotHistoryRequest.builder().slots(slots).build()).isEmpty();
    }

    @Test
    void 정상_요청은_통과한다() {
        assertThat(valid(List.of(slot("1", 180)))).isTrue();
    }

    @Test
    void 빈_슬롯_요소는_거부한다() {
        assertThat(valid(new ArrayList<>(Arrays.asList(slot("1", 60), null)))).isFalse();
    }

    @Test
    void 키_길이와_분량_범위를_넘으면_거부한다() {
        assertThat(valid(List.of(slot("x".repeat(65), 60)))).isFalse();
        assertThat(valid(List.of(slot("1", -1)))).isFalse();
        assertThat(valid(List.of(slot("1", 1441)))).isFalse();
    }

    @Test
    void 자리는_한_번에_60개까지다() {
        assertThat(valid(IntStream.range(0, 60).mapToObj(i -> slot(String.valueOf(i), 30)).toList())).isTrue();
        assertThat(valid(IntStream.range(0, 61).mapToObj(i -> slot(String.valueOf(i), 30)).toList())).isFalse();
    }

    @Test
    void 시작_시각이_없으면_거부한다() {
        SlotHistoryRequest.Slot noStart = SlotHistoryRequest.Slot.builder().key("1").courseId(1L).plannedMinutes(30).build();
        assertThat(valid(List.of(noStart))).isFalse();
    }
}
