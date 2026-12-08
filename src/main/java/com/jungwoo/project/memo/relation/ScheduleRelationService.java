package com.jungwoo.project.memo.relation;

import com.jungwoo.project.memo.assignment.CourseAssignmentMapper;
import com.jungwoo.project.memo.assignment.domain.AssignmentConfirmStatus;
import com.jungwoo.project.memo.assignment.domain.CourseAssignment;
import com.jungwoo.project.memo.commitment.CommitmentMapper;
import com.jungwoo.project.memo.commitment.domain.Commitment;
import com.jungwoo.project.memo.execution.ExecutionItemMapper;
import com.jungwoo.project.memo.execution.domain.ExecutionItem;
import com.jungwoo.project.memo.execution.domain.ExecutionStatus;
import com.jungwoo.project.memo.relation.domain.ScheduleRelation;
import com.jungwoo.project.memo.routine.RoutineExceptionMapper;
import com.jungwoo.project.memo.routine.RoutineReader;
import com.jungwoo.project.memo.routine.domain.Routine;
import com.jungwoo.project.memo.routine.domain.RoutineException;
import com.jungwoo.project.memo.routine.domain.RoutineExceptionType;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * 항목과 일정의 앞뒤 관계(설계 23번) — 저장하고, 대상을 지금 다시 읽고, 경계·어긋남을 계산한다.
 *
 * <p>나눔:
 * <ul>
 *   <li>관계를 거는 것은 계획 AI다(입력의 일정 줄·과제 줄·사용자 말을 가리킨다). 서버는 판단하지 않고 보관·확인만 한다.</li>
 *   <li>자동 배치(미리보기·굴러가는 배치)는 경계를 지킨다 — 지킬 자리가 없으면 "못 넣은 항목"으로 두고 이유를 단다.</li>
 *   <li>사람이 옮길 때는 막지 않는다. 어긋나면 알려만 준다(check).</li>
 * </ul>
 *
 * <p>대상은 가리키고 시각은 스냅숏으로만 둔다. 반복 일정 회차가 옮겨지면(MOVED) 새 시각을, 취소되면(SKIP) "없어짐"을 돌려준다.
 * DB 오류는 삼키지 않는다 — "대상 없음"으로 바꾸면 제약이 조용히 사라진다.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ScheduleRelationService {

    /** 항목 하나에 거는 관계 상한. 모델이 같은 말을 여러 줄에 걸어도 이 이상은 받지 않는다. */
    public static final int MAX_PER_ITEM = 4;
    static final int MAX_TITLE = 100;

    private final ScheduleRelationMapper relationMapper;
    private final RoutineReader routineReader;
    private final RoutineExceptionMapper routineExceptionMapper;
    private final CommitmentMapper commitmentMapper;
    private final CourseAssignmentMapper assignmentMapper;
    private final ExecutionItemMapper executionItemMapper;

    // ===== 저장 =====

    /**
     * 항목의 관계를 저장한다. 모양이 틀린 관계와 자기 자신을 가리키는 관계는 버리고, 같은 (앞/뒤, 대상)은 한 번만,
     * 항목당 {@link #MAX_PER_ITEM}개까지. 이미 같은 행이 있으면 건너뛴다(INSERT IGNORE) — 다시 돌려도 중복되지 않는다.
     *
     * @return 새로 저장한 행 수
     */
    @Transactional
    public int saveForItem(Long userId, Long itemId, List<PlanRelation> relations, Long planVersionId) {
        if (userId == null || itemId == null || relations == null || relations.isEmpty()) {
            return 0;
        }
        Set<String> seen = new HashSet<>();
        int saved = 0;
        for (PlanRelation relation : relations) {
            if (relation == null || !relation.wellFormed()) {
                log.warn("관계 저장: 모양이 맞지 않아 버림. itemId={}, relation={}", itemId, relation);
                continue;
            }
            if (relation.targetType() == RelationTargetType.ITEM && itemId.equals(relation.executionItemId())) {
                log.warn("관계 저장: 자기 자신을 가리켜 버림. itemId={}", itemId);
                continue;
            }
            if (!seen.add(relation.kind() + "|" + relation.targetKey())) {
                continue;
            }
            if (seen.size() > MAX_PER_ITEM) {
                log.warn("관계 저장: 항목당 {}개를 넘어 나머지를 버림. itemId={}", MAX_PER_ITEM, itemId);
                break;
            }
            saved += relationMapper.insertIgnore(ScheduleRelation.of(userId, itemId, trimmed(relation), planVersionId));
        }
        return saved;
    }

    /** 한 항목의 관계를 새 항목으로 복사한다(일부 수행 뒤 남은 분량은 여전히 같은 시험 전에 끝나야 한다). */
    @Transactional
    public int copy(Long userId, Long fromItemId, Long toItemId) {
        if (userId == null || fromItemId == null || toItemId == null || fromItemId.equals(toItemId)) {
            return 0;
        }
        return relationMapper.copyToItem(userId, fromItemId, toItemId);
    }

    // ===== 읽기 =====

    /** 항목들의 저장된 관계(스냅숏 그대로). 관계가 없는 항목은 맵에 없다. */
    // 읽기 메서드에는 @Transactional을 두지 않는다. 부르는 쪽(상담 맥락·변경 카드·옮긴 뒤 안내)은 관계를 못 읽어도 실패를 잡고
    // 그냥 가야 하는데, 트랜잭션 경계를 지나간 예외는 바깥 트랜잭션을 rollback-only로 만들어 잡아도 커밋이 실패한다.
    public Map<Long, List<PlanRelation>> findForItems(Long userId, Collection<Long> itemIds) {
        Map<Long, List<PlanRelation>> out = new LinkedHashMap<>();
        if (userId == null || itemIds == null || itemIds.isEmpty()) {
            return out;
        }
        List<Long> ids = distinct(itemIds);
        if (ids.isEmpty()) {
            return out;
        }
        for (ScheduleRelation row : relationMapper.findByItemIds(userId, ids)) {
            out.computeIfAbsent(row.getExecutionItemId(), k -> new ArrayList<>()).add(row.toPlanRelation());
        }
        return out;
    }

    /**
     * 항목들의 관계를 지금 다시 읽는다. 관계가 없는 항목은 맵에 없다. 저장된 행의 id와 [그대로 두기] 경계를 함께 붙인다(3단계) —
     * 안내(RelationIssue)가 key·알고 둠을 싣는 데 쓴다.
     */
    public Map<Long, List<ResolvedRelation>> resolveForItems(Long userId, Collection<Long> itemIds) {
        Map<Long, List<ResolvedRelation>> out = new LinkedHashMap<>();
        if (userId == null || itemIds == null || itemIds.isEmpty()) {
            return out;
        }
        List<Long> ids = distinct(itemIds);
        if (ids.isEmpty()) {
            return out;
        }
        List<ScheduleRelation> rows = relationMapper.findByItemIds(userId, ids);
        if (rows.isEmpty()) {
            return out;
        }
        Lookup lookup = new Lookup(userId);
        for (ScheduleRelation row : rows) {
            List<ResolvedRelation> resolved = out.computeIfAbsent(row.getExecutionItemId(), k -> new ArrayList<>());
            PlanRelation relation = row.toPlanRelation();
            if (relation.wellFormed()) {
                resolved.add(lookup.resolve(row.getExecutionItemId(), relation)
                        .stored(row.getRelationId(), row.getAcknowledgedBoundAt()));
            }
        }
        return out;
    }

    /**
     * 항목 응답의 relations(3단계): 관계마다 지금 다시 읽은 대상 시각, 그리고 그 항목의 지금 자리가 관계를 어기면 그 안내.
     * 어긋남은 시각이 있는 PLANNED 항목만 본다(끝낸·보류한 항목, 시각 없는 항목은 관계 줄만). 관계가 없는 항목은 맵에 없다.
     */
    public Map<Long, List<ItemRelationView>> viewsForItems(Long userId, Collection<ExecutionItem> items,
                                                           LocalDateTime now) {
        Map<Long, List<ItemRelationView>> out = new LinkedHashMap<>();
        if (userId == null || items == null || items.isEmpty()) {
            return out;
        }
        Map<Long, ExecutionItem> byId = new LinkedHashMap<>();
        for (ExecutionItem item : items) {
            if (item != null && item.getExecutionItemId() != null) {
                byId.putIfAbsent(item.getExecutionItemId(), item);
            }
        }
        resolveForItems(userId, byId.keySet()).forEach((itemId, list) -> {
            ExecutionItem item = byId.get(itemId);
            boolean checkable = item != null && item.getStatus() == ExecutionStatus.PLANNED
                    && item.getScheduledStartAt() != null && item.getScheduledEndAt() != null;
            List<ItemRelationView> views = new ArrayList<>(list.size());
            for (ResolvedRelation rr : list) {
                RelationIssue issue = null;
                if (checkable) {
                    List<RelationIssue> found = check(List.of(rr), item.getScheduledStartAt(), item.getScheduledEndAt(), now);
                    issue = found.isEmpty() ? null : found.get(0);
                }
                views.add(ItemRelationView.of(rr, issue, now));
            }
            out.put(itemId, views);
        });
        return out;
    }

    // ===== [그대로 두기] (3단계) =====

    /**
     * 사람이 관계를 어긴 자리를 알고 둔다. 화면이 보여 준 안내의 key("관계 id@경계")마다, 그 관계가 이 사용자·이 항목의 것이고
     * key의 경계가 지금 다시 읽은 경계와 같을 때만 적는다 — 그 사이 시험 시각이 바뀌었으면 사용자가 본 것과 달라 적지 않는다.
     * 같은 경계를 다시 어겨도 안내는 acknowledged=true로 나가고(화면은 흐린 표시만), 경계가 바뀌면 다시 알린다.
     *
     * @return 적은 key
     */
    @Transactional
    public List<String> acknowledge(Long userId, Long itemId, Collection<String> keys, LocalDateTime now) {
        if (userId == null || itemId == null || keys == null || keys.isEmpty()) {
            return List.of();
        }
        Map<Long, LocalDateTime> wanted = new LinkedHashMap<>();
        for (String key : keys) {
            RelationIssue.Key parsed = RelationIssue.parseKey(key);
            if (parsed != null && parsed.relationId() != null && parsed.bound() != null) {
                wanted.putIfAbsent(parsed.relationId(), parsed.bound());
            }
        }
        if (wanted.isEmpty()) {
            return List.of();
        }
        List<String> saved = new ArrayList<>();
        for (ResolvedRelation rr : resolveForItems(userId, List.of(itemId)).getOrDefault(itemId, List.of())) {
            LocalDateTime seen = wanted.get(rr.relationId());
            if (seen == null) {
                continue;
            }
            LocalDateTime current = rr.boundOrSnapshot();
            if (!seen.equals(current)) {
                log.info("그대로 두기: 경계가 그 사이 바뀌어 적지 않음. itemId={}, relationId={}", itemId, rr.relationId());
                continue;
            }
            if (relationMapper.acknowledge(userId, itemId, rr.relationId(), current, now) == 1) {
                saved.add(RelationIssue.keyOf(rr.relationId(), current));
            }
        }
        return saved;
    }

    /** 아직 저장되지 않은 관계(제안 payload의 것)를 지금 다시 읽는다. 모양이 틀린 관계는 뺀다. */
    public List<ResolvedRelation> resolve(Long userId, List<PlanRelation> relations) {
        if (userId == null || relations == null || relations.isEmpty()) {
            return List.of();
        }
        Lookup lookup = new Lookup(userId);
        List<ResolvedRelation> out = new ArrayList<>();
        for (PlanRelation relation : relations) {
            if (relation != null && relation.wellFormed()) {
                out.add(lookup.resolve(null, relation));
            }
        }
        return out;
    }

    /** 항목 하나를 [start, end)에 두면 관계가 어떻게 되는가. 사람이 옮긴 뒤 보여 줄 안내 — 막지 않는다. */
    public List<RelationIssue> issuesFor(Long userId, Long itemId, LocalDateTime start, LocalDateTime end,
                                         LocalDateTime now) {
        if (itemId == null || start == null || end == null) {
            return List.of();
        }
        List<ResolvedRelation> resolved = resolveForItems(userId, List.of(itemId)).getOrDefault(itemId, List.of());
        return check(resolved, start, end, now);
    }

    /**
     * 상담·재계획 맥락에 붙일 항목별 관계 메모 — "자료구조 시험(12/8 화 14:00) 전 · 12/9 수 18:00 전". 경계가 이미 지난 관계는
     * 지금 조정할 때 쓸모가 없어 뺀다. 대상이 없어진 관계는 "… — 일정이 없어졌어요"로 적는다(저장 당시 경계가 지났으면 뺀다).
     */
    public Map<Long, String> notesForItems(Long userId, Collection<Long> itemIds, LocalDateTime now) {
        Map<Long, String> notes = new LinkedHashMap<>();
        resolveForItems(userId, itemIds).forEach((itemId, list) -> {
            String note = list.stream()
                    .filter(rr -> stillMatters(rr, now))
                    .map(RelationText::line)
                    .collect(java.util.stream.Collectors.joining(" · "));
            if (!note.isEmpty()) {
                notes.put(itemId, note);
            }
        });
        return notes;
    }

    /** 경계가 아직 오지 않았는가. 없어진 대상은 저장 당시 경계로 본다. 경계를 모르면 남긴다. */
    static boolean stillMatters(ResolvedRelation rr, LocalDateTime now) {
        if (rr == null || rr.relation() == null) {
            return false;
        }
        LocalDateTime bound = rr.resolved() ? rr.bound() : rr.relation().snapshotBound();
        return bound == null || now == null || bound.isAfter(now);
    }

    // ===== 계산(정적, DB 없음) =====

    /**
     * 자동 배치가 지킬 경계. 앞(BEFORE) 관계 대상 시작 중 가장 이른 것이 "늦어도 이때까지 끝", 뒤(AFTER) 관계 대상 끝 중
     * 가장 늦은 것이 "빨라도 이때부터 시작"이다. 없어진 대상(MISSING)은 경계에서 빠진다.
     */
    public static Bounds bounds(List<ResolvedRelation> resolved) {
        LocalDateTime latestEnd = null;
        ResolvedRelation latestEndBy = null;
        LocalDateTime earliestStart = null;
        ResolvedRelation earliestStartBy = null;
        if (resolved != null) {
            for (ResolvedRelation rr : resolved) {
                LocalDateTime bound = rr == null ? null : rr.bound();
                if (bound == null) {
                    continue;
                }
                if (rr.relation().kind() == RelationKind.AFTER) {
                    if (earliestStart == null || bound.isAfter(earliestStart)) {
                        earliestStart = bound;
                        earliestStartBy = rr;
                    }
                } else if (latestEnd == null || bound.isBefore(latestEnd)) {
                    latestEnd = bound;
                    latestEndBy = rr;
                }
            }
        }
        return new Bounds(latestEnd, latestEndBy, earliestStart, earliestStartBy);
    }

    /**
     * [start, end)에 둘 때 어긋나는 관계. 이미 지난 대상(앞 관계의 대상이 지금보다 먼저 시작)은 말하지 않는다 — 시험이 끝난 뒤
     * "시험 뒤예요"는 쓸모가 없다. 없어진 대상은 저장 당시 시각이 지나지 않았을 때만 한 번 알린다.
     */
    public static List<RelationIssue> check(List<ResolvedRelation> resolved, LocalDateTime start, LocalDateTime end,
                                            LocalDateTime now) {
        if (resolved == null || resolved.isEmpty() || start == null || end == null) {
            return List.of();
        }
        List<RelationIssue> issues = new ArrayList<>();
        for (ResolvedRelation rr : resolved) {
            if (rr == null || rr.relation() == null) {
                continue;
            }
            PlanRelation relation = rr.relation();
            if (!rr.resolved()) {
                LocalDateTime snapshot = relation.snapshotBound();
                if (snapshot != null && now != null && snapshot.isBefore(now)) {
                    continue;
                }
                issues.add(issue(rr, RelationIssue.MISSING, relation.kind(), snapshot,
                        RelationText.missingMessage(relation)));
                continue;
            }
            if (relation.kind() == RelationKind.BEFORE) {
                LocalDateTime bound = rr.startAt();
                if (now != null && bound.isBefore(now)) {
                    continue;
                }
                if (end.isAfter(bound)) {
                    issues.add(issue(rr, RelationIssue.LATE, RelationKind.BEFORE, bound,
                            RelationText.lateMessage(relation, bound)));
                }
            } else {
                LocalDateTime bound = rr.endAt() != null ? rr.endAt() : rr.startAt();
                if (start.isBefore(bound)) {
                    issues.add(issue(rr, RelationIssue.EARLY, RelationKind.AFTER, bound,
                            RelationText.earlyMessage(relation, rr.startAt(), rr.endAt())));
                }
            }
        }
        return issues;
    }

    /** 안내 하나. 저장된 관계면 key와 "이 경계를 알고 뒀는가"를 붙인다(3단계 — 화면이 말풍선 대신 흐린 표시만 남긴다). */
    private static RelationIssue issue(ResolvedRelation rr, String code, RelationKind kind, LocalDateTime bound,
                                       String message) {
        Long id = rr.relationId();
        boolean acknowledged = id != null && bound != null && bound.equals(rr.acknowledgedBoundAt());
        return new RelationIssue(code, kind, rr.relation().displayName(), bound, message, id,
                id == null ? null : RelationIssue.keyOf(id, bound), acknowledged);
    }

    /**
     * 자동 배치의 경계.
     *
     * @param latestEnd       이때까지 끝나야 한다(앞 관계). 없으면 null
     * @param latestEndBy     그 경계를 만든 관계(못 넣은 이유에 이름을 쓴다)
     * @param earliestStart   이때부터 시작할 수 있다(뒤 관계). 없으면 null
     * @param earliestStartBy 그 경계를 만든 관계
     */
    public record Bounds(LocalDateTime latestEnd, ResolvedRelation latestEndBy,
                         LocalDateTime earliestStart, ResolvedRelation earliestStartBy) {
        public static final Bounds NONE = new Bounds(null, null, null, null);

        public boolean any() {
            return latestEnd != null || earliestStart != null;
        }
    }

    // ===== 대상 다시 읽기 =====

    /** 한 번의 요청 안에서 같은 대상을 여러 번 읽지 않게 묶는다. 조회는 늘 userId로 한다 — 다른 사용자의 id는 "없음"이다. */
    private final class Lookup {
        private final Long userId;
        private final Map<Long, Optional<Routine>> routines = new HashMap<>();
        private final Map<String, Optional<RoutineException>> exceptions = new HashMap<>();
        private final Map<Long, Optional<Commitment>> commitments = new HashMap<>();
        private final Map<Long, Optional<CourseAssignment>> assignments = new HashMap<>();
        private final Map<Long, Optional<ExecutionItem>> items = new HashMap<>();

        Lookup(Long userId) {
            this.userId = userId;
        }

        ResolvedRelation resolve(Long itemId, PlanRelation relation) {
            return switch (relation.targetType()) {
                case TIME -> found(itemId, relation, relation.targetStartAt(),
                        relation.targetEndAt() != null ? relation.targetEndAt() : relation.targetStartAt());
                case ROUTINE -> routine(itemId, relation);
                case COMMITMENT -> {
                    Commitment c = commitments.computeIfAbsent(relation.commitmentId(),
                            id -> Optional.ofNullable(commitmentMapper.findByIdAndUserId(id, userId))).orElse(null);
                    yield c == null || Boolean.TRUE.equals(c.getIsDeleted()) || c.getStartAt() == null
                            ? missing(itemId, relation)
                            : found(itemId, relation, c.getStartAt(), c.getEndAt() != null ? c.getEndAt() : c.getStartAt());
                }
                case ASSIGNMENT -> {
                    CourseAssignment a = assignments.computeIfAbsent(relation.assignmentId(),
                            id -> Optional.ofNullable(assignmentMapper.findByIdAndUserId(id, userId))).orElse(null);
                    LocalDateTime due = a == null ? null
                            : a.getDueAt() != null ? a.getDueAt()
                            : a.getDueDate() != null ? a.getDueDate().plusDays(1).atStartOfDay() : null;
                    boolean gone = a == null || due == null
                            || a.getConfirmStatus() == AssignmentConfirmStatus.NOT_ASSIGNMENT
                            || a.getConfirmStatus() == AssignmentConfirmStatus.DUPLICATE;
                    yield gone ? missing(itemId, relation) : found(itemId, relation, due, due);
                }
                case ITEM -> {
                    ExecutionItem e = items.computeIfAbsent(relation.executionItemId(),
                            id -> Optional.ofNullable(executionItemMapper.findByIdAndUserId(id, userId))).orElse(null);
                    boolean gone = e == null || Boolean.TRUE.equals(e.getIsDeleted())
                            || e.getStatus() == ExecutionStatus.CANCELLED
                            || e.getScheduledStartAt() == null || e.getScheduledEndAt() == null;
                    yield gone ? missing(itemId, relation)
                            : found(itemId, relation, e.getScheduledStartAt(), e.getScheduledEndAt());
                }
            };
        }

        /**
         * 반복 일정의 한 회차. 원래 날짜(sourceDate)로 예외를 찾는다: 취소(SKIP)면 없음, 옮김(MOVED)이면 옮긴 날짜·시각.
         * 예외가 없으면 원래 날짜에 그 일정이 아직 있는지(요일·유효 기간) 본다 — 반복 규칙이 바뀌어 그날이 빠졌으면 없음.
         * 시각 계산은 RoutineOccurrenceService.occurrence와 같다(끝이 시작보다 이르면 다음 날 끝).
         */
        private ResolvedRelation routine(Long itemId, PlanRelation relation) {
            Routine routine = routines.computeIfAbsent(relation.routineId(),
                    id -> Optional.ofNullable(routineReader.findOneWithWeekdays(userId, id))).orElse(null);
            if (routine == null || routine.isDeleted()) {
                return missing(itemId, relation);
            }
            LocalDate sourceDate = relation.sourceDate();
            RoutineException exception = exceptions.computeIfAbsent(relation.routineId() + "|" + sourceDate,
                    k -> Optional.ofNullable(routineExceptionMapper.findByRoutineIdAndDate(relation.routineId(), sourceDate)))
                    .orElse(null);
            if (exception != null && exception.getType() == RoutineExceptionType.SKIP) {
                return missing(itemId, relation);
            }
            if (exception != null && exception.getType() == RoutineExceptionType.MOVED && exception.getMovedDate() != null) {
                LocalTime start = exception.getMovedStartTime() != null ? exception.getMovedStartTime() : routine.getStartTime();
                LocalTime end = exception.getMovedEndTime() != null ? exception.getMovedEndTime() : routine.getEndTime();
                return occurrence(itemId, relation, exception.getMovedDate(), start, end);
            }
            boolean occurs = (routine.getEffectiveFrom() == null || !sourceDate.isBefore(routine.getEffectiveFrom()))
                    && (routine.getEffectiveUntil() == null || !sourceDate.isAfter(routine.getEffectiveUntil()))
                    && routine.getDaysOfWeek() != null && routine.getDaysOfWeek().contains(sourceDate.getDayOfWeek());
            if (!occurs) {
                return missing(itemId, relation);
            }
            return occurrence(itemId, relation, sourceDate, routine.getStartTime(), routine.getEndTime());
        }

        private ResolvedRelation occurrence(Long itemId, PlanRelation relation, LocalDate date, LocalTime start,
                                            LocalTime end) {
            if (start == null || end == null) {
                return missing(itemId, relation);
            }
            LocalDateTime startAt = LocalDateTime.of(date, start);
            LocalDateTime endAt = end.isAfter(start) ? LocalDateTime.of(date, end) : LocalDateTime.of(date.plusDays(1), end);
            return found(itemId, relation, startAt, endAt);
        }
    }

    private static ResolvedRelation found(Long itemId, PlanRelation relation, LocalDateTime start, LocalDateTime end) {
        return new ResolvedRelation(itemId, relation, RelationState.RESOLVED, start, end);
    }

    private static ResolvedRelation missing(Long itemId, PlanRelation relation) {
        return new ResolvedRelation(itemId, relation, RelationState.MISSING, null, null);
    }

    private static PlanRelation trimmed(PlanRelation r) {
        String title = r.targetTitle() == null ? null
                : r.targetTitle().length() <= MAX_TITLE ? r.targetTitle() : r.targetTitle().substring(0, MAX_TITLE);
        return new PlanRelation(r.kind(), r.targetType(), r.routineId(), r.sourceDate(), r.commitmentId(),
                r.assignmentId(), r.executionItemId(), r.targetStartAt(), r.targetEndAt(), title,
                PlanRelation.cut(r.label()), r.basis());
    }

    private static List<Long> distinct(Collection<Long> ids) {
        return ids.stream().filter(java.util.Objects::nonNull).distinct().toList();
    }
}
