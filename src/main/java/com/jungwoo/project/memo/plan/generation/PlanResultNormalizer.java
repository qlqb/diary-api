package com.jungwoo.project.memo.plan.generation;

import com.jungwoo.project.memo.ai.dto.ProposalAdjustment;
import com.jungwoo.project.memo.ai.dto.ProposalItem;
import com.jungwoo.project.memo.ai.domain.ProposalOperation;
import com.jungwoo.project.memo.course.domain.Course;
import com.jungwoo.project.memo.execution.domain.ExecutionItem;
import com.jungwoo.project.memo.execution.domain.ExecutionStatus;
import com.jungwoo.project.memo.execution.domain.PlacementType;
import com.jungwoo.project.memo.plan.domain.ActionType;
import com.jungwoo.project.memo.plan.domain.DoneCriteriaSource;
import com.jungwoo.project.memo.plan.domain.PlanStrategy;
import com.jungwoo.project.memo.plan.domain.StrategySource;
import com.jungwoo.project.memo.plan.domain.Treatment;
import com.jungwoo.project.memo.plan.dto.PlanDraftAiResult;
import com.jungwoo.project.memo.plan.provenance.PlanItemEvidence;
import com.jungwoo.project.memo.plan.provenance.PlanProvenance;
import com.jungwoo.project.memo.plan.provenance.ProvenanceSourceType;
import com.jungwoo.project.memo.plan.provenance.ProvidedSource;
import com.jungwoo.project.memo.relation.PlanRelation;
import com.jungwoo.project.memo.relation.RelationBasis;
import com.jungwoo.project.memo.relation.RelationKind;
import com.jungwoo.project.memo.relation.RelationTargetType;
import com.jungwoo.project.memo.relation.RelationText;
import com.jungwoo.project.memo.relation.ScheduleRelationService;
import lombok.extern.slf4j.Slf4j;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 최종 계획 호출의 출력을 서버가 아는 사실과 대조해 제안 항목·전략·조정 항목으로 옮긴다.
 *
 * <p>서버가 검사하는 것: 인용 번호가 이번 회차에 실제로 준 것인가, courseId가 대상 프로젝트인가, 마감 참조가 수업·과제
 * 사실을 가리키는가, 기존 항목 참조가 이 기간의 계획 항목인가, 시각이 지금 이후인가. 어떤 과목을 먼저 할지·개념과 문제 중
 * 무엇을 고를지·분량은 모델의 제안 영역이라 손대지 않는다.
 */
@Slf4j
public final class PlanResultNormalizer {

    public static final String DEADLINE_CLASS = "CLASS";
    public static final String DEADLINE_ASSIGNMENT = "ASSIGNMENT";
    /** (2026-12-08 더 만들지 않음) AI의 완료 목표 시각을 마감으로 쓰던 출처. 예전 초안을 읽을 때만 보인다. */
    public static final String DEADLINE_AI_PROPOSED = "AI_PROPOSED";
    /** (2026-12-08) 등록된 일정 줄(반복 일정·약속·시각이 정해진 항목)을 가리킨 관계 */
    public static final String DEADLINE_SCHEDULE = "SCHEDULE";
    /** (2026-12-08) 일정 줄이 아닌 그냥 시각 — 그 시각을 말한 입력 줄이 있을 때만 받는다 */
    public static final String DEADLINE_TIME = "TIME";

    static final int MAX_LIST = 12;
    static final int MAX_TEXT = 300;

    private static final DateTimeFormatter LOCAL_MINUTE = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm");

    private PlanResultNormalizer() {
    }

    /**
     * 관계를 걸 수 있는 입력 줄 하나(인용 번호 → 대상). 이름은 예전 그대로(마감 근거)지만, 2026-12-08부터 수업·과제 줄뿐 아니라
     * [이번 기간에 이미 등록된 일정]의 줄도 담고, 앞(BEFORE)·뒤(AFTER) 관계의 대상이 된다(설계 23번).
     *
     * @param source     CLASS(다음 수업) / ASSIGNMENT(과제) / SCHEDULE(등록된 일정)
     * @param at         대상 시작(과제는 마감 시각). 날짜만 있는 과제면 null
     * @param date       날짜만 있는 과제 마감
     * @param targetType 대상 종류. null이면 대상 키를 모르는 사실(예전 테스트 픽스처) — 그냥 시각 관계로 다룬다
     * @param targetId   대상 id(반복 일정·약속·과제·항목)
     * @param sourceDate 반복 일정 회차의 원래 날짜
     * @param endAt      대상 끝(없으면 시작과 같다)
     * @param title      대상 이름
     */
    public record DeadlineFact(String source, LocalDateTime at, LocalDate date, RelationTargetType targetType,
                               Long targetId, LocalDate sourceDate, LocalDateTime endAt, String title) {

        public DeadlineFact(String source, LocalDateTime at, LocalDate date) {
            this(source, at, date, null, null, null, null, null);
        }

        /** 대상 시작. 날짜만 있는 과제 마감은 그다음 날 0시(확정의 예전 규칙과 같다). */
        public LocalDateTime startAt() {
            return at != null ? at : date != null ? date.plusDays(1).atStartOfDay() : null;
        }

        PlanRelation toRelation(RelationKind kind, String label) {
            LocalDateTime start = startAt();
            if (start == null) {
                return null;
            }
            LocalDateTime end = endAt != null && !endAt.isBefore(start) ? endAt : start;
            boolean keyed = targetType != null && targetType != RelationTargetType.TIME && targetId != null
                    && (targetType != RelationTargetType.ROUTINE || sourceDate != null);
            if (!keyed) {
                String name = label != null ? label
                        : DEADLINE_CLASS.equals(source) ? "다음 수업" : DEADLINE_ASSIGNMENT.equals(source) ? "과제 마감" : null;
                return new PlanRelation(kind, RelationTargetType.TIME, null, null, null, null, null, start, end, title,
                        name, RelationBasis.PLAN_AI);
            }
            return new PlanRelation(kind, targetType,
                    targetType == RelationTargetType.ROUTINE ? targetId : null,
                    targetType == RelationTargetType.ROUTINE ? sourceDate : null,
                    targetType == RelationTargetType.COMMITMENT ? targetId : null,
                    targetType == RelationTargetType.ASSIGNMENT ? targetId : null,
                    targetType == RelationTargetType.ITEM ? targetId : null,
                    start, end, title, label, RelationBasis.PLAN_AI);
        }
    }

