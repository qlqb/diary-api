package com.jungwoo.project.memo.ai.consult;

import com.jungwoo.project.memo.assignment.CourseAssignmentService;
import com.jungwoo.project.memo.assignment.dto.AssignmentResponse;
import com.jungwoo.project.memo.commitment.CommitmentService;
import com.jungwoo.project.memo.commitment.domain.Commitment;
import com.jungwoo.project.memo.routine.RoutineOccurrenceService;
import com.jungwoo.project.memo.routine.domain.RoutineOccurrence;
import com.jungwoo.project.memo.scheduling.domain.AvailabilityWindow;
import com.jungwoo.project.memo.scheduling.service.AvailabilityEstimateService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * 계획 상담 첫머리 질문 — 데이터에서 결정적으로 고른다(AI를 부르지 않는다).
 *
 * <p>순서와 개수(겹침 → 마감 → 쓸 시간, 최대 3개, 다음 7일)는 첫 구현 기준이다. 어떤 질문이 실제로 계획을 바꾸는지,
 * 매번 나오면 귀찮아지는지는 써 보며 고친다(handoff plan-experience-plan-2026-11-20 §3).
 *
 * <p>어느 출처를 못 읽어도 다른 질문은 낸다 — 첫머리 질문이 없다고 상담이 막히면 안 된다. 비어 있는 시간은 초안 생성과
 * 같은 계산(AvailabilityEstimateService)을 쓴다. 화면의 막대·초안의 가용 시간과 숫자가 어긋나지 않게 하기 위해서다.
 *
 * <p>문장에서 제목 뒤에 조사를 바로 붙이지 않는다(받침에 따라 이/가가 갈린다). 제목은 「」로 감싸고 조사는 시각·명사 뒤에 둔다.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class OpeningQuestionService {

    static final int HORIZON_DAYS = 7;
    /** 이보다 적게 비어 있으면 "쓸 시간" 질문을 내지 않는다. */
    static final int MIN_FREE_MINUTES_FOR_STUDY_QUESTION = 60;

    private static final DateTimeFormatter HM = DateTimeFormatter.ofPattern("HH:mm");

    private final RoutineOccurrenceService routineOccurrenceService;
    private final CommitmentService commitmentService;
    private final CourseAssignmentService courseAssignmentService;
    private final AvailabilityEstimateService availabilityEstimateService;
    private final Clock clock;

    @Value("${scheduling.availability.default-time-zone:Asia/Seoul}")
    private String defaultTimeZoneId = "Asia/Seoul";

    /*
     * 바깥 트랜잭션을 두지 않는다. 세 출처는 각자 자기 트랜잭션으로 읽는다 — 하나로 묶으면 한 출처의 예외가 그 트랜잭션을
     * "되돌리기 전용"으로 만들어, 그 예외를 잡아도 끝에서 응답 전체가 실패한다(출처별로 격리한다는 뜻이 깨진다).
     */
    public List<OpeningQuestion> questions(Long userId) {
        LocalDateTime now = ZonedDateTime.now(clock).withZoneSameInstant(ZoneId.of(defaultTimeZoneId)).toLocalDateTime();
        LocalDate today = now.toLocalDate();
        LocalDate last = today.plusDays(HORIZON_DAYS - 1);
        List<OpeningQuestion> out = new ArrayList<>(3);
        safely("겹침", () -> overlapQuestion(userId, now, today, last)).ifPresent(out::add);
        safely("마감", () -> deadlineQuestion(userId, now, today, last)).ifPresent(out::add);
        safely("쓸 시간", () -> studyTimeQuestion(userId, today, last)).ifPresent(out::add);
        return out;
    }

    private Optional<OpeningQuestion> safely(String what, Supplier<Optional<OpeningQuestion>> supplier) {
        try {
            return supplier.get();
        } catch (RuntimeException e) {
            log.warn("상담 첫머리 질문({})을 만들지 못했다 — 이 질문만 빼고 계속한다: {}", what, e.toString());
            return Optional.empty();
        }
    }

    /**
     * 약속과 반복 일정이 겹치는 구간 중 아직 끝나지 않은 가장 이른 것. 겹친 구간 자체로 판단한다 — 약속이 아직
     * 진행 중이어도 반복 일정과 겹친 부분이 이미 지났으면 물을 것이 없다.
     */
    Optional<OpeningQuestion> overlapQuestion(Long userId, LocalDateTime now, LocalDate today, LocalDate last) {
        record Pair(Commitment commitment, RoutineOccurrence occurrence, LocalDateTime from, LocalDateTime to) {
        }
        List<RoutineOccurrence> occurrences = routineOccurrenceService.expand(userId, today, last);
        List<Commitment> commitments = commitmentService.findOverlapping(userId, today, last);
        List<Pair> pairs = new ArrayList<>();
        for (Commitment c : commitments) {
            if (c.getStartAt() == null || c.getEndAt() == null) continue;
            for (RoutineOccurrence o : occurrences) {
                LocalDateTime from = c.getStartAt().isAfter(o.startAt()) ? c.getStartAt() : o.startAt();
                LocalDateTime to = c.getEndAt().isBefore(o.endAt()) ? c.getEndAt() : o.endAt();
                if (from.isBefore(to) && to.isAfter(now)) pairs.add(new Pair(c, o, from, to));
            }
        }
        return pairs.stream()
                .min(Comparator.comparing(Pair::from)
                        .thenComparing(p -> p.commitment().getCommitmentId(), Comparator.nullsLast(Comparator.naturalOrder()))
                        .thenComparing(p -> p.occurrence().routineId(), Comparator.nullsLast(Comparator.naturalOrder())))
                .map(p -> overlap(p.commitment(), p.occurrence()));
    }

    /*
     * 숫자 바로 뒤에 조사를 붙이지 않는다("10:02이"처럼 읽기에 따라 어색해진다). 제목은 「」로 감싸고 조사 없이 나열한다.
     */
    private static OpeningQuestion overlap(Commitment c, RoutineOccurrence o) {
        String day = dateLabel(c.getStartAt().toLocalDate());
        String question = day + " 약속 「" + c.getTitle() + "」 " + span(c.getStartAt(), c.getEndAt())
                + ", 반복 일정 「" + o.title() + "」 " + span(o.startAt(), o.endAt()) + " — 시간이 겹쳐요. 그날은 어떻게 하실 건가요?";
        String pair = day + " 「" + c.getTitle() + "」 약속과 「" + o.title() + "」 일정이 겹치는데, ";
        return new OpeningQuestion("overlap:" + c.getCommitmentId() + ":" + o.routineId(), "OVERLAP", question, List.of(
                new OpeningQuestion.Choice("약속 쪽으로 갈게요", pair + "그날은 약속 쪽으로 갈게요."),
                new OpeningQuestion.Choice("반복 일정 쪽으로 갈게요", pair + "그날은 반복 일정 쪽으로 갈게요. 약속은 옮길게요."),
                new OpeningQuestion.Choice("아직 몰라요", pair + "아직 어느 쪽으로 갈지 몰라요.")));
    }

    /**
     * 다음 7일 안에 마감인, 끝내지 않은 과제 중 가장 이른 것. 마감 시각이 있으면 시각까지 본다(오늘 9시 마감은 오늘 저녁에
     * 묻지 않는다). 날짜만 있으면 그날 끝(다음 날 0시)까지를 마감으로 본다.
     */
    Optional<OpeningQuestion> deadlineQuestion(Long userId, LocalDateTime now, LocalDate today, LocalDate last) {
        record Due(AssignmentResponse assignment, LocalDate date, LocalDateTime until) {
        }
        return courseAssignmentService.listOpen(userId).stream()
                .filter(a -> !a.isCompleted())
                .map(a -> {
                    LocalDate date = dueDateOf(a);
                    LocalDateTime until = a.getDueAt() != null ? a.getDueAt()
                            : date == null ? null : date.plusDays(1).atStartOfDay();
                    return new Due(a, date, until);
                })
                .filter(d -> d.date() != null && d.until().isAfter(now) && !d.date().isBefore(today) && !d.date().isAfter(last))
                .min(Comparator.comparing(Due::until)
                        .thenComparing(d -> d.assignment().getAssignmentId(), Comparator.nullsLast(Comparator.naturalOrder())))
                .map(d -> {
                    String title = d.assignment().getTitle();
                    String question = dateLabel(d.date()) + " 마감인 과제 「" + title + "」, 지금 어디까지 왔어요?";
                    String head = "「" + title + "」 과제는 ";
                    return new OpeningQuestion("deadline:" + d.assignment().getAssignmentId(), "DEADLINE", question, List.of(
                            new OpeningQuestion.Choice("거의 다 했어요", head + "거의 다 했어요."),
                            new OpeningQuestion.Choice("절반쯤", head + "절반쯤 했어요."),
                            new OpeningQuestion.Choice("아직 시작 전", head + "아직 시작 전이에요.")));
                });
    }

    private static LocalDate dueDateOf(AssignmentResponse a) {
        if (a.getDueAt() != null) return a.getDueAt().toLocalDate();
        return a.getDueDate();
    }

    /** 다음 7일 비어 있는 시간(초안과 같은 계산) 중 공부에 쓸 만큼. */
    Optional<OpeningQuestion> studyTimeQuestion(Long userId, LocalDate today, LocalDate last) {
        List<AvailabilityWindow> windows = availabilityEstimateService.estimate(userId, today, last, List.of(), List.of()).windows();
        long free = windows.stream().filter(Objects::nonNull).mapToLong(AvailabilityWindow::durationMinutes).sum();
        if (free < MIN_FREE_MINUTES_FOR_STUDY_QUESTION) {
            return Optional.empty();
        }
        long freeHours = free / 60;
        // 고를 양은 비어 있는 시간에 비례하게(약 15%, 30%) 시간 단위로. 비어 있는 것보다 많이 고르게 하지 않는다.
        long small = Math.max(1, Math.round(freeHours * 0.15));
        long large = Math.max(small + 1, Math.round(freeHours * 0.30));
        if (large > freeHours) large = Math.max(small, freeHours);
        List<OpeningQuestion.Choice> choices = new ArrayList<>();
        choices.add(new OpeningQuestion.Choice(small + "시간쯤", "이번 주는 공부에 " + small + "시간쯤 쓰고 싶어요."));
        if (large > small) {
            choices.add(new OpeningQuestion.Choice(large + "시간쯤", "이번 주는 공부에 " + large + "시간쯤 쓰고 싶어요."));
        }
        choices.add(new OpeningQuestion.Choice("직접 말할게요", null));
        String question = "오늘부터 " + dateLabel(last) + "까지 비어 있는 시간은 약 " + freeHours
                + "시간이에요. 그중 공부에 쓰고 싶은 만큼은요?";
        return Optional.of(new OpeningQuestion("study-time", "STUDY_TIME", question, choices));
    }

    /** 13:00~15:45. 끝이 다른 날이면 끝에 날짜를 붙인다(22:00~11/21(토) 02:00). */
    private static String span(LocalDateTime start, LocalDateTime end) {
        String tail = start.toLocalDate().equals(end.toLocalDate())
                ? end.format(HM) : dateLabel(end.toLocalDate()) + " " + end.format(HM);
        return start.format(HM) + "~" + tail;
    }

    private static final String[] DOW = {"월", "화", "수", "목", "금", "토", "일"};

    /** 11/19(목) */
    static String dateLabel(LocalDate date) {
        DayOfWeek d = date.getDayOfWeek();
        return date.getMonthValue() + "/" + date.getDayOfMonth() + "(" + DOW[d.getValue() - 1] + ")";
    }
}
