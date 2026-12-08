package com.jungwoo.project.memo.execution;

import com.jungwoo.project.memo.execution.dto.SlotHistoryRequest;
import com.jungwoo.project.memo.execution.dto.SlotHistoryResponse;
import com.jungwoo.project.memo.execution.dto.SlotHistoryRow;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Clock;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 자리 기록 — 같은 과목·같은 요일·같은 시간대의 지난 4주.
 * 예시 숫자는 프로토타입의 과소추정 사례(목요일 저녁 3시간 ↔ 지난 4주 평균 1시간 40분)를 그대로 쓴다.
 */
@ExtendWith(MockitoExtension.class)
class SlotHistoryServiceTest {

    private static final long USER = 7L;
    private static final long NETWORK = 14L;
    /** 2026-11-19(목) 21:10 KST = 12:10 UTC */
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-11-19T12:10:00Z"), ZoneOffset.UTC);

    @Mock
    private ExecutionRecordMapper executionRecordMapper;

    private SlotHistoryService service;

    @BeforeEach
    void setUp() {
        service = new SlotHistoryService(executionRecordMapper, CLOCK);
    }

    private static long recordSeq = 1000;

    private static SlotHistoryRow row(long itemId, long courseId, String start, int expected, int actual, String recordedAt) {
        return row(itemId, courseId, start, expected, "COMPLETED", actual, recordedAt);
    }

    private static SlotHistoryRow row(long itemId, long courseId, String start, int expected, String outcome,
                                      Integer actual, String recordedAt) {
        LocalDateTime s = LocalDateTime.parse(start);
        return SlotHistoryRow.builder().executionItemId(itemId).courseId(courseId).scheduledStartAt(s)
                .scheduledEndAt(s.plusMinutes(expected)).expectedMinutes(expected).executionRecordId(recordSeq++)
                .outcome(outcome).actualMinutes(actual).recordedAt(LocalDateTime.parse(recordedAt)).build();
    }

    private static SlotHistoryRequest.Slot thursdayEvening(int planned) {
        return SlotHistoryRequest.Slot.builder().key("1").courseId(NETWORK)
                .startAt(LocalDateTime.parse("2026-11-19T19:00:00")).plannedMinutes(planned).build();
    }

    @Test
    void 같은_요일_시간대_과목의_지난_4주_평균과_적게_잡았던_날을_센다() {
        when(executionRecordMapper.findSlotHistoryRows(eq(USER), eq(List.of(NETWORK)),
                eq(LocalDateTime.parse("2026-10-22T00:00:00")), eq(LocalDateTime.parse("2026-11-19T00:00:00"))))
                .thenReturn(List.of(
                        row(1, NETWORK, "2026-10-22T19:00:00", 180, 90, "2026-10-22T22:00:00"),
                        row(2, NETWORK, "2026-10-29T19:00:00", 180, 110, "2026-10-29T22:00:00"),
                        row(3, NETWORK, "2026-11-05T19:30:00", 150, 80, "2026-11-05T22:00:00"),
                        row(4, NETWORK, "2026-11-12T19:00:00", 180, 120, "2026-11-12T22:00:00")));

        SlotHistoryResponse h = service.history(USER, List.of(thursdayEvening(180))).get(0);

        assertThat(h.getDayOfWeek()).isEqualTo(DayOfWeek.THURSDAY);
        assertThat(h.getBand()).isEqualTo("EVENING");
        assertThat(h.getFrom()).isEqualTo(LocalDate.parse("2026-10-22"));
        assertThat(h.getTo()).isEqualTo(LocalDate.parse("2026-11-18"));
        assertThat(h.getWeeks()).hasSize(4);
        assertThat(h.getAverageActualMinutes()).isEqualTo(100);
        assertThat(h.getUnderestimateCount()).isEqualTo(4);
        // 평균 100분 → 30분 단위로 올린 자리 크기 120분. 잡은 180분이 더 크니 제안한다.
        assertThat(h.getSizeMinutes()).isEqualTo(120);
        assertThat(h.getSuggestedMinutes()).isEqualTo(120);
    }