    /** 정규화 결과. items와 evidence는 같은 순서·같은 길이다. */
    public record Normalized(List<ProposalItem> items, List<PlanItemEvidence> evidence, PlanStrategy strategy,
                             List<ProposalAdjustment> adjustments, List<PlanStrategy.ExistingDecision> existingDecisions,
                             int unknownRefs) {
    }

    /**
     * @param deadlineFacts 인용 번호 → 수업·과제 마감 사실(프롬프트를 만들면서 모은 것)
     * @param existing      [이 기간에 이미 있는 일정]에 실린 항목(인용 번호 → 항목)
     * @param serverUnread  서버가 아는 "읽지 못한 범위" 문장(상한·예산 때문에 싣지 못한 것)
     */
    public static Normalized normalize(PlanDraftAiResult ai, LocalDate start, LocalDate end, LocalDateTime now,
                                       List<Course> targetCourses, PlanProvenance provenance,
                                       Map<String, DeadlineFact> deadlineFacts, Map<String, ExecutionItem> existing,
                                       List<String> serverUnread, List<String> changesFromPrevious) {
        Set<Long> allowedCourseIds = targetCourses.stream().map(Course::getCourseId).collect(Collectors.toSet());
        Long soleCourseId = targetCourses.size() == 1 ? targetCourses.get(0).getCourseId() : null;
        Map<String, ProvidedSource> byRef = new HashMap<>();
        for (ProvidedSource source : provenance.providedSources()) {
            byRef.put(source.refId(), source);
        }

        List<ProposalItem> items = new ArrayList<>();
        List<PlanItemEvidence> evidence = new ArrayList<>();
        List<PlanStrategy.Deferred> operationalDeferred = new ArrayList<>();
        int totalUnknown = 0;
        for (PlanDraftAiResult.PlanDraftAiItem raw : ai.items() == null ? List.<PlanDraftAiResult.PlanDraftAiItem>of() : ai.items()) {
            if (raw == null || raw.title() == null || raw.title().isBlank()) {
                continue;
            }
            List<String> refs = new ArrayList<>();
            int unknown = 0;
            for (String ref : raw.refIds() == null ? List.<String>of() : raw.refIds()) {
                String trimmed = ref == null ? null : ref.trim();
                if (trimmed == null || trimmed.isEmpty()) {
                    continue;
                }
                if (byRef.containsKey(trimmed)) {
                    if (!refs.contains(trimmed)) {
                        refs.add(trimmed);
                    }
                } else {
                    unknown++;
                }
            }
            totalUnknown += unknown;

            String origin = normalizeOrigin(raw.origin(), refs, byRef);
            origin = practiceFromTocOnly(origin, raw.actionType(), refs, byRef);
            if (citesOnlyOperationalInfo(refs, byRef) && !ORIGIN_USER_REQUEST.equals(origin)) {
                /*
                 * 운영 안내(평가 비율·연락처·수업 규칙)만 근거로 든 항목은 요청 없이 학습 항목이 되지 않는다. 판단 기준은 제목의
                 * 단어가 아니라 분석이 붙인 구간 역할이다 — 설명과 운영 안내가 섞인 구간(역할에 CONCEPT 등이 함께 있다)은
                 * 걸리지 않는다. 버리지 않고 "미룬 범위"에 이유와 함께 남긴다.
                 */
                log.info("계획 초안: 운영 안내만 근거로 든 항목을 학습 항목으로 만들지 않는다. title={}", raw.title());
                operationalDeferred.add(new PlanStrategy.Deferred(cut(raw.title(), MAX_TEXT),
                        "운영 안내(평가·연락처·수업 규칙 등)는 계획을 판단하는 배경으로만 썼어요. 직접 정리하고 싶으면 상담에서 "
                                + "요청하면 준비 작업으로 넣어요.", null, firstSectionId(refs, byRef)));
                continue;
            }

            /*
             * (2026-11-29) 시각까지 정한 항목은 기간 마지막 날 밤에서 자정을 넘겨 이어질 수 있다("지금부터 1시까지"의 00:20) — 그 날짜는
             * 기간 다음 날이라도 받는다. 예전에는 기간 밖 날짜라 버려져 시각 없이 배치기로 넘어갔다.
             */
            boolean timed = raw.startTime() != null && !raw.startTime().isBlank();
            LocalDate scheduled = parseDateInRange(raw.scheduledDate(), start, timed ? end.plusDays(1) : end);
            /*
             * description에는 "행동 · 완료: 기준"을 그대로 둔다 — 확정 뒤 execution_items·스냅샷에 남는 것은 description
             * 뿐이라 완료 기준이 거기서 사라지면 안 된다. doneCriteria는 화면이 따로 보여 주는 복사본이다.
             */
            String[] split = splitDoneCriteria(raw.description(), raw.doneCriteria());
            String doneCriteria = split[1];
            String description = mergedDescription(raw.description(), doneCriteria);
            if (description == null) {
                description = blankToNull(raw.reason());
            }
            String itemTitle = raw.title();
            String reason = blankToNull(raw.reason());
            DoneCriteriaSource doneSource = doneCriteria == null ? null : DoneCriteriaSource.MODEL;
            String rawGoal = raw.goal();
            // 목차 제목만 있는 실습·연습문제: 그 토픽의 본문을 인용하지 않았으면 모델 문구(지어낸 문제일 수 있다)를 쓰지 않는다.
            TocTaskGuard.Replacement guard = TocTaskGuard.check(refs, byRef);
            if (guard != null) {
                log.info("계획 초안: 목차 제목만 있는 실습·연습문제 항목을 교재를 가리키는 문구로 바꾼다. title={}", raw.title());
                itemTitle = guard.title();
                doneCriteria = guard.doneCriteria();
                doneSource = DoneCriteriaSource.DEFAULT;
                description = mergedDescription(guard.description(), doneCriteria);
                reason = guard.reason();
                rawGoal = null;
                origin = null;
            }
            Long topicId = topicIdOf(refs, byRef);
            Relations relations = resolveRelations(raw, deadlineFacts, byRef, now);
            totalUnknown += relations.unknownRefs();

            /*
             * (2026-11-28) 모델이 날짜와 시각을 함께 정했으면 그 시각은 "제안"으로 싣는다. 항목은 UNSCHEDULED로 남기고
             * 배치 미리보기가 검사해 통과하면 그 시각을 쓴다. 걸리면 배치기가 옮기는데, 모델이 고른 날부터 기간 끝 사이에서다 —
             * 기간 첫날로 되돌리면 첫날에 몰리던 예전 문제가 걸린 항목에서 다시 생긴다.
             * 날짜만 있는 항목(“매일 15분”의 각 날짜)은 예전처럼 그날로 묶는다.
             */
            LocalDateTime suggestedStart = suggestedStartOf(scheduled, raw.startTime());
            boolean dateOnly = scheduled != null && suggestedStart == null;
            items.add(new ProposalItem(
                    itemTitle, description, raw.expectedMinutes(), normalizePriority(raw.priority()),
                    dateOnly ? PlacementType.DATE_ONLY : PlacementType.UNSCHEDULED,
                    null, null,
                    scheduled != null ? scheduled : start,
                    // 배치 구간 힌트일 뿐 마감이 아니다 — 마감 출처(deadlineSource)가 없으므로 확정·미리보기가 마감으로 쓰지 않는다.
                    (dateOnly || (scheduled != null && scheduled.isAfter(end)) ? scheduled : end),
                    null, null,
                    resolveItemCourseId(raw.courseId(), allowedCourseIds, soleCourseId),
                    relations.deadlineAt(), topicId, parseAction(raw.actionType()), doneCriteria,
                    doneSource, null,
                    relations.deadlineAt() == null ? null : relations.deadlineSource(),
                    suggestedStart, suggestedStart == null ? null : cut(blankToNull(raw.timeReason()), MAX_TEXT),
                    relations.list()));

            List<String> estimates = aiEstimates(raw, scheduled, relations);
            Long itemCourseId = resolveItemCourseId(raw.courseId(), allowedCourseIds, soleCourseId);
            Goal goal = goalOf(rawGoal, refs, byRef, itemCourseId, topicId);
            evidence.add(PlanItemEvidence.of(provenance.generationId(), refs, reason, estimates,
                    List.of(), unknown + relations.unknownRefs()).withOrigin(origin)
                    .withGoal(goal == null ? null : goal.text(), goal == null ? null : goal.basis()));
        }
        if (totalUnknown > 0) {
            log.warn("계획 초안: 모델이 이번 회차에 없는 인용 {}건을 냈다. generationId={}", totalUnknown,
                    provenance.generationId());
        }

        List<PlanStrategy.ExistingDecision> existingDecisions = new ArrayList<>();
        List<ProposalAdjustment> adjustments = existingDecisions(ai.existingItems(), existing, byRef, start, end,
                existingDecisions);
        PlanStrategy strategy = strategy(ai, allowedCourseIds, byRef, serverUnread, changesFromPrevious, existingDecisions);
        if (!operationalDeferred.isEmpty()) {
            List<PlanStrategy.Deferred> merged = new ArrayList<>(strategy.deferred() == null ? List.of() : strategy.deferred());
            merged.addAll(operationalDeferred);
            strategy = strategy.withDeferred(merged);
        }
        return new Normalized(items, evidence, strategy, adjustments, existingDecisions, totalUnknown);
    }

