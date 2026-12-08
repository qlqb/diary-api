package com.jungwoo.project.memo.scheduling.service;

import com.jungwoo.project.memo.ai.dto.UnavailableWindowSpec;
import com.jungwoo.project.memo.execution.ExecutionItemMapper;
import com.jungwoo.project.memo.execution.domain.ExecutionItem;
import com.jungwoo.project.memo.commitment.CommitmentService;
import com.jungwoo.project.memo.commitment.domain.Commitment;
import com.jungwoo.project.memo.routine.RoutineOccurrenceService;
import com.jungwoo.project.memo.routine.domain.RoutineOccurrence;
import com.jungwoo.project.memo.scheduling.domain.AvailabilityConfidence;
import com.jungwoo.project.memo.scheduling.domain.AvailabilitySource;
import com.jungwoo.project.memo.scheduling.domain.AvailabilityWindow;
import com.jungwoo.project.memo.scheduling.domain.BusySource;
import com.jungwoo.project.memo.scheduling.domain.BusyWindow;
import com.jungwoo.project.memo.scheduling.dto.AvailabilityOverrideRequest;
import com.jungwoo.project.memo.scheduling.scenario.Scenario;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * 이번 계획에 실제로 쓸 수 있는 후보 시간을 추정한다. 단순히 "캘린더가 비어 있다"가 아니라
 * 출처와 신뢰도, 이유를 함께 만든다.
 *
 * 판단 순서:
 * 1. 기존 TIME_FIXED 실행 조각, 그리고 반복 일정(수업·알바)의 발생분과 겹치는 시간은 항상
 *    제외한다(강한 조건, 사용자 재허용 불가).
 * 2. 현재 대화에서 사용자가 명시한 사용 불가 시간을 제외한다(AI_INFERRED 강한 조건).
 * 3. 사용자가 미리보기에서 직접 고친 예외를 반영한다 — 막거나(available=false) 다시
 *    열거나(available=true, 단 1번 TIME_FIXED는 재허용 대상이 아니다).
 * 4. 남는 근거가 없으면 하루 기본 창에서 1~3번을 뺀 나머지를 LOW 신뢰도로 채운다.
 * 5. 현재 시각 이전과 계획 범위 밖은 항상 제외한다.
 *
 * <p><b>세 가지를 구분한다.</b> 이름이 섞이면 "추천하고 싶은 시간"이 조용히 "쓸 수 있는
 * 시간"의 정의가 된다 — 실제로 그렇게 돼서 저녁에 일하는 사용자의 평일이 통째로 사라졌다.
 * <ul>
 *   <li>{@code hardBusy}: 절대 배치하지 않는 시간. 수업·약속·기존 TIME_FIXED 조각.</li>
 *   <li>{@code baseCandidateWindow}: 후보를 만들 수 있는 하루 상한 창. <b>필터로만</b>
 *       쓴다. 하루 중 이 창 밖(새벽)은 후보로 만들지 않는다는 뜻일 뿐, 창 안이 곧 좋은
 *       시간이라는 뜻이 아니다. 요일별 차이는 이 상수가 아니라 hardBusy가 만든다.</li>
 *   <li>{@code preferredWindow}: 배치 점수용 선호 시간. <b>필터로 쓰면 안 된다.</b>
 *       지금은 근거 출처가 없어 구현하지 않는다 — 근거 없는 추측을 점수로 올리면 이번
 *       버그가 한 층 위에서 되풀이된다. 첫 근거 출처는 실행 이력을 예정하고 있다.</li>
 * </ul>
 *
 * ContextItem(장기 확정 컨텍스트)과 실행 패턴 집계는 아직 이 코드베이스에 없다 — 출처
 * enum(USER_CONFIRMED_CONTEXT/EXECUTION_PATTERN) 계약만 남기고 이번 구현에서는 만들지 않는다.
 */
@Service
@RequiredArgsConstructor
public class AvailabilityEstimateService {

    /** 하루의 끝(자정)을 적는 값. LocalTime은 24:00을 담지 못해 문자열로 받는다. */
    static final String END_OF_DAY = "24:00";

