package com.jungwoo.project.memo.execution;

import com.jungwoo.project.memo.execution.dto.SlotHistoryRequest;
import com.jungwoo.project.memo.execution.dto.SlotHistoryResponse;
import com.jungwoo.project.memo.execution.dto.SlotHistoryRow;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.HashSet;
import java.util.TreeMap;

/**
 * 자리 기록 — "이 과목을 이 자리(요일·시간대)에 놓았을 때 지난 4주 실제로 얼마나 했나".
 *
 * <p>분량 3층(사실 → 제안 → 관점)의 근거다(handoff plan-experience-plan-2026-11-20 §1 4단계). 사람은 소요 시간을
 * 체계적으로 적게 잡는다. 그걸 미리 숫자로 알려주는 것이 계획의 기능이라는 설계 원칙에서 왔다.
 *
 * <p>비교 단위(같은 요일·같은 시간대·같은 과목, 지난 4주), 과소추정 기준(실제 &lt; 잡은 시간의 80%),
 * 자리 크기(정확한 평균을 30분 단위로 올림)는 모두 첫 구현 기준이다. 실제로 써 보며 고친다(같은 문서 §3).
 * 기록이 없을 때(첫 주)는 빈 사실을 지어 채우지 않는다 — 무엇을 보여줄지는 미해결이다(§4).
 */
@Service
@RequiredArgsConstructor
public class SlotHistoryService {

    static final int LOOKBACK_DAYS = 28;
    /** 실제가 잡은 시간의 이 비율 미만이면 "적게 잡았던 날"로 센다. */
    static final double UNDERESTIMATE_RATIO = 0.8;
    static final int SUGGEST_STEP_MINUTES = 30;

    private final ExecutionRecordMapper executionRecordMapper;
    private final Clock clock;

    @Value("${scheduling.availability.default-time-zone:Asia/Seoul}")
    private String defaultTimeZoneId = "Asia/Seoul";

    @Transactional(readOnly = true)
    public List<SlotHistoryResponse> history(Long userId, List<SlotHistoryRequest.Slot> slots) {
        if (slots == null || slots.isEmpty()) {
            return List.of();
        }
        LocalDate today = ZonedDateTime.now(clock).withZoneSameInstant(ZoneId.of(defaultTimeZoneId)).toLocalDate();
        LocalDate from = today.minusDays(LOOKBACK_DAYS);
        LocalDate to = today.minusDays(1);

        List<Long> courseIds = slots.stream().map(SlotHistoryRequest.Slot::getCourseId)
                .filter(Objects::nonNull).distinct().toList();
        List<SlotHistoryRow> rows = courseIds.isEmpty() ? List.of()
                : latestPerItem(executionRecordMapper.findSlotHistoryRows(
                        userId, courseIds, from.atStartOfDay(), today.atStartOfDay()));

        List<SlotHistoryResponse> out = new ArrayList<>(slots.size());
        for (SlotHistoryRequest.Slot slot : slots) {
            out.add(forSlot(slot, rows, from, to));
        }
        return out;
    }