    // ===== 출처 유형·운영 안내 =====

    public static final String ORIGIN_SOURCE_TASK = "SOURCE_TASK";
    public static final String ORIGIN_AI_PRACTICE = "AI_PRACTICE";
    public static final String ORIGIN_USER_REQUEST = "USER_REQUEST";

    /**
     * 모델이 낸 출처 유형을 검증한다. SOURCE_TASK("자료 원문에 있는 과제·실습")는 이번 회차에 원문이 전달된 구간을
     * 인용했을 때만 인정하고, 아니면 AI_PRACTICE로 낮춘다 — 모델이 만든 연습이 원문 문제처럼 보이면 안 된다.
     * 값이 없거나 모르는 값이면 null(표시하지 않음)이다.
     */
    static String normalizeOrigin(String raw, List<String> refs, Map<String, ProvidedSource> byRef) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String origin = raw.trim().toUpperCase(Locale.ROOT);
        if (ORIGIN_SOURCE_TASK.equals(origin)) {
            boolean citesText = refs.stream().map(byRef::get)
                    .anyMatch(s -> s != null && s.sourceType() == ProvenanceSourceType.MATERIAL_SECTION);
            return citesText ? ORIGIN_SOURCE_TASK : ORIGIN_AI_PRACTICE;
        }
        if (ORIGIN_AI_PRACTICE.equals(origin) || ORIGIN_USER_REQUEST.equals(origin)) {
            return origin;
        }
        return null;
    }

    // ===== 학습 목표 =====

    public static final String GOAL_TOC_AI = "TOC_AI";
    public static final String GOAL_MATERIAL_AI = "MATERIAL_AI";
    public static final String GOAL_USER = "USER";
    static final int MAX_GOAL_CHARS = 60;

    record Goal(String text, String basis) {
    }

    /** 학습 항목이 교재 목차에서 왔는가(목차 제목·쪽만 확인한 항목). */
    static boolean isTocTopic(ProvidedSource s) {
        if (s == null || s.sourceType() != ProvenanceSourceType.TOPIC || s.providedValue() == null) {
            return false;
        }
        Object locator = s.providedValue().get("sourceLocator");
        return locator instanceof String l && (l.startsWith("교재 p.") || l.equals("교재 목차"));
    }

    /**
     * 목표의 근거는 서버가 정한다(모델이 고르지 않는다).
     * <ul>
     *   <li>USER: 인용한 근거 중 사용자가 확인한 목표(수락된 합의 GOAL, 사용자가 말한·고친 GOAL 기억)가 있고, 목표 문장이 그
     *       목표와 같은 내용일 때만. 모델이 바꾼 목표는 사용자 목표가 아니다.</li>
     *   <li>MATERIAL_AI: 같은 과목의 자료 구간을 인용했다(자료를 보고 AI가 정한 목표).</li>
     *   <li>TOC_AI: 같은 과목·같은 단원의 목차 항목만 인용했다(제목만 보고 추론).</li>
     * </ul>
     * 근거가 없거나 과목·단원이 항목과 다르면 목표를 버린다.
     */
    static Goal goalOf(String raw, List<String> refs, Map<String, ProvidedSource> byRef, Long itemCourseId, Long itemTopicId) {
        String text = blankToNull(raw);
        if (text == null) {
            return null;
        }
        text = text.replaceAll("\\s+", " ").strip();
        if (text.length() > MAX_GOAL_CHARS) {
            text = text.substring(0, MAX_GOAL_CHARS);
        }
        String key = goalKey(text);
        boolean material = false;
        boolean toc = false;
        for (String ref : refs) {
            ProvidedSource s = byRef.get(ref);
            if (s == null) {
                continue;
            }
            Map<String, Object> v = s.providedValue() == null ? Map.of() : s.providedValue();
            Object course = v.get("courseId");
            boolean sameCourse = itemCourseId == null || course == null || itemCourseId.equals(toLong(course));
            Object topicOfSource = v.get("topicId");
            boolean sameTopic = itemTopicId == null || topicOfSource == null || itemTopicId.equals(toLong(topicOfSource));
            if (sameCourse && sameTopic && s.sourceType() == ProvenanceSourceType.PLAN_BRIEF && "GOAL".equals(String.valueOf(v.get("kind")))
                    && (Boolean.TRUE.equals(v.get("accepted")) || "USER".equals(String.valueOf(v.get("speaker"))))
                    && sameGoal(key, v.get("text"))) {
                return new Goal(text, GOAL_USER);
            }
            if (sameCourse && sameTopic && s.sourceType() == ProvenanceSourceType.USER_CONTEXT
                    && "GOAL".equals(String.valueOf(v.get("kind")))
                    && "STATED".equals(String.valueOf(v.get("evidenceType"))) && sameGoal(key, v.get("content"))) {
                return new Goal(text, GOAL_USER);
            }
            if (s.sourceType() == ProvenanceSourceType.MATERIAL_SECTION && sameCourse) {
                material = true;
            }
            if (isTocTopic(s) && sameCourse && (itemTopicId == null || itemTopicId.equals(s.sourceId()))) {
                toc = true;
            }
        }
        return material ? new Goal(text, GOAL_MATERIAL_AI) : toc ? new Goal(text, GOAL_TOC_AI) : null;
    }

    private static String goalKey(String s) {
        return s == null ? "" : s.toLowerCase(Locale.ROOT).replaceAll("[\\s\\p{Punct}·…]+", "");
    }

    private static boolean sameGoal(String key, Object confirmed) {
        String c = goalKey(confirmed == null ? null : String.valueOf(confirmed));
        // 같은 문장이거나, 출력 목표가 확인된 목표 전체를 담을 때만(확인된 목표의 일부만 떼어 낸 것은 아니다).
        return !c.isEmpty() && !key.isEmpty() && (key.equals(c) || key.contains(c));
    }

    private static Long toLong(Object v) {
        if (v instanceof Number n) {
            return n.longValue();
        }
        try {
            return v == null ? null : Long.valueOf(String.valueOf(v));
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /**
     * 목차 항목만 인용한(자료 원문 없음) 연습·회수 항목은 AI가 만든 연습이다 — 출처 유형이 비어 있어도 그렇게 표시한다.
     * 교재 문제처럼 보이지 않게(목차만으로는 교재의 문제를 알 수 없다).
     */
    static String practiceFromTocOnly(String origin, String actionType, List<String> refs, Map<String, ProvidedSource> byRef) {
        if (origin != null) {
            return origin;
        }
        String action = actionType == null ? "" : actionType.trim().toUpperCase(Locale.ROOT);
        if (!action.equals("PRACTICE") && !action.equals("RECALL")) {
            return null;
        }
        boolean citesText = refs.stream().map(byRef::get)
                .anyMatch(s -> s != null && s.sourceType() == ProvenanceSourceType.MATERIAL_SECTION);
        boolean citesToc = refs.stream().map(byRef::get).anyMatch(PlanResultNormalizer::isTocTopic);
        return !citesText && citesToc ? ORIGIN_AI_PRACTICE : null;
    }

    /** 인용한 근거가 구간뿐이고, 그 구간의 역할이 전부 운영 안내(ADMIN, 또는 ADMIN과 SCHEDULE)뿐인가. */
    static boolean citesOnlyOperationalInfo(List<String> refs, Map<String, ProvidedSource> byRef) {
        boolean anySection = false;
        for (String ref : refs) {
            ProvidedSource s = byRef.get(ref);
            if (s == null) {
                continue;
            }
            if (s.sourceType() != ProvenanceSourceType.MATERIAL_SECTION) {
                if (s.sourceType() == ProvenanceSourceType.TOPIC) {
                    return false; // 학습 항목을 함께 근거로 들었다.
                }
                continue;
            }
            anySection = true;
            Object roles = s.providedValue() == null ? null : s.providedValue().get("roles");
            if (!(roles instanceof java.util.Collection<?> list) || list.isEmpty()) {
                return false; // 역할을 모르면 막지 않는다.
            }
            boolean hasAdmin = false;
            for (Object role : list) {
                String r = String.valueOf(role).toUpperCase(Locale.ROOT);
                if ("ADMIN".equals(r)) {
                    hasAdmin = true;
                } else if (!"SCHEDULE".equals(r)) {
                    return false; // 설명·예제·연습이 섞인 구간이다.
                }
            }
            if (!hasAdmin) {
                return false;
            }
        }
        return anySection;
    }

    private static Long firstSectionId(List<String> refs, Map<String, ProvidedSource> byRef) {
        for (String ref : refs) {
            ProvidedSource s = byRef.get(ref);
            if (s != null && s.sourceType() == ProvenanceSourceType.MATERIAL_SECTION) {
                return s.sourceId();
            }
        }
        return null;
    }

    // ===== 관계(2026-12-08, 설계 23번) =====

    /**
     * 항목 하나의 관계. deadlineAt은 앞(BEFORE) 관계 중 가장 이른 경계를 화면 호환용으로 옮긴 값이고 deadlineSource는 그 관계의 출처다.
     *
     * @param unknownRefs 이번 회차에 없는 인용 번호를 가리킨 수(근거 통계에 더한다)
     */
    record Relations(List<PlanRelation> list, LocalDateTime deadlineAt, String deadlineSource, int unknownRefs) {
        static final Relations NONE = new Relations(List.of(), null, null, 0);
    }

    /**
     * 모델이 낸 관계를 이번 회차에 실제로 준 줄로 푼다.
     *
     * <ul>
     *   <li>refId는 일정 줄(등록된 일정·다음 수업·과제)이어야 한다. 다른 줄(자료·기억)이나 없는 번호는 버린다.</li>
     *   <li>그냥 시각(at)은 그 시각을 말한 입력 줄(basisRefId)이 있을 때만 받는다 — 근거 없는 마감을 만들지 않는다(§1-3).</li>
     *   <li>앞(BEFORE) 관계인데 대상이 이미 시작했으면 버린다. 같은 대상은 한 번만, 항목당 {@link ScheduleRelationService#MAX_PER_ITEM}개.</li>
     *   <li>예전 필드 deadlineRefId가 오면 앞 관계 하나로 바꾼다. targetCompleteAt(AI의 완료 목표)은 읽지 않는다.</li>
     * </ul>
     */
    static Relations resolveRelations(PlanDraftAiResult.PlanDraftAiItem raw, Map<String, DeadlineFact> facts,
                                      Map<String, ProvidedSource> byRef, LocalDateTime now) {
        List<PlanDraftAiResult.RawRelation> rawList = new ArrayList<>();
        if (raw.relations() != null) {
            rawList.addAll(raw.relations());
        }
        String legacyRef = trimmedOrNull(raw.deadlineRefId());
        if (legacyRef != null && rawList.stream().noneMatch(r -> r != null && legacyRef.equals(trimmedOrNull(r.refId())))) {
            rawList.add(new PlanDraftAiResult.RawRelation("BEFORE", legacyRef, null, null, null));
        }
        if (rawList.isEmpty()) {
            return Relations.NONE;
        }
        Map<String, DeadlineFact> known = facts == null ? Map.of() : facts;
        List<PlanRelation> out = new ArrayList<>();
        List<String> sources = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        int unknownRefs = 0;
        for (PlanDraftAiResult.RawRelation r : rawList) {
            if (r == null) {
                continue;
            }
            RelationKind kind = parseKind(r.kind());
            if (kind == null) {
                log.info("계획 초안: 관계 종류 {}를 몰라 버린다", r.kind());
                continue;
            }
            String label = cut(blankToNull(r.label()), PlanRelation.MAX_LABEL);
            String ref = trimmedOrNull(r.refId());
            PlanRelation relation;
            String source;
            if (ref != null) {
                DeadlineFact fact = known.get(ref);
                if (fact == null) {
                    log.info("계획 초안: 관계 참조 {}가 일정·수업·과제 줄이 아니라 버린다", ref);
                    if (!byRef.containsKey(ref)) {
                        unknownRefs++;
                    }
                    continue;
                }
                relation = fact.toRelation(kind, label);
                source = fact.source();
            } else {
                LocalDateTime at = parseMinute(r.at());
                if (at == null) {
                    continue;
                }
                String basis = trimmedOrNull(r.basisRefId());
                if (basis == null || !byRef.containsKey(basis)) {
                    log.info("계획 초안: 근거 줄이 없는 시각 관계({})를 버린다. basisRefId={}", at, basis);
                    if (basis != null) {
                        unknownRefs++;
                    }
                    continue;
                }
                relation = PlanRelation.time(kind, at, label, RelationBasis.PLAN_AI);
                source = DEADLINE_TIME;
            }
            if (relation == null || relation.targetStartAt() == null) {
                continue;
            }
            if (kind == RelationKind.BEFORE && now != null && !relation.targetStartAt().isAfter(now)) {
                log.info("계획 초안: 관계 대상 {}의 시작 {}이 이미 지나 버린다", relation.targetKey(), relation.targetStartAt());
                continue;
            }
            if (!seen.add(kind + "|" + relation.targetKey())) {
                continue;
            }
            if (out.size() >= ScheduleRelationService.MAX_PER_ITEM) {
                log.info("계획 초안: 항목 '{}'의 관계가 {}개를 넘어 나머지를 버린다", raw.title(), ScheduleRelationService.MAX_PER_ITEM);
                break;
            }
            out.add(relation);
            sources.add(source);
        }
        LocalDateTime deadlineAt = null;
        String deadlineSource = null;
        for (int i = 0; i < out.size(); i++) {
            PlanRelation relation = out.get(i);
            if (relation.kind() == RelationKind.BEFORE
                    && (deadlineAt == null || relation.targetStartAt().isBefore(deadlineAt))) {
                deadlineAt = relation.targetStartAt();
                deadlineSource = sources.get(i);
            }
        }
        return new Relations(List.copyOf(out), deadlineAt, deadlineSource, unknownRefs);
    }

    /** 비었으면 앞 관계(BEFORE). 모르는 값이면 null(버린다). */
    static RelationKind parseKind(String raw) {
        String v = trimmedOrNull(raw);
        if (v == null) {
            return RelationKind.BEFORE;
        }
        return switch (v.toUpperCase(Locale.ROOT)) {
            case "BEFORE" -> RelationKind.BEFORE;
            case "AFTER" -> RelationKind.AFTER;
            default -> null;
        };
    }

    static LocalDateTime parseMinute(String raw) {
        String v = trimmedOrNull(raw);
        if (v == null) {
            return null;
        }
        try {
            return LocalDateTime.parse(v.length() > 16 ? v.substring(0, 16) : v, LOCAL_MINUTE);
        } catch (Exception e) {
            log.info("계획 초안: 관계 시각을 읽지 못했다: {}", v);
            return null;
        }
    }

    private static String trimmedOrNull(String raw) {
        if (raw == null) {
            return null;
        }
        String t = raw.trim();
        return t.isEmpty() ? null : t;
    }

    /** 인용한 학습 항목, 없으면 인용한 구간이 실린 학습 항목. 제목으로 짝짓지 않는다. */
    static Long topicIdOf(List<String> refs, Map<String, ProvidedSource> byRef) {
        for (String ref : refs) {
            ProvidedSource s = byRef.get(ref);
            if (s != null && s.sourceType() == ProvenanceSourceType.TOPIC && s.sourceId() != null) {
                return s.sourceId();
            }
        }
        for (String ref : refs) {
            ProvidedSource s = byRef.get(ref);
            if (s != null && s.sourceType() == ProvenanceSourceType.MATERIAL_SECTION && s.parentSourceId() != null) {
                return s.parentSourceId();
            }
        }
        return null;
    }

    // ===== 기존 항목 =====

    private static List<ProposalAdjustment> existingDecisions(List<PlanDraftAiResult.ExistingItemOut> outs,
                                                              Map<String, ExecutionItem> existing,
                                                              Map<String, ProvidedSource> byRef, LocalDate start,
                                                              LocalDate end,
                                                              List<PlanStrategy.ExistingDecision> decisions) {
        List<ProposalAdjustment> adjustments = new ArrayList<>();
        Set<Long> seen = new HashSet<>();
        for (PlanDraftAiResult.ExistingItemOut out : outs == null ? List.<PlanDraftAiResult.ExistingItemOut>of() : outs) {
            if (out == null || out.refId() == null) {
                continue;
            }
            ExecutionItem item = existing.get(out.refId().trim());
            if (item == null || !seen.add(item.getExecutionItemId())) {
                continue;
            }
            String action = out.action() == null ? "KEEP" : out.action().trim().toUpperCase(Locale.ROOT);
            if (item.getStatus() != ExecutionStatus.PLANNED && !"KEEP".equals(action)) {
                log.info("계획 초안: 기존 항목 #{}는 {} 상태라 조정하지 않는다", item.getExecutionItemId(), item.getStatus());
                continue;
            }
            String reason = cut(out.reason(), MAX_TEXT);
            switch (action) {
                case "REDUCE" -> {
                    if (out.expectedMinutes() == null || item.getExpectedMinutes() == null
                            || out.expectedMinutes() <= 0 || out.expectedMinutes() >= item.getExpectedMinutes()) {
                        continue;
                    }
                    adjustments.add(new ProposalAdjustment(item.getExecutionItemId(), ProposalOperation.REDUCE,
                            out.expectedMinutes(), null, null, null, null, reason));
                    decisions.add(new PlanStrategy.ExistingDecision(item.getExecutionItemId(), item.getTitle(), "REDUCE",
                            reason, out.expectedMinutes(), null));
                }
                case "MOVE" -> {
                    LocalDate to = parseDateInRange(out.toDate(), start, end);
                    if (to == null || item.getPlacementType() == PlacementType.UNSCHEDULED
                            || to.equals(item.getScheduledDate()) || to.isBefore(LocalDate.from(start))) {
                        continue;
                    }
                    adjustments.add(new ProposalAdjustment(item.getExecutionItemId(), ProposalOperation.MOVE, null,
                            null, to, null, null, reason));
                    decisions.add(new PlanStrategy.ExistingDecision(item.getExecutionItemId(), item.getTitle(), "MOVE",
                            reason, null, to));
                }
                case "DROP" -> {
                    adjustments.add(new ProposalAdjustment(item.getExecutionItemId(), ProposalOperation.DROP, null,
                            null, null, null, null, reason));
                    decisions.add(new PlanStrategy.ExistingDecision(item.getExecutionItemId(), item.getTitle(), "DROP",
                            reason, null, null));
                }
                default -> decisions.add(new PlanStrategy.ExistingDecision(item.getExecutionItemId(), item.getTitle(),
                        "KEEP", reason, null, null));
            }
        }
        return adjustments;
    }

    // ===== 전략 =====

    private static PlanStrategy strategy(PlanDraftAiResult ai, Set<Long> allowedCourseIds,
                                         Map<String, ProvidedSource> byRef, List<String> serverUnread,
                                         List<String> changesFromPrevious,
                                         List<PlanStrategy.ExistingDecision> existingDecisions) {
        PlanDraftAiResult.StrategyOut out = ai.strategy();
        String goal = out != null && blankToNull(out.goal()) != null ? cut(out.goal(), MAX_TEXT) : blankToNull(ai.goalSummary());
        List<PlanStrategy.CourseStrategy> courses = new ArrayList<>();
        if (out != null && out.courses() != null) {
            int rank = 1;
            for (PlanDraftAiResult.CourseOut c : out.courses()) {
                if (c == null || c.courseId() == null || !allowedCourseIds.contains(c.courseId())) {
                    continue;
                }
                courses.add(new PlanStrategy.CourseStrategy(c.courseId(), c.rank() != null ? c.rank() : rank,
                        cut(c.focus(), MAX_TEXT), cut(c.reason(), MAX_TEXT)));
                rank++;
            }
        }
        List<PlanStrategy.Deferred> deferred = new ArrayList<>();
        List<PlanStrategy.TopicTreatment> topics = new ArrayList<>();
        Set<Long> skipped = new HashSet<>();
        if (out != null && out.deferred() != null) {
            for (PlanDraftAiResult.DeferredOut d : out.deferred()) {
                if (d == null || blankToNull(d.title()) == null) {
                    continue;
                }
                Long topicId = null;
                Long sectionId = null;
                String topicTitle = null;
                for (String ref : d.refIds() == null ? List.<String>of() : d.refIds()) {
                    ProvidedSource s = byRef.get(ref == null ? "" : ref.trim());
                    if (s == null) {
                        continue;
                    }
                    if (s.sourceType() == ProvenanceSourceType.TOPIC && topicId == null) {
                        topicId = s.sourceId();
                        topicTitle = String.valueOf(s.providedValue().getOrDefault("title", d.title()));
                    } else if (s.sourceType() == ProvenanceSourceType.MATERIAL_SECTION && sectionId == null) {
                        sectionId = s.sourceId();
                        if (topicId == null) {
                            topicId = s.parentSourceId();
                        }
                    }
                }
                deferred.add(new PlanStrategy.Deferred(cut(d.title(), MAX_TEXT), cut(d.reason(), MAX_TEXT), topicId, sectionId));
                if (topicId != null && skipped.add(topicId)) {
                    topics.add(new PlanStrategy.TopicTreatment(topicId, Treatment.SKIP, 0, cut(d.reason(), MAX_TEXT),
                            List.of(), topicTitle != null ? topicTitle : d.title(), null));
                }
                if (deferred.size() >= MAX_LIST) {
                    break;
                }
            }
        }
        List<String> unread = new ArrayList<>(strings(out == null ? null : out.unread()));
        for (String note : serverUnread == null ? List.<String>of() : serverUnread) {
            if (note != null && !unread.contains(note)) {
                unread.add(note);
            }
        }
        List<PlanStrategy.Change> changes = new ArrayList<>();
        if (out != null && out.changes() != null) {
            for (PlanDraftAiResult.ChangeOut c : out.changes()) {
                if (c != null && blankToNull(c.what()) != null && changes.size() < MAX_LIST) {
                    changes.add(new PlanStrategy.Change(cut(c.what(), MAX_TEXT), cut(c.why(), MAX_TEXT)));
                }
            }
        }
        for (String change : changesFromPrevious == null ? List.<String>of() : changesFromPrevious) {
            boolean dup = changes.stream().anyMatch(c -> c.what().equals(change));
            if (!dup && changes.size() < MAX_LIST) {
                changes.add(new PlanStrategy.Change(change, "서버가 이전 초안의 근거 스냅샷과 비교해 확인한 변경"));
            }
        }
        List<String> questions = strings(out == null ? null : out.questions());
        if (questions.size() > 1) {
            questions = questions.subList(0, 1);
        }
        return new PlanStrategy(goal, out == null ? null : cut(out.summary(), MAX_TEXT), StrategySource.NEW, null,
                List.of(), courses, topics, List.of(),
                out == null ? null : cut(out.reach(), MAX_TEXT), strings(out == null ? null : out.keptDecisions()),
                deferred, strings(out == null ? null : out.assumptions()), questions,
                unread.size() > MAX_LIST ? new ArrayList<>(unread.subList(0, MAX_LIST)) : unread, changes,
                new ArrayList<>(existingDecisions));
    }

    // ===== 작은 도우미 =====

    /** 저장용 description. "완료:"가 없는데 doneCriteria가 있으면 붙인다(V1의 toDescription과 같은 모양). */
    static String mergedDescription(String description, String doneCriteria) {
        String desc = blankToNull(description);
        if (desc == null) {
            return doneCriteria == null ? null : "완료: " + doneCriteria;
        }
        if (doneCriteria != null && !desc.contains("완료:")) {
            return desc.trim() + " · 완료: " + doneCriteria;
        }
        return desc;
    }

    /**
     * description의 "완료:" 뒤를 완료 기준으로 나눈다. doneCriteria가 따로 오면 그것이 우선이다.
     * 상담의 [지금 같이 하는 항목] 블록도 저장된 설명에서 할 일만 떼어 낼 때 이것을 쓴다(그래서 public).
     *
     * @return [0] 완료 기준 꼬리를 뗀 설명(없으면 null), [1] 완료 기준(없으면 null)
     */
    public static String[] splitDoneCriteria(String description, String doneCriteria) {
        String done = blankToNull(doneCriteria);
        String desc = blankToNull(description);
        if (done == null && desc != null) {
            int idx = desc.indexOf("완료:");
            if (idx > 0) {
                done = blankToNull(desc.substring(idx + 3));
                String head = desc.substring(0, idx).replaceAll("[\\s·]+$", "");
                desc = blankToNull(head);
            }
        }
        return new String[]{desc, done == null ? null : cut(done, MAX_TEXT)};
    }

    static ActionType parseAction(String raw) {
        if (raw == null) {
            return null;
        }
        try {
            return ActionType.valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static List<String> aiEstimates(PlanDraftAiResult.PlanDraftAiItem raw, LocalDate scheduled, Relations relations) {
        List<String> estimates = new ArrayList<>();
        if (raw.expectedMinutes() != null) {
            estimates.add("예상 소요 시간 " + raw.expectedMinutes() + "분");
        }
        if (blankToNull(raw.priority()) != null) {
            estimates.add(switch (normalizePriority(raw.priority())) {
                case "MUST" -> "시간이 모자라도 꼭 해야 한다고 봄";
                case "OPTIONAL" -> "여유가 되면 하는 쪽으로 봄";
                default -> "보통 순위로 봄";
            });
        }
        if (scheduled != null) {
            estimates.add("이 날짜에 해야 한다고 봄: " + scheduled);
        }
        for (PlanRelation relation : relations.list()) {
            estimates.add(RelationText.line(relation)
                    + (relation.kind() == RelationKind.AFTER ? "에 해야 한다고 봄" : "에 끝내야 한다고 봄"));
        }
        if (blankToNull(raw.reflects()) != null) {
            estimates.add("이전 실행 결과에서 반영: " + cut(raw.reflects(), MAX_TEXT));
        }
        return estimates;
    }

    static List<String> strings(List<String> raw) {
        List<String> out = new ArrayList<>();
        for (String s : raw == null ? List.<String>of() : raw) {
            String v = blankToNull(s);
            if (v != null && out.size() < MAX_LIST) {
                out.add(cut(v, MAX_TEXT));
            }
        }
        return out;
    }

    static Long resolveItemCourseId(Long raw, Set<Long> allowed, Long soleCourseId) {
        if (raw != null && allowed.contains(raw)) {
            return raw;
        }
        return soleCourseId;
    }

    /**
     * 모델이 낸 날짜(이미 기간 안으로 확인된 값)와 "HH:mm"을 합친다. 시각을 읽을 수 없으면 null — 그 항목은 시각 제안 없이
     * 예전처럼 다룬다. 빈 시간·겹침·지금 시각 검사는 여기서 하지 않는다(그건 가용 시간을 아는 배치 미리보기의 일이다).
     */
    static LocalDateTime suggestedStartOf(LocalDate scheduled, String startTime) {
        if (scheduled == null || startTime == null || startTime.isBlank()) {
            return null;
        }
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("^\\s*(\\d{1,2}):(\\d{2})\\s*$").matcher(startTime);
        if (!m.matches()) {
            return null;
        }
        int h = Integer.parseInt(m.group(1));
        int min = Integer.parseInt(m.group(2));
        if (h > 23 || min > 59) {
            return null;
        }
        return scheduled.atTime(h, min);
    }

    static LocalDate parseDateInRange(String raw, LocalDate start, LocalDate end) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            LocalDate parsed = LocalDate.parse(raw.trim());
            return parsed.isBefore(start) || parsed.isAfter(end) ? null : parsed;
        } catch (Exception e) {
            return null;
        }
    }

    static String normalizePriority(String raw) {
        if (raw == null) {
            return "SHOULD";
        }
        return switch (raw.trim().toUpperCase(Locale.ROOT)) {
            case "MUST" -> "MUST";
            case "OPTIONAL" -> "OPTIONAL";
            default -> "SHOULD";
        };
    }

    static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s;
    }

    static String cut(String s, int max) {
        if (s == null) {
            return null;
        }
        String flat = s.replaceAll("\\s+", " ").trim();
        if (flat.isEmpty()) {
            return null;
        }
        return flat.length() <= max ? flat : flat.substring(0, max) + "…";
    }

    /** 인용 번호 → 원본 줄. 정규화 밖(요약 등)에서도 쓴다. */
    public static Map<String, ProvidedSource> byRef(PlanProvenance provenance) {
        Map<String, ProvidedSource> map = new LinkedHashMap<>();
        for (ProvidedSource s : provenance.providedSources()) {
            map.put(s.refId(), s);
        }
        return map;
    }
}