    private final ExecutionItemMapper executionItemMapper;
    private final RoutineOccurrenceService routineOccurrenceService;
    private final CommitmentService commitmentService;
    private final Clock clock;

    @Value("${scheduling.availability.default-time-zone:Asia/Seoul}")
    private String defaultTimeZoneId = "Asia/Seoul";

    /**
     * 후보를 만들 수 있는 하루 상한 창(HH:mm). 요일로 나누지 않는다 — 평일과 주말의 차이는 수업과
     * 근무가 hardBusy로 만들어 내는 것이지, 이 값이 미리 정할 것이 아니다.
     * 끝은 "24:00"(자정)까지 쓸 수 있다. 자정을 넘기는 창은 만들지 않는다 — 다음 날 새벽은 그날의 창이 아니다.
     */
    @Value("${scheduling.availability.day-start:09:00}")
    private String dayStart = "09:00";

    @Value("${scheduling.availability.day-end:" + END_OF_DAY + "}")
    private String dayEnd = END_OF_DAY;

    public AvailabilityEstimateResult estimate(
            Long userId, LocalDate horizonStart, LocalDate horizonEnd,
            List<UnavailableWindowSpec> aiUnavailable, List<AvailabilityOverrideRequest> userOverrides
    ) {
        return estimate(userId, horizonStart, horizonEnd, aiUnavailable, userOverrides, Scenario.ORIGINAL);
    }

    /**
     * 가정 상태가 원본이면 원본 계산을, 아니면 가정 상태 계산을 부른다. 부르는 쪽이 둘을 직접 고르지 않게 한다.
     */
    public static AvailabilityEstimateResult estimateFor(AvailabilityEstimateService service, Long userId,
                                                         LocalDate horizonStart, LocalDate horizonEnd,
                                                         List<UnavailableWindowSpec> aiUnavailable,
                                                         List<AvailabilityOverrideRequest> userOverrides, Scenario scenario) {
        boolean original = scenario == null || (scenario.isOriginal()
                && (scenario.study() == null || scenario.study().isEmpty()));
        return original ? service.estimate(userId, horizonStart, horizonEnd, aiUnavailable, userOverrides)
                : service.estimate(userId, horizonStart, horizonEnd, aiUnavailable, userOverrides, scenario);
    }