    static SlotHistoryResponse forSlot(SlotHistoryRequest.Slot slot, List<SlotHistoryRow> rows, LocalDate from, LocalDate to) {
        DayOfWeek day = slot.getStartAt().getDayOfWeek();
        String band = bandOf(slot.getStartAt());
        SlotHistoryResponse.SlotHistoryResponseBuilder base = SlotHistoryResponse.builder()
                .key(slot.getKey()).courseId(slot.getCourseId()).dayOfWeek(day).band(band).from(from).to(to)
                .weeks(List.of()).underestimateCount(0);
        if (slot.getCourseId() == null) {
            return base.build();
        }
        /*
         * 같은 날 같은 자리에 같은 과목 조각이 둘 이상이면 하루로 합친다 — 비교 단위는 "그날 그 자리"다.
         * 그날 조각 중 하나라도 쓸 수 있는 기록(실제 시간 있는 COMPLETED/PARTIAL)이 아니면 그날은 비교에서 뺀다.
         * 일부만 더하면 계획과 실제 양쪽이 줄어든 채 "그날의 합계"처럼 읽힌다. 모르는 시간을 0분으로 치지도 않는다.
         */
        Map<LocalDate, int[]> byDate = new TreeMap<>();
        Set<LocalDate> incomplete = new HashSet<>();
        for (SlotHistoryRow row : rows) {
            if (!slot.getCourseId().equals(row.getCourseId())) continue;
            if (row.getScheduledStartAt().getDayOfWeek() != day || !band.equals(bandOf(row.getScheduledStartAt()))) continue;
            LocalDate date = row.getScheduledStartAt().toLocalDate();
            if (!usable(row)) {
                incomplete.add(date);
                continue;
            }
            int[] acc = byDate.computeIfAbsent(date, d -> new int[2]);
            acc[0] += plannedMinutesOf(row);
            acc[1] += row.getActualMinutes();
        }
        incomplete.forEach(byDate::remove);
        if (byDate.isEmpty()) {
            return base.build();
        }
        List<SlotHistoryResponse.Week> weeks = new ArrayList<>();
        int sum = 0;
        int under = 0;
        for (Map.Entry<LocalDate, int[]> e : byDate.entrySet()) {
            int planned = e.getValue()[0];
            int actual = e.getValue()[1];
            weeks.add(SlotHistoryResponse.Week.builder().date(e.getKey()).plannedMinutes(planned).actualMinutes(actual).build());
            sum += actual;
            if (planned > 0 && actual < planned * UNDERESTIMATE_RATIO) under++;
        }
        int average = Math.round((float) sum / weeks.size());
        // 자리 크기는 반올림한 평균이 아니라 정확한 평균으로 올린다(120.25분 → 150분이지 120분이 아니다).
        Integer size = sum > 0
                ? (int) Math.ceil((double) sum / weeks.size() / SUGGEST_STEP_MINUTES) * SUGGEST_STEP_MINUTES
                : null;
        Integer suggested = size != null && slot.getPlannedMinutes() != null && slot.getPlannedMinutes() > size ? size : null;
        return base.weeks(weeks).averageActualMinutes(average).underestimateCount(under)
                .sizeMinutes(size).suggestedMinutes(suggested).build();
    }

    /** 자리 크기의 근거가 되는 기록인가 — 실제 시간이 있는 COMPLETED/PARTIAL. */
    static boolean usable(SlotHistoryRow row) {
        return row.getActualMinutes() != null
                && ("COMPLETED".equals(row.getOutcome()) || "PARTIAL".equals(row.getOutcome()));
    }

    /** 시작 시각의 시간대. 경계는 첫 구현 기준(실측 대상). */
    static String bandOf(LocalDateTime startAt) {
        int h = startAt.getHour();
        if (h < 6) return "NIGHT";
        if (h < 12) return "MORNING";
        if (h < 18) return "AFTERNOON";
        return "EVENING";
    }

    /** 잡은 시간 = 예상 분. 없으면 예정 구간 길이. */
    static int plannedMinutesOf(SlotHistoryRow row) {
        if (row.getExpectedMinutes() != null && row.getExpectedMinutes() > 0) return row.getExpectedMinutes();
        if (row.getScheduledEndAt() != null) {
            return (int) Math.max(0, Duration.between(row.getScheduledStartAt(), row.getScheduledEndAt()).toMinutes());
        }
        return 0;
    }

    /**
     * 한 조각의 기록이 여럿이면 가장 최근 것만 쓴다(회고에서 고쳐 쓴 기록이 진실이다). 쓸 수 있는 기록인지는 고른 뒤에 본다.
     * 같은 시각이면 기록 id가 큰 쪽(나중에 들어간 쪽)을 고른다 — 순서가 매번 같아야 숫자가 흔들리지 않는다.
     */
    static List<SlotHistoryRow> latestPerItem(List<SlotHistoryRow> rows) {
        Comparator<SlotHistoryRow> newer = Comparator
                .comparing(SlotHistoryRow::getRecordedAt, Comparator.nullsFirst(Comparator.naturalOrder()))
                .thenComparing(SlotHistoryRow::getExecutionRecordId, Comparator.nullsFirst(Comparator.naturalOrder()));
        Map<Long, SlotHistoryRow> latest = new LinkedHashMap<>();
        for (SlotHistoryRow row : rows) {
            latest.merge(row.getExecutionItemId(), row, (a, b) -> newer.compare(a, b) >= 0 ? a : b);
        }
        return new ArrayList<>(latest.values());
    }
}