    @Test
    void 다른_요일이나_다른_시간대나_다른_과목은_세지_않는다() {
        when(executionRecordMapper.findSlotHistoryRows(eq(USER), anyList(), any(), any())).thenReturn(List.of(
                row(1, NETWORK, "2026-11-12T19:00:00", 180, 120, "2026-11-12T22:00:00"),
                row(2, NETWORK, "2026-11-11T19:00:00", 180, 30, "2026-11-11T22:00:00"),   // 수요일
                row(3, NETWORK, "2026-11-12T14:00:00", 180, 30, "2026-11-12T16:00:00"),   // 같은 날 오후
                row(4, 99L, "2026-11-12T20:00:00", 180, 30, "2026-11-12T22:00:00")));       // 다른 과목

        SlotHistoryResponse h = service.history(USER, List.of(thursdayEvening(180))).get(0);

        assertThat(h.getWeeks()).extracting(SlotHistoryResponse.Week::getActualMinutes).containsExactly(120);
    }

    @Test
    void 같은_날_같은_자리의_조각은_하루로_합친다() {
        when(executionRecordMapper.findSlotHistoryRows(eq(USER), anyList(), any(), any())).thenReturn(List.of(
                row(1, NETWORK, "2026-11-12T19:00:00", 60, 50, "2026-11-12T20:00:00"),
                row(2, NETWORK, "2026-11-12T20:30:00", 60, 40, "2026-11-12T21:30:00")));

        SlotHistoryResponse.Week w = service.history(USER, List.of(thursdayEvening(120))).get(0).getWeeks().get(0);

        assertThat(w.getPlannedMinutes()).isEqualTo(120);
        assertThat(w.getActualMinutes()).isEqualTo(90);
    }

    @Test
    void 한_조각의_기록이_여럿이면_최근_것만_쓴다() {
        when(executionRecordMapper.findSlotHistoryRows(eq(USER), anyList(), any(), any())).thenReturn(List.of(
                row(1, NETWORK, "2026-11-12T19:00:00", 180, 60, "2026-11-12T22:00:00"),
                row(1, NETWORK, "2026-11-12T19:00:00", 180, 150, "2026-11-13T09:00:00")));

        SlotHistoryResponse h = service.history(USER, List.of(thursdayEvening(180))).get(0);

        assertThat(h.getWeeks()).extracting(SlotHistoryResponse.Week::getActualMinutes).containsExactly(150);
        assertThat(h.getUnderestimateCount()).isZero(); // 150 >= 180 * 0.8
    }

    @Test
    void 최신_기록이_안_함이나_실제_시간_모름이면_예전_기록을_쓰지_않는다() {
        // 회고에서 고쳐 쓴 기록이 진실이다. 쓸 수 있는 기록만 먼저 거르면 예전 100분이 되살아난다.
        when(executionRecordMapper.findSlotHistoryRows(eq(USER), anyList(), any(), any())).thenReturn(List.of(
                row(1, NETWORK, "2026-11-12T19:00:00", 180, "COMPLETED", 100, "2026-11-12T22:00:00"),
                row(1, NETWORK, "2026-11-12T19:00:00", 180, "NOT_DONE", null, "2026-11-13T09:00:00")));

        SlotHistoryResponse h = service.history(USER, List.of(thursdayEvening(180))).get(0);

        assertThat(h.getWeeks()).isEmpty();
        assertThat(h.getSizeMinutes()).isNull();
    }

    @Test
    void 같은_시각에_기록이_둘이면_나중에_들어간_기록을_쓴다() {
        LocalDateTime same = LocalDateTime.parse("2026-11-12T22:00:00");
        SlotHistoryRow older = row(1, NETWORK, "2026-11-12T19:00:00", 180, "COMPLETED", 60, "2026-11-12T22:00:00");
        SlotHistoryRow newer = row(1, NETWORK, "2026-11-12T19:00:00", 180, "COMPLETED", 150, "2026-11-12T22:00:00");
        assertThat(older.getRecordedAt()).isEqualTo(same);
        when(executionRecordMapper.findSlotHistoryRows(eq(USER), anyList(), any(), any())).thenReturn(List.of(newer, older));

        assertThat(service.history(USER, List.of(thursdayEvening(180))).get(0).getWeeks())
                .extracting(SlotHistoryResponse.Week::getActualMinutes).containsExactly(150);
    }

    @Test
    void 그날_조각_하나라도_실제_시간을_모르면_그날은_비교에서_뺀다() {
        when(executionRecordMapper.findSlotHistoryRows(eq(USER), anyList(), any(), any())).thenReturn(List.of(
                row(1, NETWORK, "2026-11-12T19:00:00", 60, "COMPLETED", 50, "2026-11-12T20:00:00"),
                row(2, NETWORK, "2026-11-12T20:30:00", 60, "COMPLETED", null, "2026-11-12T21:30:00"),
                row(3, NETWORK, "2026-11-05T19:00:00", 60, "COMPLETED", 40, "2026-11-05T20:00:00")));

        SlotHistoryResponse h = service.history(USER, List.of(thursdayEvening(120))).get(0);

        assertThat(h.getWeeks()).extracting(SlotHistoryResponse.Week::getDate)
                .containsExactly(LocalDate.parse("2026-11-05"));
    }