    /**
     * 가정 상태(아직 적용하지 않은 변경을 겹친 상태)로 계산한다. 원본은 바뀌지 않는다. 사실을 읽는 곳은 이 메서드 하나라서
     * 원본 계산과 가정 상태 계산이 같은 차감 규칙을 쓴다.
     */
    public AvailabilityEstimateResult estimate(
            Long userId, LocalDate horizonStart, LocalDate horizonEnd,
            List<UnavailableWindowSpec> aiUnavailable, List<AvailabilityOverrideRequest> userOverrides,
            Scenario scenario
    ) {
        Scenario sc = scenario == null ? Scenario.ORIGINAL : scenario;
        ZoneId zone = ZoneId.of(defaultTimeZoneId);
        LocalDateTime now = ZonedDateTime.now(clock).withZoneSameInstant(zone).toLocalDateTime();
        LocalDateTime lowerBound = now.isAfter(horizonStart.atStartOfDay()) ? now : horizonStart.atStartOfDay();
        LocalDateTime upperBound = horizonEnd.plusDays(1).atStartOfDay();
        Scenario.StudyWindows study = sc.study() == null || sc.study().isEmpty() ? null : sc.study();
        if (study != null) {
            // 말한 범위가 자정을 넘으면("새벽 1시까지") 그 끝까지 본다. 계획 날짜 범위는 그대로다.
            for (Scenario.TimeRange w : study.windows()) {
                if (w.end().isAfter(upperBound)) {
                    upperBound = w.end();
                }
            }
        }

        // 말한 범위가 자정을 넘으면 그 끝 날짜까지의 실제 일정도 읽는다(다음 날 00:30 약속을 놓치지 않게).
        LocalDate busyEnd = upperBound.isAfter(horizonEnd.plusDays(1).atStartOfDay())
                ? upperBound.toLocalDate() : horizonEnd;
        List<ExecutionItem> existingFixed = sc.execution().apply(
                executionItemMapper.findTimeFixedByUserIdAndDateRange(userId, horizonStart, busyEnd),
                item -> isTimeFixedIn(item, horizonStart, busyEnd));
        List<Interval> hardBusy = new ArrayList<>();
        List<BusyWindow> busyWindows = new ArrayList<>();
        for (ExecutionItem item : existingFixed) {
            hardBusy.add(new Interval(item.getScheduledStartAt(), item.getScheduledEndAt()));
            busyWindows.add(new BusyWindow(item.getScheduledStartAt(), item.getScheduledEndAt(),
                    item.getTitle(), BusySource.EXECUTION_ITEM, item.getExecutionItemId()));
        }

        /*
         * 반복 일정 발생분은 기존 TIME_FIXED 조각과 완전히 같은 취급이다 — hardBusy이지
         * softBlocked가 아니다. softBlocked는 AI가 대화에서 추론한 것과 사용자가 미리보기에서
         * 고친 예외를 담고 available=true로 다시 열리는데, 수업 시간은 재허용 대상이 아니다.
         *
         * 화면(GET /api/routines/occurrences)과 여기가 같은 expand를 부른다. 그래서 "화면에는
         * 보이는데 배치는 그 시간에 학습을 넣는" 상태가 구조적으로 불가능하다.
         */
        for (RoutineOccurrence occurrence :
                routineOccurrenceService.expand(userId, horizonStart, busyEnd, sc.routines())) {
            hardBusy.add(new Interval(occurrence.startAt(), occurrence.endAt()));
            busyWindows.add(new BusyWindow(occurrence.startAt(), occurrence.endAt(),
                    occurrence.title(), BusySource.ROUTINE_OCCURRENCE, occurrence.routineId(), occurrence.sourceDate()));
        }

        /*
         * 일회성 약속도 같은 자리에 들어온다 — 반복이냐 한 번이냐만 다르고 "그 시간은 못
         * 쓴다"는 의미는 같다. 새 제약을 만들지 않고 이미 있는 hardBusy 입력이 하나 느는
         * 것뿐이다. 루틴과 약속이 겹쳐도 시간을 두 번 빼지 않는다 — 아래 subtract가
         * 구간 단위로 깎으므로 겹친 부분은 한 번만 사라진다.
         */
        for (Commitment commitment : sc.commitments().apply(
                commitmentService.findOverlapping(userId, horizonStart, busyEnd), horizonStart, busyEnd)) {
            hardBusy.add(new Interval(commitment.getStartAt(), commitment.getEndAt()));
            busyWindows.add(new BusyWindow(
                    commitment.getStartAt(), commitment.getEndAt(), commitment.getTitle(),
                    BusySource.COMMITMENT, commitment.getCommitmentId()));
        }

        List<Interval> softBlocked = new ArrayList<>();
        if (aiUnavailable != null) {
            for (UnavailableWindowSpec spec : aiUnavailable) {
                for (LocalDate date : expandDates(spec, horizonStart, horizonEnd)) {
                    softBlocked.add(new Interval(LocalDateTime.of(date, spec.startTime()), LocalDateTime.of(date, spec.endTime())));
                }
            }
        }

        List<Interval> reopenIntervals = new ArrayList<>();
        if (userOverrides != null) {
            for (AvailabilityOverrideRequest override : userOverrides) {
                if (override.getStartAt() == null || override.getEndAt() == null) {
                    continue;
                }
                Interval interval = new Interval(override.getStartAt(), override.getEndAt());
                if (override.isAvailable()) {
                    reopenIntervals.add(interval);
                } else {
                    softBlocked.add(interval);
                }
            }
        }

        // available=true 재허용은 AI/사용자 unavailable에만 적용한다 — 실제 고정 일정(1번)은
        // 사용자가 "이 시간은 돼요"라고 말해도 다시 열리지 않는다.
        List<Interval> softBlockedAfterReopen = subtractAll(softBlocked, reopenIntervals);

        List<AvailabilityWindow> rawWindows = study == null ? baseCandidateWindows(horizonStart, horizonEnd)
                : studyCandidateWindows(horizonStart, horizonEnd, study);

        List<Interval> allExclusions = new ArrayList<>(hardBusy);
        allExclusions.addAll(softBlockedAfterReopen);
        if (study != null) {
            // 식사처럼 사용자가 뺀 구간은 이번 계획에서 배치하지 않는다(일정으로 저장된 것은 아니라 busy 목록에는 넣지 않는다).
            study.exclusions().forEach(x -> allExclusions.add(new Interval(x.start(), x.end())));
        }

        List<AvailabilityWindow> resultWindows = new ArrayList<>();
        for (AvailabilityWindow raw : rawWindows) {
            for (Interval remaining : subtract(new Interval(raw.startAt(), raw.endAt()), allExclusions)) {
                Interval clipped = clip(remaining, lowerBound, upperBound);
                if (clipped != null) {
                    resultWindows.add(new AvailabilityWindow(
                            clipped.start(), clipped.end(), raw.source(), raw.confidence(), raw.reason()));
                }
            }
        }
        for (Interval reopen : reopenIntervals) {
            for (Interval piece : subtract(reopen, hardBusy)) {
                Interval clipped = clip(piece, lowerBound, upperBound);
                if (clipped != null) {
                    resultWindows.add(new AvailabilityWindow(clipped.start(), clipped.end(),
                            AvailabilitySource.USER_OVERRIDE, AvailabilityConfidence.HIGH,
                            "사용자가 다시 가능하다고 표시한 시간"));
                }
            }
        }

        resultWindows.sort((a, b) -> a.startAt().compareTo(b.startAt()));
        return new AvailabilityEstimateResult(resultWindows, busyWindows);
    }

