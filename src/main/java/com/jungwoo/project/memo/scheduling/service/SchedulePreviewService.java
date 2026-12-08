package com.jungwoo.project.memo.scheduling.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.jungwoo.project.memo.ai.AiProposalItemMapper;
import com.jungwoo.project.memo.ai.AiProposalMapper;
import com.jungwoo.project.memo.ai.domain.AiProposal;
import com.jungwoo.project.memo.ai.domain.AiProposalItem;
import com.jungwoo.project.memo.ai.domain.AiProposalItemStatus;
import com.jungwoo.project.memo.ai.dto.ProposalItemPayload;
import com.jungwoo.project.memo.ai.dto.UnavailableWindowSpec;
import com.jungwoo.project.memo.common.exception.ErrorCode;
import com.jungwoo.project.memo.common.exception.NotFoundException;
import com.jungwoo.project.memo.execution.domain.ExecutionPriority;
import com.jungwoo.project.memo.execution.domain.PlacementType;
import com.jungwoo.project.memo.plan.generation.PlanResultNormalizer;
import com.jungwoo.project.memo.relation.PlanRelation;
import com.jungwoo.project.memo.relation.RelationState;
import com.jungwoo.project.memo.relation.RelationText;
import com.jungwoo.project.memo.relation.ResolvedRelation;
import com.jungwoo.project.memo.relation.ScheduleRelationService;
import com.jungwoo.project.memo.scheduling.SchedulePreviewMapper;
import com.jungwoo.project.memo.scheduling.domain.AiProposalSchedulePreview;
import com.jungwoo.project.memo.scheduling.domain.AvailabilityConfidence;
import com.jungwoo.project.memo.scheduling.domain.AvailabilityWindow;
import com.jungwoo.project.memo.scheduling.domain.BusyWindow;
import com.jungwoo.project.memo.scheduling.domain.SchedulingContext;
import com.jungwoo.project.memo.scheduling.domain.SchedulingPlan;
import com.jungwoo.project.memo.scheduling.domain.SchedulingTask;
import com.jungwoo.project.memo.scheduling.domain.TimeSlotOption;
import com.jungwoo.project.memo.scheduling.dto.AvailabilityOverrideRequest;
import com.jungwoo.project.memo.scheduling.dto.AvailabilityWindowDto;
import com.jungwoo.project.memo.scheduling.dto.PlacedItemDto;
import com.jungwoo.project.memo.scheduling.dto.ScheduleItemOverride;
import com.jungwoo.project.memo.scheduling.dto.SchedulePreviewRequest;
import com.jungwoo.project.memo.scheduling.dto.SchedulePreviewResponse;
import com.jungwoo.project.memo.scheduling.dto.UnplacedItemDto;
import com.jungwoo.project.memo.scheduling.solver.SchedulingSolverService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * AI 제안의 "새 PROPOSAL 항목 → 7일 범위 가용시간 추정 → Timefold 배치 → 미리보기" 전체를
 * 조정한다. 이 서비스는 OpenAI를 절대 호출하지 않는다 — 사용자가 가용시간을 고치고 "다시
 * 배치"를 눌러도 여기서는 Timefold만 다시 돈다.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SchedulePreviewService {

    private final AiProposalMapper aiProposalMapper;
    private final AiProposalItemMapper aiProposalItemMapper;
    private final SchedulePreviewMapper schedulePreviewMapper;
    private final AvailabilityEstimateService availabilityEstimateService;
    private final SchedulingSolverService solverService;
    private final Clock clock;
    private final ObjectMapper objectMapper = new ObjectMapper().findAndRegisterModules();

    /** (2026-12-08) 관계 대상을 지금 다시 읽는다. 없으면(단위 테스트) 저장 당시 시각으로 경계를 잡는다. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private ScheduleRelationService scheduleRelationService;

    /** 초안이 기대는 변경(가정 상태). 변경 묶음 기능이 없으면 null — 그때는 원본이다. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.jungwoo.project.memo.scheduling.scenario.DraftScenarioSource draftScenarioSource;

    private com.jungwoo.project.memo.scheduling.scenario.Scenario previewScenario(Long userId, AiProposal proposal) {
        return draftScenarioSource == null
                ? com.jungwoo.project.memo.scheduling.scenario.Scenario.ORIGINAL
                : draftScenarioSource.scenarioFor(userId, proposal.getPlanRequestJson());
    }

    @Value("${scheduling.horizon.max-days:7}")
    private int maxHorizonDays = 7;

    @Value("${scheduling.availability.slot-granularity-minutes:15}")
    private int slotGranularityMinutes = 15;

    @Value("${scheduling.availability.default-time-zone:Asia/Seoul}")
    private String defaultTimeZoneId = "Asia/Seoul";

    /**
     * 같은 초안의 미리보기 요청은 제안 행 잠금으로 직렬화한다.
     *
     * <p>저장이 "조회 후 INSERT"라서, 같은 초안에 대한 두 요청이 겹치면 둘 다 "없다"를 보고 둘 다
     * INSERT해 uq_ai_proposal_schedule_previews_proposal에 걸려 한쪽이 500이 났다(초안 화면이
     * 뜰 때 실제로 그렇게 났다). 잠금을 잡으면 뒤의 요청은 앞의 요청이 커밋한 뒤에 들어와
     * 기존 행을 보고 UPDATE한다. 각 요청은 <b>자기 입력으로 계산한 자기 결과</b>를 돌려받는다 —
     * 뒤의 요청에 앞의 결과를 돌려주지 않는다. 저장된 행은 마지막에 커밋한 요청의 것이다.
     */
    @Transactional
    public SchedulePreviewResponse computePreview(Long userId, Long proposalId, SchedulePreviewRequest request) {
        AiProposal proposal = aiProposalMapper.findByIdAndUserIdForUpdate(proposalId, userId);
        if (proposal == null) {
            throw new NotFoundException(ErrorCode.AI_PROPOSAL_NOT_FOUND);
        }

        List<AiProposalItem> openItems = aiProposalItemMapper.findByProposalIdAndUserId(proposalId, userId).stream()
                .filter(item -> item.getStatus() == AiProposalItemStatus.PROPOSED)
                .toList();

        ZoneId zone = ZoneId.of(defaultTimeZoneId);
        LocalDateTime now = ZonedDateTime.now(clock).withZoneSameInstant(zone).toLocalDateTime();
        LocalDate today = now.toLocalDate();

        // 화면이 시작일을 주지 않으면 계획 초안의 시작일부터 본다 — 미래에 시작하는 계획이 오늘로 당겨 놓이지 않게.
        LocalDate requestedStart = request.getHorizonStart() != null ? request.getHorizonStart() : proposal.getPlanStartDate();
        LocalDate horizonStart = requestedStart != null && requestedStart.isAfter(today) ? requestedStart : today;
        LocalDate maxHorizonEnd = horizonStart.plusDays(maxHorizonDays - 1L);
        /*
         * (2026-11-28) 계획 AI가 시각을 정한 초안은 계획 기간 끝까지 본다. 7일 상한은 배치기가 시각을 정하던 때의 범위였다 —
         * 9일 계획이면 8·9일째 항목은 모델이 이미 날짜·시각을 정했는데도 "배치 가능한 시간이 부족함"으로 빠졌다(실호출).
         * 계획 확정 상한(31일)을 넘지 않는다.
         */
        if (proposal.getPlanEndDate() != null && proposal.getPlanEndDate().isAfter(maxHorizonEnd)
                && openItems.stream().anyMatch(item -> fromJson(item.getOriginalPayload()).suggestedStartAt() != null)) {
            LocalDate planCap = horizonStart.plusDays(MAX_SUGGESTED_HORIZON_DAYS - 1L);
            maxHorizonEnd = proposal.getPlanEndDate().isAfter(planCap) ? planCap : proposal.getPlanEndDate();
        }
        LocalDate horizonEnd = request.getHorizonEnd() != null && request.getHorizonEnd().isBefore(maxHorizonEnd)
                ? request.getHorizonEnd() : maxHorizonEnd;
        if (horizonEnd.isBefore(horizonStart)) {
            horizonEnd = horizonStart;
        }

        List<UnavailableWindowSpec> aiUnavailable = parseUnavailableWindows(proposal.getUnavailableWindows());
        List<AvailabilityOverrideRequest> overrides = request.getAvailabilityOverrides() != null
                ? request.getAvailabilityOverrides() : List.of();

        /*
         * (2026-11-29) 예전에는 초안에 고정한 말한 시간 조건(범위·제외)으로 빈 시간을 다시 계산했다(StudyTimeBudget.windowsFor).
         * 이제 시간 조건은 서버가 해석하지 않는다 — 빈 시간은 시각이 없는 항목의 배치기 후보·못 넣은 항목 힌트에만 쓴다.
         */
        // 계획 초안은 계획 기간 밖으로 넘겨 놓지 않는다 — 기간 안이 차면 다음 날에 조용히 놓는 대신 "못 넣은 항목"으로 남겨
        // 사용자가 고르게 한다. 말한 시간 범위가 없어도("하루 180분"처럼 분량만) 같다(2026-11-18: 오늘 하루 계획의 5개 중
        // 2개가 7일 기본 범위 때문에 다음 날 15:00·16:00에 놓였다).
        if (proposal.getPlanEndDate() != null && horizonEnd.isAfter(proposal.getPlanEndDate())) {
            horizonEnd = proposal.getPlanEndDate().isBefore(horizonStart) ? horizonStart : proposal.getPlanEndDate();
        }
        com.jungwoo.project.memo.scheduling.scenario.Scenario scenario = previewScenario(userId, proposal);
        AvailabilityEstimateResult raw = com.jungwoo.project.memo.scheduling.service.AvailabilityEstimateService.estimateFor(availabilityEstimateService, userId, horizonStart, horizonEnd, aiUnavailable, overrides, scenario);
        AvailabilityEstimateResult availability = new AvailabilityEstimateResult(
                com.jungwoo.project.memo.plan.PlanPlacementService.splitAtMidnight(raw.windows()), raw.busyWindows());
        LocalDateTime candidateEnd = horizonEnd.plusDays(1).atStartOfDay();
        for (AvailabilityWindow w : availability.windows()) {
            if (w.endAt().isAfter(candidateEnd)) {
                candidateEnd = w.endAt();
            }
        }

        Map<Long, ScheduleItemOverride> itemOverrides = indexItemOverrides(request.getItems());

        List<BusyWindow> busyWindows = new ArrayList<>(availability.busyWindows());
        List<SchedulingTask> tasks = new ArrayList<>();
        List<PlacedItemDto> placed = new ArrayList<>();
        List<UnplacedItemDto> unplaced = new ArrayList<>();

        for (AiProposalItem item : openItems) {
            ProposalItemPayload payload = fromJson(item.getOriginalPayload());
            ScheduleItemOverride override = itemOverrides.get(item.getProposalItemId());

            String title = valueOr(override != null ? override.getTitle() : null, payload.title());
            Integer duration = numberOr(override != null ? override.getExpectedMinutes() : null, payload.expectedMinutes());
            String priorityStr = valueOr(override != null ? override.getPriority() : null, payload.priority());
            LocalDate earliestStartDate = override != null && override.getEarliestStartDate() != null
                    ? override.getEarliestStartDate() : payload.earliestStartDate();
            LocalDate deadlineDate = override != null && override.getDeadlineDate() != null
                    ? override.getDeadlineDate() : payload.deadlineDate();

            LocalDateTime fixedStartAt = override != null ? override.getFixedStartAt() : null;
            LocalDateTime fixedEndAt = override != null ? override.getFixedEndAt() : null;
            if (fixedStartAt == null && payload.placementType() == PlacementType.TIME_FIXED) {
                fixedStartAt = payload.scheduledStartAt();
                fixedEndAt = payload.scheduledEndAt();
            }

            if (fixedStartAt != null && fixedEndAt != null) {
                LocalDateTime pinnedStart = fixedStartAt;
                LocalDateTime pinnedEnd = fixedEndAt;
                boolean conflict = busyWindows.stream().anyMatch(b -> b.overlaps(pinnedStart, pinnedEnd));
                placed.add(PlacedItemDto.builder()
                        .proposalItemId(item.getProposalItemId())
                        .title(title)
                        .placementType(PlacementType.TIME_FIXED)
                        .scheduledDate(pinnedStart.toLocalDate())
                        .scheduledStartAt(pinnedStart)
                        .scheduledEndAt(pinnedEnd)
                        .reason(conflict
                                ? "사용자가 지정한 시각이에요 (다른 일정과 겹칠 수 있어 확인이 필요해요)"
                                : "사용자가 지정한 시각이에요")
                        .build());
                busyWindows.add(new BusyWindow(pinnedStart, pinnedEnd, title));
                continue;
            }

            /*
             * (2026-12-08) 관계 경계(설계 23번). 새 초안은 관계(relations)가 마감을 대신한다 — 앞(BEFORE) 관계 대상 시작이 "이때까지 끝",
             * 뒤(AFTER) 관계 대상 끝이 "이때부터 시작"이다. 대상은 지금 다시 읽는다(초안을 만든 뒤 수업이 옮겨졌을 수 있다).
             * 사용자가 마감 날짜를 직접 고쳤으면 그 날짜가 AI의 앞 관계를 대신한다(뒤 관계는 그대로).
             */
            boolean userDeadline = override != null && override.getDeadlineDate() != null;
            ScheduleRelationService.Bounds bounds = relationBounds(userId, payload.relations());
            LocalDateTime relationDeadline = userDeadline ? null : bounds.latestEnd();
            LocalDateTime relationEarliest = bounds.earliestStart();

            LocalDateTime earliestFloor = earliestStartDate != null
                    ? earliestStartDate.atStartOfDay() : horizonStart.atStartOfDay();
            LocalDateTime effectiveEarliest = now.isAfter(earliestFloor) ? now : earliestFloor;
            if (relationEarliest != null && relationEarliest.isAfter(effectiveEarliest)) {
                effectiveEarliest = relationEarliest;
            }
            // 날짜 힌트(계획 끝날로 채운 값)는 배치 구간을 자르는 데만 쓴다. 마감은 관계·사용자 날짜·예전 초안의 근거 있는 마감뿐이다.
            LocalDateTime effectiveDeadline = deadlineDate != null ? deadlineDate.plusDays(1).atStartOfDay() : null;
            if (relationDeadline != null && (effectiveDeadline == null || relationDeadline.isBefore(effectiveDeadline))) {
                effectiveDeadline = relationDeadline;
            }
            // 예전 초안(relations 필드 없음)의 근거 있는 마감 시각(수업·과제)도 경계로 쓴다 — 확정이 같은 값을 앞 관계로 옮기므로
            // 미리보기가 "12/8 14:00 수업 전"을 날짜(12/9 0시)로만 보고 16:00에 놓으면 확정 뒤 관계와 어긋난다(Codex 리뷰 2026-12-08).
            LocalDateTime legacy = !userDeadline && payload.relations() == null ? legacyDeadline(payload, deadlineDate) : null;
            if (legacy != null && (effectiveDeadline == null || legacy.isBefore(effectiveDeadline))) {
                effectiveDeadline = legacy;
            }

            /*
             * 계획 AI가 정한 시각. 검사를 통과하면 그 시각을 그대로 쓰고 배치기에 넘기지 않는다 — "무엇을 언제"의
             * 판단(수업 직후·마감 전날·주말 오전·자정 넘어 1시까지)은 모델이 하고, 서버는 겹침만 본다.
             * (2026-11-29) 예전에는 걸리면 아래 배치기가 다른 시각으로 옮겼고, 빈 시간 창 밖·미리보기 범위 밖도 걸림이었다.
             * 이제 창·범위는 보지 않고, 걸리면 옮기지 않고 이유를 붙여 "못 넣은 항목"으로 둔다 — 사용자가 고른다.
             */
            if (payload.suggestedStartAt() != null) {
                LocalDateTime suggestedStart = payload.suggestedStartAt();
                LocalDateTime suggestedEnd = duration == null ? suggestedStart : suggestedStart.plusMinutes(duration);
                // 확정된 마감만 지킨다 — 사용자가 고친 마감 날짜, 예전 초안의 근거 있는 마감(수업·과제). 계획 끝날로 채운 날짜와
                // AI의 완료 목표(AI_PROPOSED)는 마감이 아니다(2026-12-08 §1-3). 새 초안의 관계는 아래에서 따로 본다(이유에 이름을 쓴다).
                LocalDateTime hardDeadline = userDeadline ? deadlineDate.plusDays(1).atStartOfDay()
                        : payload.relations() != null ? null : legacyDeadline(payload, deadlineDate);
                String rejected = suggestedSlotProblem(suggestedStart, suggestedEnd, now, horizonStart, busyWindows,
                        hardDeadline);
                String relationReason = rejected != null ? null
                        : relationProblem(suggestedStart, suggestedEnd, relationDeadline, bounds.latestEndBy(),
                        relationEarliest, bounds.earliestStartBy());
                if (rejected == null && relationReason == null) {
                    placed.add(PlacedItemDto.builder()
                            .proposalItemId(item.getProposalItemId())
                            .title(title)
                            .placementType(PlacementType.TIME_FIXED)
                            .scheduledDate(suggestedStart.toLocalDate())
                            .scheduledStartAt(suggestedStart)
                            .scheduledEndAt(suggestedEnd)
                            .reason(payload.timeReason() != null ? payload.timeReason() : SUGGESTED_REASON)
                            .build());
                    busyWindows.add(new BusyWindow(suggestedStart, suggestedEnd, title));
                    continue;
                }
                log.info("배치 미리보기: AI가 정한 시각을 쓰지 못해 못 넣은 항목으로 둔다. proposalItemId={}, 시각={}, 이유={}",
                        item.getProposalItemId(), suggestedStart, rejected != null ? rejected : relationReason);
                unplaced.add(UnplacedItemDto.builder().proposalItemId(item.getProposalItemId()).title(title)
                        .reason(rejected != null ? suggestedUnplacedReason(suggestedStart, rejected)
                                : relationUnplacedReason(suggestedStart, relationReason))
                        .expectedMinutes(duration).build());
                continue;
            }

            List<TimeSlotOption> candidates = buildCandidates(
                    availability.windows(), duration, effectiveEarliest, candidateEnd, effectiveDeadline);

            if (candidates.isEmpty()) {
                // 경계를 만든 관계의 이름을 이유에 쓴다 — 앞 관계, 그리고 시작 하한을 실제로 정한 뒤 관계(지금보다 늦을 때).
                List<String> names = new ArrayList<>();
                if (bounds.latestEndBy() != null && relationDeadline != null) {
                    names.add(RelationText.line(bounds.latestEndBy()));
                }
                if (bounds.earliestStartBy() != null && relationEarliest != null && relationEarliest.equals(effectiveEarliest)) {
                    names.add(RelationText.line(bounds.earliestStartBy()));
                }
                unplaced.add(UnplacedItemDto.builder().proposalItemId(item.getProposalItemId()).title(title)
                        .reason(names.isEmpty() ? "배치 가능한 시간이 부족함" : String.join(" · ", names) + "에 넣을 시간이 부족함")
                        .expectedMinutes(duration).build());
                continue;
            }

            // 미리보기는 아직 execution_items가 없어 courseId·orderIndex를 모른다.
            // null이면 preferOrderIndexSequence가 걸리지 않는데, 그게 의도다 —
            // 확정 전 제안에는 지켜야 할 순서라는 것이 아직 없다. 나중에 이 자리를 채우면
            // 미리보기에도 순서 제약이 걸리면서 결과가 조용히 달라진다.
            tasks.add(new SchedulingTask(item.getProposalItemId(), title, duration,
                    ExecutionPriority.valueOf(priorityStr), effectiveDeadline,
                    null, null, candidates));
        }

        if (!tasks.isEmpty()) {
            // 범위 끝은 후보를 만든 끝(candidateEnd)과 같아야 한다 — 말한 범위가 자정을 넘으면("새벽 2시까지") 후보는 그 끝까지
            // 있는데 범위가 자정에서 끊기면 하드 제약이 자정 뒤 후보를 전부 막아 "못 넣은 항목"으로 빠진다.
            SchedulingContext context = new SchedulingContext(now, horizonStart.atStartOfDay(), candidateEnd);
            SchedulingPlan solved = solverService.solve(new SchedulingPlan(tasks, busyWindows, context));
            for (SchedulingTask task : solved.getTasks()) {
                if (task.isScheduled()) {
                    placed.add(PlacedItemDto.builder()
                            .proposalItemId(task.getProposalItemId())
                            .title(task.getTitle())
                            .placementType(PlacementType.TIME_FIXED)
                            .scheduledDate(task.getAssignedStart().toLocalDate())
                            .scheduledStartAt(task.getAssignedStart())
                            .scheduledEndAt(task.getAssignedEnd())
                            .reason(reasonFor(task.getAssignedSlot().confidence()))
                            .build());
                } else {
                    unplaced.add(UnplacedItemDto.builder().proposalItemId(task.getProposalItemId()).title(task.getTitle())
                            .reason("배치 가능한 시간이 부족함").expectedMinutes(task.getDurationMinutes()).build());
                }
            }
        }

        List<AvailabilityWindowDto> windowDtos = availability.windows().stream()
                .map(w -> AvailabilityWindowDto.builder()
                        .startAt(w.startAt()).endAt(w.endAt())
                        .source(w.source()).confidence(w.confidence()).reason(w.reason())
                        .build())
                .toList();

        if (!unplaced.isEmpty()) {
            List<BusyWindow> occupied = new ArrayList<>(busyWindows);
            placed.forEach(p -> occupied.add(new BusyWindow(p.getScheduledStartAt(), p.getScheduledEndAt(), p.getTitle())));
            List<AvailabilityWindow> later = proposal.getPlanEndDate() == null ? List.of()
                    : laterWindows(userId, proposal, horizonEnd, aiUnavailable, overrides, occupied);
            unplaced = withHints(unplaced, availability.windows(), occupied, later, now);
        }

        logAvailabilityByDay(proposalId, horizonStart, horizonEnd, availability, placed);

        LocalDateTime computedAt = now;
        persistPreview(proposalId, userId, horizonStart, horizonEnd, windowDtos, overrides, placed, unplaced, computedAt);

        return SchedulePreviewResponse.builder()
                .proposalId(proposalId)
                .horizonStart(horizonStart)
                .horizonEnd(horizonEnd)
                .availabilityWindows(windowDtos)
                .userOverrides(overrides)
                .placedItems(placed)
                .unplacedItems(unplaced)
                .computedAt(computedAt)
                .build();
    }

    /**
     * 요일별로 후보 시간과 확정 일정, 배치 결과를 한 줄씩 남긴다. 평일이 통째로 0분이 되는
     * 종류의 사고는 결과만 보면 "AI가 주말을 좋아한다"로 읽힌다 — 어느 날 후보가 몇 분이었고
     * 그중 얼마가 확정 일정에 먹혔는지가 같은 줄에 있어야 원인이 보인다.
     */
    private void logAvailabilityByDay(Long proposalId, LocalDate horizonStart, LocalDate horizonEnd,
                                       AvailabilityEstimateResult availability, List<PlacedItemDto> placed) {
        if (!log.isInfoEnabled()) {
            return;
        }
        for (LocalDate day = horizonStart; !day.isAfter(horizonEnd); day = day.plusDays(1)) {
            LocalDateTime dayStart = day.atStartOfDay();
            LocalDateTime dayEnd = day.plusDays(1).atStartOfDay();

            List<LocalDateTime[]> candidateSpans = new ArrayList<>();
            for (AvailabilityWindow window : availability.windows()) {
                candidateSpans.add(new LocalDateTime[]{window.startAt(), window.endAt()});
            }
            List<LocalDateTime[]> busySpans = new ArrayList<>();
            for (BusyWindow busy : availability.busyWindows()) {
                busySpans.add(new LocalDateTime[]{busy.startAt(), busy.endAt()});
            }

            LocalDate current = day;
            long placedCount = placed.stream()
                    .filter(p -> p.getScheduledStartAt() != null
                            && p.getScheduledStartAt().toLocalDate().equals(current))
                    .count();

            log.info("availability.fallback proposalId={} day={} date={} candidateMin={} hardBusyMin={} placed={}",
                    proposalId, day.getDayOfWeek().name().substring(0, 3), day,
                    unionMinutesWithin(candidateSpans, dayStart, dayEnd),
                    unionMinutesWithin(busySpans, dayStart, dayEnd),
                    placedCount);
        }
    }

    /**
     * 구간들을 [from, to)로 자른 뒤 겹친 것을 합쳐 분을 센다. 수업과 약속이 같은 시간에
     * 겹쳐 있으면 그 시간은 한 번만 센다 — 두 번 세면 hardBusy가 하루 24시간을 넘는다.
     */
    private static long unionMinutesWithin(List<LocalDateTime[]> spans, LocalDateTime from, LocalDateTime to) {
        List<LocalDateTime[]> clipped = new ArrayList<>();
        for (LocalDateTime[] span : spans) {
            LocalDateTime start = span[0].isBefore(from) ? from : span[0];
            LocalDateTime end = span[1].isAfter(to) ? to : span[1];
            if (start.isBefore(end)) {
                clipped.add(new LocalDateTime[]{start, end});
            }
        }
        clipped.sort(Comparator.comparing(span -> span[0]));

        long minutes = 0;
        LocalDateTime cursor = null;
        for (LocalDateTime[] span : clipped) {
            LocalDateTime start = cursor != null && cursor.isAfter(span[0]) ? cursor : span[0];
            if (start.isBefore(span[1])) {
                minutes += Duration.between(start, span[1]).toMinutes();
                cursor = span[1];
            }
        }
        return minutes;
    }

    @Transactional(readOnly = true)
    public SchedulePreviewResponse getStoredPreview(Long userId, Long proposalId) {
        AiProposal proposal = aiProposalMapper.findByIdAndUserId(proposalId, userId);
        if (proposal == null) {
            throw new NotFoundException(ErrorCode.AI_PROPOSAL_NOT_FOUND);
        }
        AiProposalSchedulePreview stored = schedulePreviewMapper.findByProposalIdAndUserId(proposalId, userId);
        if (stored == null) {
            return null;
        }
        return SchedulePreviewResponse.builder()
                .proposalId(proposalId)
                .horizonStart(stored.getHorizonStart())
                .horizonEnd(stored.getHorizonEnd())
                .availabilityWindows(readList(stored.getAvailabilityWindows(), AvailabilityWindowDto[].class))
                .userOverrides(readList(stored.getUserOverrides(), AvailabilityOverrideRequest[].class))
                .placedItems(readList(stored.getPlacedItems(), PlacedItemDto[].class))
                .unplacedItems(readList(stored.getUnplacedItems(), UnplacedItemDto[].class))
                .computedAt(stored.getComputedAt())
                .build();
    }

    // ===== 못 넣은 항목의 처리 힌트 =====

    /** 줄여 넣기를 권할 최소 길이(분). 이보다 짧게 줄이는 건 사실상 빼는 것이다. */
    static final int MIN_FIT_MINUTES = 15;
    /** 다음 빈 시간을 찾는 기간(계획 기간 다음 날부터). */
    static final int NEXT_SLOT_SEARCH_DAYS = 7;
    /** 힌트끼리 붙지 않게 두는 간격 — 솔버의 선호 여유와 같다. */
    static final int HINT_BUFFER_MINUTES = 15;

    /** 계획 기간이 끝난 다음 날부터 7일의 빈 시간. 말한 시간 조건은 계획 기간 안의 것이라 여기엔 쓰지 않는다. */
    private List<AvailabilityWindow> laterWindows(Long userId, AiProposal proposal, LocalDate horizonEnd,
                                                  List<UnavailableWindowSpec> aiUnavailable,
                                                  List<AvailabilityOverrideRequest> overrides, List<BusyWindow> occupied) {
        LocalDate from = horizonEnd.plusDays(1);
        LocalDate to = from.plusDays(NEXT_SLOT_SEARCH_DAYS - 1L);
        try {
            AvailabilityEstimateResult raw = AvailabilityEstimateService.estimateFor(availabilityEstimateService, userId,
                    from, to, aiUnavailable, overrides, previewScenario(userId, proposal));
            occupied.addAll(raw.busyWindows());
            return com.jungwoo.project.memo.plan.PlanPlacementService.splitAtMidnight(raw.windows());
        } catch (RuntimeException e) {
            // 힌트는 덤이다 — 못 구해도 미리보기는 그대로 돌려준다.
            log.warn("다음 빈 시간 계산 실패 - 힌트 없이 진행. proposalId={}", proposal.getProposalId(), e);
            return List.of();
        }
    }

    /**
     * 못 넣은 항목마다 (1) 계획 기간 안에서 줄이면 들어가는 길이, (2) 기간 뒤 가장 가까운 빈 시간을 붙인다. 항목 순서대로
     * 욕심껏 나눠 준다 — 두 항목이 같은 빈 시간을 권하면 둘 다 고른 순간 겹치기 때문이다.
     */
    List<UnplacedItemDto> withHints(List<UnplacedItemDto> unplaced, List<AvailabilityWindow> inside,
                                    List<BusyWindow> occupied, List<AvailabilityWindow> later, LocalDateTime now) {
        List<LocalDateTime[]> taken = new ArrayList<>();
        occupied.forEach(b -> taken.add(new LocalDateTime[]{b.startAt(), b.endAt()}));
        List<LocalDateTime[]> takenLater = new ArrayList<>(taken);
        List<UnplacedItemDto> out = new ArrayList<>();
        for (UnplacedItemDto u : unplaced) {
            int minutes = u.getExpectedMinutes() == null ? 0 : u.getExpectedMinutes();
            UnplacedItemDto.UnplacedItemDtoBuilder hinted = UnplacedItemDto.builder().proposalItemId(u.getProposalItemId())
                    .title(u.getTitle()).reason(u.getReason()).expectedMinutes(u.getExpectedMinutes());

            LocalDateTime[] best = null;
            for (LocalDateTime[] gap : freeGaps(inside, taken, now)) {
                if (best == null || minutesOf(gap) > minutesOf(best)) {
                    best = gap;
                }
            }
            if (best != null) {
                LocalDateTime fitStart = roundUpToGranularity(best[0]);
                long room = fitStart.isBefore(best[1]) ? Duration.between(fitStart, best[1]).toMinutes() : 0;
                int fit = (int) (room / 5 * 5);
                if (fit >= MIN_FIT_MINUTES && (minutes <= 0 || fit < minutes)) {
                    hinted.fitMinutes(fit).fitStartAt(fitStart);
                    taken.add(new LocalDateTime[]{fitStart, fitStart.plusMinutes(fit + HINT_BUFFER_MINUTES)});
                }
            }

            if (minutes > 0) {
                for (LocalDateTime[] gap : freeGaps(later, takenLater, now)) {
                    LocalDateTime start = roundUpToGranularity(gap[0]);
                    LocalDateTime end = start.plusMinutes(minutes);
                    if (!end.isAfter(gap[1])) {
                        hinted.nextSlotStartAt(start).nextSlotEndAt(end);
                        takenLater.add(new LocalDateTime[]{start, end.plusMinutes(HINT_BUFFER_MINUTES)});
                        break;
                    }
                }
            }
            out.add(hinted.build());
        }
        return out;
    }

    /** 빈 시간 창에서 이미 찬 구간과 지난 시각을 뺀 조각들(시작 순). */
    static List<LocalDateTime[]> freeGaps(List<AvailabilityWindow> windows, List<LocalDateTime[]> taken, LocalDateTime now) {
        List<LocalDateTime[]> gaps = new ArrayList<>();
        List<LocalDateTime[]> sortedTaken = new ArrayList<>(taken);
        sortedTaken.sort(Comparator.comparing(t -> t[0]));
        for (AvailabilityWindow w : windows) {
            LocalDateTime cursor = w.startAt().isBefore(now) ? now : w.startAt();
            for (LocalDateTime[] t : sortedTaken) {
                if (!t[1].isAfter(cursor) || !t[0].isBefore(w.endAt())) {
                    continue;
                }
                if (t[0].isAfter(cursor)) {
                    gaps.add(new LocalDateTime[]{cursor, t[0]});
                }
                if (t[1].isAfter(cursor)) {
                    cursor = t[1];
                }
            }
            if (cursor.isBefore(w.endAt())) {
                gaps.add(new LocalDateTime[]{cursor, w.endAt()});
            }
        }
        gaps.sort(Comparator.comparing(g -> g[0]));
        return gaps;
    }

    private static long minutesOf(LocalDateTime[] span) {
        return Duration.between(span[0], span[1]).toMinutes();
    }

    // ===== 후보 시간 생성 =====

    private List<TimeSlotOption> buildCandidates(
            List<AvailabilityWindow> windows, int durationMinutes,
            LocalDateTime effectiveEarliest, LocalDateTime horizonEndExclusive, LocalDateTime effectiveDeadline
    ) {
        List<TimeSlotOption> options = new ArrayList<>();
        Set<LocalDateTime> seen = new HashSet<>();

        for (AvailabilityWindow window : windows) {
            LocalDateTime latestStart = window.endAt().minusMinutes(durationMinutes);
            if (latestStart.isBefore(window.startAt())) {
                continue;
            }
            LocalDateTime cursor = window.startAt().isBefore(effectiveEarliest) ? effectiveEarliest : window.startAt();
            cursor = roundUpToGranularity(cursor);
            while (!cursor.isAfter(latestStart)) {
                LocalDateTime end = cursor.plusMinutes(durationMinutes);
                boolean withinHorizon = !end.isAfter(horizonEndExclusive);
                boolean withinDeadline = effectiveDeadline == null || !end.isAfter(effectiveDeadline);
                if (withinHorizon && withinDeadline && seen.add(cursor)) {
                    options.add(new TimeSlotOption(cursor, window.confidence()));
                }
                cursor = cursor.plusMinutes(slotGranularityMinutes);
            }
        }
        return options;
    }

    private LocalDateTime roundUpToGranularity(LocalDateTime dt) {
        LocalDateTime truncated = dt.withSecond(0).withNano(0);
        int remainder = truncated.getMinute() % slotGranularityMinutes;
        if (remainder == 0) {
            return truncated;
        }
        return truncated.plusMinutes(slotGranularityMinutes - remainder);
    }

    /** 계획 AI가 정한 시각을 그대로 쓸 때, 모델이 이유를 적지 않았으면 붙이는 말. */
    static final String SUGGESTED_REASON = "AI가 정한 시각이에요";

    /*
     * (2026-12-08) "지금부터 30분 뒤부터"(SUGGESTED_LEAD_MINUTES, 2026-11-28) 검사를 걷었다. 서버는 AI가 시각을 정한 몇 분 뒤에
     * 지금을 다시 재므로, 19:50의 지금을 보고 AI가 20:20에 잡은 오늘 밤 첫 항목이 20:00의 미리보기에서 "지금과 너무 가깝다"로
     * 빠졌다(12/7 실험). 준비 시간을 얼마나 둘지는 AI가 정한다(프롬프트의 30분 권고). 서버는 이미 지난 시각만 거른다.
     */

    /** AI가 시각을 정한 초안의 미리보기 범위 상한 — 계획 확정 상한(PlanConfirmService.MAX_PLAN_DAYS)과 같다. */
    static final int MAX_SUGGESTED_HORIZON_DAYS = 31;

    /**
     * 계획 AI가 정한 시각의 문제. 쓸 수 있으면 null, 아니면 짧은 이유.
     *
     * <p>지키는 것은 겹침과 무결성뿐이다: 길이가 있음(시작 &lt; 끝), 이미 지난 시각이 아님, 이미 놓인 일정·항목과 겹치지 않음,
     * 확정된 마감 전, 31일 안(모델이 엉뚱한 해를 적는 것을 막는 상한). 언제가 좋은지와 빈 시간 창은 보지 않는다 — 모델의 몫이다.
     * (2026-11-29) 예전에는 "빈 시간 밖"(사용자가 말했거나 확인된 빈 시간 창 밖)과 "미리보기 범위 밖"(계획 끝날 뒤)도 걸렸다.
     */
    static String suggestedSlotProblem(LocalDateTime start, LocalDateTime end, LocalDateTime now, LocalDate horizonStart,
                                       List<BusyWindow> busy, LocalDateTime hardDeadline) {
        if (!start.isBefore(end)) {
            return "시간 길이가 없음";
        }
        if (start.isBefore(now)) {
            return "이미 지난 시각";
        }
        if (start.toLocalDate().isAfter(horizonStart.plusDays(MAX_SUGGESTED_HORIZON_DAYS - 1L))) {
            return MAX_SUGGESTED_HORIZON_DAYS + "일 범위 밖";
        }
        if (busy.stream().anyMatch(b -> b.overlaps(start, end))) {
            return "다른 일정과 겹침";
        }
        if (hardDeadline != null && end.isAfter(hardDeadline)) {
            return "마감 뒤";
        }
        return null;
    }

    /**
     * (2026-12-08) 관계 경계(설계 23번). 서비스가 있으면 대상을 지금 다시 읽고(옮겨진 수업은 새 시각, 취소된 회차는 경계에서 빠짐),
     * 없으면(단위 테스트) 저장 당시 시각으로 잡는다. 관계가 없으면 경계도 없다.
     */
    private ScheduleRelationService.Bounds relationBounds(Long userId, List<PlanRelation> relations) {
        if (relations == null || relations.isEmpty()) {
            return ScheduleRelationService.Bounds.NONE;
        }
        List<ResolvedRelation> resolved = scheduleRelationService != null
                ? scheduleRelationService.resolve(userId, relations)
                : relations.stream().filter(r -> r != null && r.wellFormed())
                        .map(r -> new ResolvedRelation(null, r, RelationState.RESOLVED, r.targetStartAt(), r.targetEndAt()))
                        .toList();
        return ScheduleRelationService.bounds(resolved);
    }

    /**
     * 예전 초안(relations 필드가 없다)의 근거 있는 마감 — 수업·과제·사용자 출처만. AI의 완료 목표(AI_PROPOSED)와 계획 끝날로 채운
     * 날짜(출처 없음)는 마감이 아니다.
     */
    static LocalDateTime legacyDeadline(ProposalItemPayload payload, LocalDate deadlineDate) {
        String source = payload.deadlineSource();
        if (source == null || PlanResultNormalizer.DEADLINE_AI_PROPOSED.equals(source)) {
            return null;
        }
        if (payload.deadlineAt() != null) {
            return payload.deadlineAt();
        }
        return deadlineDate != null ? deadlineDate.plusDays(1).atStartOfDay() : null;
    }

    /**
     * AI가 정한 자리가 관계를 어기는가. 어기면 짧은 까닭(이름 포함), 아니면 null.
     *
     * @param latestEnd     앞 관계 경계(이때까지 끝), latestEndBy 그 관계
     * @param earliestStart 뒤 관계 경계(이때부터 시작), earliestStartBy 그 관계
     */
    static String relationProblem(LocalDateTime start, LocalDateTime end, LocalDateTime latestEnd, ResolvedRelation latestEndBy,
                                  LocalDateTime earliestStart, ResolvedRelation earliestStartBy) {
        if (latestEnd != null && end.isAfter(latestEnd)) {
            return (latestEndBy == null ? RelationText.when(latestEnd) : RelationText.line(latestEndBy).replaceAll(" 전$", ""))
                    + "보다 늦게 끝나서";
        }
        if (earliestStart != null && start.isBefore(earliestStart)) {
            return (earliestStartBy == null ? RelationText.when(earliestStart)
                    : RelationText.line(earliestStartBy).replaceAll(" 뒤$", "")) + "이 끝나기 전에 시작해서";
        }
        return null;
    }

    static String relationUnplacedReason(LocalDateTime start, String problem) {
        return String.format("AI가 정한 시각(%d/%d %02d:%02d)에 두면 %s 넣지 않았어요", start.getMonthValue(),
                start.getDayOfMonth(), start.getHour(), start.getMinute(), problem);
    }

    /** 못 넣은 항목에 보여 줄 이유 — AI가 정한 시각과 걸린 까닭. */
    static String suggestedUnplacedReason(LocalDateTime start, String problem) {
        return String.format("AI가 정한 시각(%d/%d %02d:%02d)이 %s이라 넣지 않았어요", start.getMonthValue(),
                start.getDayOfMonth(), start.getHour(), start.getMinute(), problem);
    }

    private String reasonFor(AvailabilityConfidence confidence) {
        return switch (confidence) {
            case HIGH -> "확인된 가능한 시간대에 배치했어요";
            case MEDIUM -> "선호 시간대로 보이는 시간에 배치했어요";
            case LOW -> "구체적인 근거가 없어 기본 활동 시간대에 배치했어요";
        };
    }

    // ===== 저장/복원 =====

    private void persistPreview(
            Long proposalId, Long userId, LocalDate horizonStart, LocalDate horizonEnd,
            List<AvailabilityWindowDto> windows, List<AvailabilityOverrideRequest> overrides,
            List<PlacedItemDto> placed, List<UnplacedItemDto> unplaced, LocalDateTime computedAt
    ) {
        AiProposalSchedulePreview existing = schedulePreviewMapper.findByProposalIdAndUserId(proposalId, userId);
        AiProposalSchedulePreview preview = AiProposalSchedulePreview.builder()
                .proposalId(proposalId)
                .userId(userId)
                .horizonStart(horizonStart)
                .horizonEnd(horizonEnd)
                .availabilityWindows(toJson(windows))
                .userOverrides(toJson(overrides))
                .placedItems(toJson(placed))
                .unplacedItems(toJson(unplaced))
                .computedAt(computedAt)
                .build();
        if (existing == null) {
            schedulePreviewMapper.insert(preview);
        } else {
            schedulePreviewMapper.update(preview);
        }
    }

    private Map<Long, ScheduleItemOverride> indexItemOverrides(List<ScheduleItemOverride> overrides) {
        Map<Long, ScheduleItemOverride> byId = new HashMap<>();
        if (overrides == null) {
            return byId;
        }
        for (ScheduleItemOverride override : overrides) {
            if (override.getProposalItemId() != null) {
                byId.put(override.getProposalItemId(), override);
            }
        }
        return byId;
    }

    private List<UnavailableWindowSpec> parseUnavailableWindows(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        try {
            return List.of(objectMapper.readValue(json, UnavailableWindowSpec[].class));
        } catch (Exception e) {
            log.warn("사용 불가 시간 파싱 실패 - 무시하고 진행", e);
            return List.of();
        }
    }

    private String valueOr(String override, String original) {
        return override != null && !override.isBlank() ? override : original;
    }

    private Integer numberOr(Integer override, Integer original) {
        return override != null ? override : original;
    }

    private ProposalItemPayload fromJson(String json) {
        try {
            return objectMapper.readValue(json, ProposalItemPayload.class);
        } catch (Exception e) {
            throw new IllegalStateException("제안 payload 역직렬화 실패", e);
        }
    }

    private String toJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception e) {
            throw new IllegalStateException("일정 미리보기 직렬화 실패", e);
        }
    }

    private <T> List<T> readList(String json, Class<T[]> arrayType) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        try {
            return List.of(objectMapper.readValue(json, arrayType));
        } catch (Exception e) {
            log.warn("일정 미리보기 역직렬화 실패", e);
            return List.of();
        }
    }
}