    @Test
    void 자리_크기는_반올림한_평균이_아니라_정확한_평균으로_올린다() {
        // 120, 120, 120, 121 → 평균 120.25분 → 150분(반올림 평균 120으로 올리면 120분이 된다)
        when(executionRecordMapper.findSlotHistoryRows(eq(USER), anyList(), any(), any())).thenReturn(List.of(
                row(1, NETWORK, "2026-10-22T19:00:00", 180, 120, "2026-10-22T22:00:00"),
                row(2, NETWORK, "2026-10-29T19:00:00", 180, 120, "2026-10-29T22:00:00"),
                row(3, NETWORK, "2026-11-05T19:00:00", 180, 120, "2026-11-05T22:00:00"),
                row(4, NETWORK, "2026-11-12T19:00:00", 180, 121, "2026-11-12T22:00:00")));

        SlotHistoryResponse h = service.history(USER, List.of(thursdayEvening(180))).get(0);

        assertThat(h.getAverageActualMinutes()).isEqualTo(120);
        assertThat(h.getSizeMinutes()).isEqualTo(150);
        assertThat(h.getSuggestedMinutes()).isEqualTo(150);
    }

    @Test
    void 실제가_0분이면_자리_크기도_제안도_없다() {
        when(executionRecordMapper.findSlotHistoryRows(eq(USER), anyList(), any(), any())).thenReturn(List.of(
                row(1, NETWORK, "2026-11-12T19:00:00", 180, "PARTIAL", 0, "2026-11-12T22:00:00")));

        SlotHistoryResponse h = service.history(USER, List.of(thursdayEvening(180))).get(0);

        assertThat(h.getSizeMinutes()).isNull();
        assertThat(h.getSuggestedMinutes()).isNull();
    }

    @Test
    void 기록이_없으면_사실을_지어_채우지_않는다() {
        when(executionRecordMapper.findSlotHistoryRows(eq(USER), anyList(), any(), any())).thenReturn(List.of());

        SlotHistoryResponse h = service.history(USER, List.of(thursdayEvening(180))).get(0);

        assertThat(h.getWeeks()).isEmpty();
        assertThat(h.getAverageActualMinutes()).isNull();
        assertThat(h.getSuggestedMinutes()).isNull();
        assertThat(h.getKey()).isEqualTo("1");
    }

    @Test
    void 이미_평균_안쪽으로_잡았으면_줄이자고_하지_않는다() {
        when(executionRecordMapper.findSlotHistoryRows(eq(USER), anyList(), any(), any())).thenReturn(List.of(
                row(1, NETWORK, "2026-11-12T19:00:00", 180, 100, "2026-11-12T22:00:00")));

        assertThat(service.history(USER, List.of(thursdayEvening(90))).get(0).getSuggestedMinutes()).isNull();
    }

    @Test
    void 과목이_없는_자리는_조회하지_않고_빈_기록을_돌려준다() {
        SlotHistoryRequest.Slot noCourse = SlotHistoryRequest.Slot.builder().key("x")
                .startAt(LocalDateTime.parse("2026-11-19T19:00:00")).plannedMinutes(60).build();

        List<SlotHistoryResponse> out = service.history(USER, List.of(noCourse));

        assertThat(out).singleElement().satisfies(h -> assertThat(h.getWeeks()).isEmpty());
        verify(executionRecordMapper, never()).findSlotHistoryRows(any(), anyList(), any(), any());
    }

    @Test
    void 시간대_경계() {
        assertThat(SlotHistoryService.bandOf(LocalDateTime.parse("2026-11-19T05:59:00"))).isEqualTo("NIGHT");
        assertThat(SlotHistoryService.bandOf(LocalDateTime.parse("2026-11-19T06:00:00"))).isEqualTo("MORNING");
        assertThat(SlotHistoryService.bandOf(LocalDateTime.parse("2026-11-19T12:00:00"))).isEqualTo("AFTERNOON");
        assertThat(SlotHistoryService.bandOf(LocalDateTime.parse("2026-11-19T18:00:00"))).isEqualTo("EVENING");
    }
}