    /** {@code findTimeFixedByUserIdAndDateRange}와 같은 조건. 가정 상태로 바뀐 항목이 그 조회에 들어오는지 같은 기준으로 본다. */
    static boolean isTimeFixedIn(ExecutionItem item, LocalDate from, LocalDate to) {
        return item.getPlacementType() == com.jungwoo.project.memo.execution.domain.PlacementType.TIME_FIXED
                && item.getStatus() != com.jungwoo.project.memo.execution.domain.ExecutionStatus.CANCELLED
                && item.getScheduledDate() != null
                && !item.getScheduledDate().isBefore(from) && !item.getScheduledDate().isAfter(to)
                && item.getScheduledStartAt() != null && item.getScheduledEndAt() != null;
    }

    private List<LocalDate> expandDates(UnavailableWindowSpec spec, LocalDate horizonStart, LocalDate horizonEnd) {
        List<LocalDate> dates = new ArrayList<>();
        if (spec.date() != null) {
            if (!spec.date().isBefore(horizonStart) && !spec.date().isAfter(horizonEnd)) {
                dates.add(spec.date());
            }
            return dates;
        }
        if (spec.dayOfWeek() != null) {
            for (LocalDate d = horizonStart; !d.isAfter(horizonEnd); d = d.plusDays(1)) {
                if (d.getDayOfWeek() == spec.dayOfWeek()) {
                    dates.add(d);
                }
            }
        }
        return dates;
    }

    /**
     * 날짜마다 기본 창 한 개씩. 여기서 hardBusy를 빼지 않는다 — 차감은 부르는 쪽의
     * subtract 한 곳에서만 일어난다. 이 메서드는 "무엇을 후보로 만들 수 있는가"의 상한만 준다.
     */
    private List<AvailabilityWindow> baseCandidateWindows(LocalDate horizonStart, LocalDate horizonEnd) {
        LocalTime start = LocalTime.parse(dayStart);
        boolean untilMidnight = END_OF_DAY.equals(dayEnd);
        LocalTime end = untilMidnight ? null : LocalTime.parse(dayEnd);
        if (!untilMidnight && !start.isBefore(end)) {
            throw new IllegalStateException("scheduling.availability.day-start(" + dayStart
                    + ")는 day-end(" + dayEnd + ")보다 앞이어야 합니다");
        }
        List<AvailabilityWindow> windows = new ArrayList<>();
        for (LocalDate d = horizonStart; !d.isAfter(horizonEnd); d = d.plusDays(1)) {
            windows.add(new AvailabilityWindow(
                    LocalDateTime.of(d, start),
                    untilMidnight ? d.plusDays(1).atStartOfDay() : LocalDateTime.of(d, end),
                    AvailabilitySource.DEFAULT_INFERENCE, AvailabilityConfidence.LOW,
                    "구체적인 근거가 없어 하루 기본 시간대에서 확정 일정을 뺀 시간이에요"));
        }
        return windows;
    }

    /**
     * 말한 공부 범위로 후보 창을 만든다. 범위가 있는 날은 기본 창을 쓰지 않는다(기본 창 밖의 명시 요청을 조용히 자르지 않는다).
     * 범위가 없는 날은 기본 창 그대로다.
     */
    private List<AvailabilityWindow> studyCandidateWindows(LocalDate horizonStart, LocalDate horizonEnd,
                                                           Scenario.StudyWindows study) {
        List<AvailabilityWindow> windows = new ArrayList<>();
        java.util.Set<LocalDate> covered = new java.util.HashSet<>();
        for (Scenario.TimeRange w : study.windows()) {
            covered.add(w.start().toLocalDate());
            // "오늘 밤 11시부터 새벽 1시까지": 계획 기간이 자정 뒤 날짜에서 끝나면 그날은 넘어간 범위를 담으려고 붙은 날이다 — 그날의 기본
            // 창(09:00~)을 더하지 않는다. 기간이 더 이어지면 그 날은 말하지 않은 날이라 기본 창 그대로다.
            LocalDate spill = w.end().toLocalDate();
            if (spill.isAfter(w.start().toLocalDate()) && w.end().isAfter(spill.atStartOfDay()) && spill.equals(horizonEnd)) {
                covered.add(spill);
            }
            windows.add(new AvailabilityWindow(w.start(), w.end(), AvailabilitySource.CURRENT_CONVERSATION,
                    AvailabilityConfidence.HIGH, "사용자가 말한 공부 시간"));
        }
        for (AvailabilityWindow base : baseCandidateWindows(horizonStart, horizonEnd)) {
            if (!covered.contains(base.startAt().toLocalDate())) {
                windows.add(base);
            }
        }
        return windows;
    }

    // ===== 구간 연산 =====

    private record Interval(LocalDateTime start, LocalDateTime end) {
        boolean overlaps(Interval other) {
            return start.isBefore(other.end) && other.start.isBefore(end);
        }
    }

    private static Interval clip(Interval interval, LocalDateTime lower, LocalDateTime upper) {
        if (interval == null) {
            return null;
        }
        LocalDateTime start = interval.start().isBefore(lower) ? lower : interval.start();
        LocalDateTime end = interval.end().isAfter(upper) ? upper : interval.end();
        return start.isBefore(end) ? new Interval(start, end) : null;
    }

    /** base 하나에서 cuts 전체를 뺀 나머지 구간들. */
    private static List<Interval> subtract(Interval base, List<Interval> cuts) {
        List<Interval> remaining = new ArrayList<>();
        remaining.add(base);
        for (Interval cut : cuts) {
            List<Interval> next = new ArrayList<>();
            for (Interval r : remaining) {
                next.addAll(subtractOne(r, cut));
            }
            remaining = next;
        }
        return remaining;
    }

    /** base 목록 전체에서 cuts 전체를 뺀 나머지. */
    private static List<Interval> subtractAll(List<Interval> bases, List<Interval> cuts) {
        List<Interval> result = new ArrayList<>();
        for (Interval base : bases) {
            result.addAll(subtract(base, cuts));
        }
        return result;
    }

    private static List<Interval> subtractOne(Interval base, Interval cut) {
        if (!base.overlaps(cut)) {
            return List.of(base);
        }
        List<Interval> pieces = new ArrayList<>();
        if (cut.start().isAfter(base.start())) {
            pieces.add(new Interval(base.start(), cut.start()));
        }
        if (cut.end().isBefore(base.end())) {
            pieces.add(new Interval(cut.end(), base.end()));
        }
        return pieces;
    }
}
