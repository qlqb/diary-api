package com.jungwoo.project.memo.ai;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.jungwoo.project.memo.ai.domain.ContextEvidenceType;
import com.jungwoo.project.memo.ai.domain.ContextSourceType;
import com.jungwoo.project.memo.ai.domain.FactKind;
import com.jungwoo.project.memo.ai.domain.MemoryCleanupRun;
import com.jungwoo.project.memo.ai.domain.UserContext;
import com.jungwoo.project.memo.ai.domain.UserContextChange;
import com.jungwoo.project.memo.ai.domain.UserContextStatus;
import com.jungwoo.project.memo.course.CourseMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * 백그라운드 기억 정리의 DB 쪽(설계 22번 §11): 실행 시작, 판정 반영, 실패 기록. 모델 호출은 {@link MemoryCleanupRunner}가 시작과 반영
 * 사이에, 트랜잭션 밖에서 한다.
 *
 * <p>상담 AI는 한 턴만 보고 기억의 칸을 정한다. 정리는 저장된 기억을 출처 대화의 앞뒤와 함께 다시 읽어 잘못 들어간 칸을 고친다 —
 * 장기 기억이 아닌 조각은 보관(ARCHIVE), 기간이 빠진 말에는 기간(SCOPE), 같은 조건을 나중에 다시 정한 말은 옛 기억을 교체(REPLACE).
 * 모르면 그대로(KEEP)다.
 *
 * <p>대상은 살아 있는 상담 자동 저장 기억 중 과목 사실이 아닌 것으로, 정리가 마지막으로 본 판과 지금 판이 다른 것이다. 사용자가 고친 것·
 * 승인한 것·확정한 것·자기평가는 건드리지 않는다.
 *
 * <p>시작과 반영은 각각 한 트랜잭션이고 둘 다 사용자 잠금이 첫 문장이다(다른 기억 변경과 같은 줄). 반영은 실행 행을 임대 토큰으로 잠가
 * 토큰이 바뀌었거나 RUNNING이 아니거나 임대 기한이 DB 시각으로 지났으면 결과를 통째로 버린다. 판정마다 읽은 판과 지금 판을 다시 비교하므로
 * 그사이 사용자가 다시 말하거나 고친 기억, 같은 실행의 앞 판정이 바꾼 기억은 건드리지 않는다. 바꾼 것은 모두 이력(§7)에 남아 사용자가
 * 되살릴 수 있고, 행은 지우지 않는다.
 */
@Slf4j
@Service
public class MemoryCleanupService {

    /** 한 실행의 대상 수(번호순). 넘치면 다음 실행이 이어서 본다. */
    static final int MAX_TARGETS = 60;
    /** 참고 목록 수(교체의 옛 기억으로만 쓴다). */
    static final int MAX_REFERENCES = 100;
    /** 출처 메시지 앞뒤로 싣는 메시지 수. */
    static final int SOURCE_BEFORE = 2;
    static final int SOURCE_AFTER = 1;

    /** 판정. */
    public static final String KEEP = "KEEP";
    public static final String ARCHIVE = "ARCHIVE";
    public static final String SCOPE = "SCOPE";
    public static final String REPLACE = "REPLACE";

    /** 대상별 결과. */
    static final String APPLIED = "APPLIED";
    static final String KEPT = "KEPT";
    static final String SKIPPED = "SKIPPED";

    /** 건너뛴 이유(decisions_json). */
    static final String NOT_TARGET = "NOT_TARGET";
    static final String SECOND_DECISION = "SECOND_DECISION";
    static final String UNKNOWN_ACTION = "UNKNOWN_ACTION";
    static final String CHANGED_SINCE = "CHANGED_SINCE";
    static final String NOT_CLEANABLE = "NOT_CLEANABLE";
    static final String ALREADY_SCOPED = "ALREADY_SCOPED";
    static final String BAD_DATES = "BAD_DATES";
    static final String DUPLICATE = "DUPLICATE";
    static final String NOT_IN_INPUT = "NOT_IN_INPUT";
    static final String SELF = "SELF";
    static final String OLD_CHANGED = "OLD_CHANGED";
    static final String NOT_LATER = "NOT_LATER";
    static final String NOT_USER_SAID = "NOT_USER_SAID";
    static final String NOT_COVERED = "NOT_COVERED";

    private static final int REASON_MAX = 300;

    private final MemoryCleanupMapper cleanupMapper;
    private final UserContextMapper userContextMapper;
    private final UserContextChangeMapper changeMapper;
    private final CourseMapper courseMapper;
    private final ObjectMapper objectMapper = new ObjectMapper();

    /** 대상의 마지막 변경 뒤 이만큼 조용해야 시작한다(대화가 이어지는 동안에는 기다린다). */
    @Value("${memory.cleanup.quiet-minutes:30}")
    int quietMinutes = 30;

    /** 실패한 뒤 이만큼 기다린다. */
    @Value("${memory.cleanup.failure-backoff-minutes:30}")
    int failureBackoffMinutes = 30;

    /** 사용자당 하루 실행 수(실패 포함). 이상치만 막는 값이다 — 아끼려고 낮추지 않는다. */
    @Value("${memory.cleanup.daily-limit:30}")
    int dailyLimit = 30;

    /** 임대. 모델 호출 제한 시간보다 길어야 한다. */
    @Value("${memory.cleanup.lease-seconds:600}")
    int leaseSeconds = 600;

    public MemoryCleanupService(MemoryCleanupMapper cleanupMapper, UserContextMapper userContextMapper,
                                UserContextChangeMapper changeMapper, CourseMapper courseMapper) {
        this.cleanupMapper = cleanupMapper;
        this.userContextMapper = userContextMapper;
        this.changeMapper = changeMapper;
        this.courseMapper = courseMapper;
    }

    /** 시작한 실행과 그때 읽은 기억(판 포함). */
    public record Snapshot(Long runId, Long leaseToken, Long userId, List<UserContext> targets,
                           List<UserContext> references, Map<Long, String> courseTitles) {

        Set<Long> targetIds() {
            Set<Long> ids = new LinkedHashSet<>();
            targets.forEach(t -> ids.add(t.getContextId()));
            return ids;
        }
    }

    /**
     * 모델의 판정 하나(검사 전). 날짜는 모델이 쓴 글자 그대로다 — 반영할 때 읽고, 읽지 못하면 건너뛴다.
     *
     * @param replaces REPLACE의 옛 기억 번호
     */
    public record Decision(Long id, String action, String scopeStart, String scopeEnd, Long replaces, String reason) {
    }

    /** 출처 대화 조각 하나. 겹치는 조각은 합쳤다. marked는 기억을 만든 메시지. */
    public record SourceBlock(String label, List<MemoryCleanupMapper.SourceLine> lines, Set<Long> marked) {
    }

    /** 출처 대화와, 대상마다 그 대상의 조각 이름. */
    public record Sources(List<SourceBlock> blocks, Map<Long, List<String>> labelsByTarget) {
    }

    /** 반영 결과. lost면 아무것도 바꾸지 않았다(임대를 잃었거나 기한이 지났다). */
    public record Applied(boolean lost, int changeCount, int keptCount, int skippedCount) {

        static final Applied LOST = new Applied(true, 0, 0, 0);
    }

    // ===== 고르기 =====

    /** 정리할 때가 된 사용자(오래 기다린 사용자부터). */
    public List<Long> dueUsers(int limit) {
        return cleanupMapper.findDueUsers(quietMinutes, failureBackoffMinutes, dailyLimit, Math.max(1, limit));
    }

    /** 임대 기한이 지난 실행을 FAILED(LEASE_EXPIRED)로 닫는다. 닫은 수. */
    public int expireLeases() {
        return cleanupMapper.expireLeases();
    }

    // ===== 시작 =====

    /**
     * 실행을 시작한다. 사용자 잠금 아래에서 열린 실행·최근 실패·오늘 실행 수·조용한 시간을 다시 보고, 대상이 있으면 RUNNING 실행 행을
     * 만든다(사용자당 열린 실행은 하나 — 고유 키). 시작할 수 없거나 대상이 없으면 null.
     */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Snapshot start(Long userId, String owner, String model) {
        userContextMapper.lockUser(userId);
        if (cleanupMapper.countOpenRuns(userId) > 0
                || cleanupMapper.countRecentFailures(userId, failureBackoffMinutes) > 0
                || cleanupMapper.countRunsToday(userId) >= dailyLimit
                || cleanupMapper.countRecentlyChangedTargets(userId, quietMinutes) > 0) {
            return null;
        }
        List<UserContext> targets = cleanupMapper.findTargets(userId, MAX_TARGETS);
        if (targets.isEmpty()) {
            return null;
        }
        Set<Long> targetIds = new TreeSet<>();
        targets.forEach(t -> targetIds.add(t.getContextId()));
        List<UserContext> references = cleanupMapper.findReferences(userId, targetIds, MAX_REFERENCES);
        MemoryCleanupRun run = MemoryCleanupRun.builder()
                .userId(userId).leaseOwner(cut(owner, 64)).candidateCount(targets.size())
                .referenceCount(references.size()).model(cut(model, 80)).build();
        cleanupMapper.insertRun(run, leaseSeconds);
        MemoryCleanupRun saved = cleanupMapper.findRun(run.getRunId(), userId);
        Long token = saved == null || saved.getLeaseToken() == null ? 0L : saved.getLeaseToken();
        return new Snapshot(run.getRunId(), token, userId, targets, references,
                UserContextService.courseTitles(courseMapper, userId));
    }

    /**
     * 대상마다 출처 대화(처음 말한 곳과 마지막으로 말한 곳의 앞뒤). 겹치는 조각은 하나로 합쳐 같은 말을 두 번 싣지 않는다. 잠금 없이
     * 읽는다 — 메시지는 바뀌지 않는다.
     */
    @Transactional(readOnly = true)
    public Sources loadSources(Snapshot snap) {
        Map<Long, List<MemoryCleanupMapper.SourceLine>> windows = new TreeMap<>();
        Map<Long, List<Long>> sourceIdsByTarget = new LinkedHashMap<>();
        for (UserContext t : snap.targets()) {
            List<Long> ids = new ArrayList<>();
            for (Long m : new Long[]{t.getFirstSourceMessageId(), t.getSourceMessageId()}) {
                if (m != null && !ids.contains(m)) {
                    ids.add(m);
                }
            }
            sourceIdsByTarget.put(t.getContextId(), ids);
            for (Long m : ids) {
                if (!windows.containsKey(m)) {
                    windows.put(m, cleanupMapper.findMessagesAround(snap.userId(), m, SOURCE_BEFORE, SOURCE_AFTER));
                }
            }
        }
        // 메시지 번호가 겹치는 조각을 합친다. 출처 번호 순으로 보므로 한 조각은 같은 대화의 바로 앞 조각과만 겹친다.
        List<TreeMap<Long, MemoryCleanupMapper.SourceLine>> merged = new ArrayList<>();
        List<Set<Long>> marks = new ArrayList<>();
        Map<Long, Integer> blockOfSource = new HashMap<>();
        for (Map.Entry<Long, List<MemoryCleanupMapper.SourceLine>> w : windows.entrySet()) {
            List<MemoryCleanupMapper.SourceLine> lines = w.getValue() == null ? List.of() : w.getValue();
            if (lines.stream().noneMatch(l -> w.getKey().equals(l.messageId()))) {
                continue; // 메시지가 없다(남의 것이거나 지워진 대화)
            }
            int found = -1;
            for (int i = 0; i < merged.size() && found < 0; i++) {
                for (MemoryCleanupMapper.SourceLine l : lines) {
                    if (merged.get(i).containsKey(l.messageId())) {
                        found = i;
                        break;
                    }
                }
            }
            if (found < 0) {
                merged.add(new TreeMap<>());
                marks.add(new TreeSet<>());
                found = merged.size() - 1;
            }
            for (MemoryCleanupMapper.SourceLine l : lines) {
                merged.get(found).put(l.messageId(), l);
            }
            marks.get(found).add(w.getKey());
            blockOfSource.put(w.getKey(), found);
        }
        // 조각 이름은 대화 순서(첫 메시지 번호)대로.
        List<Integer> order = new ArrayList<>();
        for (int i = 0; i < merged.size(); i++) {
            order.add(i);
        }
        order.sort((a, b) -> Long.compare(merged.get(a).firstKey(), merged.get(b).firstKey()));
        Map<Integer, String> labelOf = new HashMap<>();
        List<SourceBlock> blocks = new ArrayList<>();
        for (int i = 0; i < order.size(); i++) {
            int index = order.get(i);
            String label = "S" + (i + 1);
            labelOf.put(index, label);
            blocks.add(new SourceBlock(label, List.copyOf(merged.get(index).values()), Set.copyOf(marks.get(index))));
        }
        Map<Long, List<String>> labelsByTarget = new LinkedHashMap<>();
        sourceIdsByTarget.forEach((targetId, ids) -> {
            List<String> labels = new ArrayList<>();
            for (Long m : ids) {
                Integer index = blockOfSource.get(m);
                String label = index == null ? null : labelOf.get(index);
                if (label != null && !labels.contains(label)) {
                    labels.add(label);
                }
            }
            labelsByTarget.put(targetId, labels);
        });
        return new Sources(blocks, labelsByTarget);
    }

    // ===== 반영 =====

    /**
     * 판정을 반영한다(한 트랜잭션). 사용자 잠금 → 실행 행 잠금(토큰·RUNNING·임대 기한) → 판정마다 다시 검사하고 반영 → 판정을 받지 못한
     * 대상은 KEEP으로 본다 → 실행을 닫는다. 임대를 잃었으면 아무것도 바꾸지 않는다.
     */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Applied apply(Snapshot snap, List<Decision> decisions) {
        Long userId = snap.userId();
        userContextMapper.lockUser(userId);
        MemoryCleanupRun run = cleanupMapper.lockRun(snap.runId(), userId);
        if (run == null || !MemoryCleanupRun.RUNNING.equals(run.getStatus())
                || !Objects.equals(run.getLeaseToken(), snap.leaseToken())) {
            log.info("기억 정리: 임대를 잃은 결과를 버린다. userId={}, runId={}", userId, snap.runId());
            return Applied.LOST;
        }
        if (!Boolean.TRUE.equals(run.getLeaseAlive())) {
            // 기한이 지났지만 아직 거두지 않은 실행 — 거둔 것과 같게 닫는다(다음 정리는 실패 뒤 대기를 지난 뒤).
            cleanupMapper.finishRun(snap.runId(), userId, snap.leaseToken(), MemoryCleanupRun.FAILED, 0, null,
                    "LEASE_EXPIRED", "결과가 임대 기한 뒤에 와서 버렸다");
            log.info("기억 정리: 기한이 지난 결과를 버린다. userId={}, runId={}", userId, snap.runId());
            return Applied.LOST;
        }

        Map<Long, UserContext> read = new HashMap<>();
        snap.references().forEach(r -> read.put(r.getContextId(), r));
        snap.targets().forEach(t -> read.put(t.getContextId(), t));
        Set<Long> targetIds = snap.targetIds();
        Set<Long> decided = new HashSet<>();
        List<Map<String, Object>> results = new ArrayList<>();
        int changes = 0;
        int kept = 0;
        int skipped = 0;
        for (Decision d : decisions == null ? List.<Decision>of() : decisions) {
            if (d == null) {
                continue;
            }
            Outcome outcome = decide(userId, snap.runId(), d, read, targetIds, decided);
            results.add(entry(d, outcome, false));
            switch (outcome.result()) {
                case APPLIED -> changes++;
                case KEPT -> kept++;
                default -> skipped++;
            }
        }
        for (UserContext t : snap.targets()) {
            if (decided.contains(t.getContextId())) {
                continue;
            }
            // 모델이 판정을 빠뜨린 대상은 KEEP으로 본다.
            Decision d = new Decision(t.getContextId(), KEEP, null, null, null, null);
            decided.add(t.getContextId());
            Outcome outcome = keep(userId, t, userContextMapper.findByIdAndUserId(t.getContextId(), userId));
            results.add(entry(d, outcome, true));
            if (KEPT.equals(outcome.result())) {
                kept++;
            } else {
                skipped++;
            }
        }

        String json = toJson(results);
        if (cleanupMapper.finishRun(snap.runId(), userId, snap.leaseToken(), MemoryCleanupRun.DONE, changes, json,
                null, null) != 1) {
            // 실행 행을 잠근 채라 일어나지 않는다. 일어나면 이번 반영을 통째로 되돌린다.
            throw new IllegalStateException("기억 정리 실행을 닫지 못했다: runId=" + snap.runId());
        }
        log.info("기억 정리 반영: userId={}, runId={}, 바꿈={}, 그대로={}, 건너뜀={}", userId, snap.runId(), changes, kept,
                skipped);
        return new Applied(false, changes, kept, skipped);
    }

    /** 실패로 닫는다. 아무것도 바꾸지 않았다. 이미 닫힌(거둔) 실행이면 그대로 둔다. */
    @Transactional
    public void fail(Snapshot snap, String code, String message) {
        int n = cleanupMapper.finishRun(snap.runId(), snap.userId(), snap.leaseToken(), MemoryCleanupRun.FAILED, 0,
                null, cut(code, 40), cut(message, 500));
        if (n == 0) {
            log.info("기억 정리: 이미 닫힌 실행이다. userId={}, runId={}", snap.userId(), snap.runId());
        }
    }

    /** 판정 하나의 결과. */
    record Outcome(String result, String skip, Long changeId) {

        static Outcome applied(Long changeId) {
            return new Outcome(APPLIED, null, changeId);
        }

        static Outcome kept() {
            return new Outcome(KEPT, null, null);
        }

        static Outcome skipped(String why) {
            return new Outcome(SKIPPED, why, null);
        }
    }

    private Outcome decide(Long userId, Long runId, Decision d, Map<Long, UserContext> read, Set<Long> targetIds,
                           Set<Long> decided) {
        Long id = d.id();
        if (id == null || !targetIds.contains(id)) {
            return Outcome.skipped(NOT_TARGET);
        }
        if (!decided.add(id)) {
            return Outcome.skipped(SECOND_DECISION);
        }
        UserContext before = read.get(id);
        UserContext cur = userContextMapper.findByIdAndUserId(id, userId);
        String common = blocker(before, cur);
        if (common != null) {
            // 그사이 바깥(또는 이 실행의 앞 판정)에서 바뀐 대상은 확인 기록을 남기지 않는다 — 다음 정리가 다시 본다.
            return Outcome.skipped(common);
        }
        String action = d.action() == null ? "" : d.action().strip().toUpperCase(Locale.ROOT);
        return switch (action) {
            case KEEP -> keep(userId, before, cur);
            case ARCHIVE -> archive(userId, runId, d, before, cur);
            case SCOPE -> scope(userId, runId, d, before, cur);
            case REPLACE -> replace(userId, runId, d, read, before, cur);
            default -> invalid(userId, before, UNKNOWN_ACTION);
        };
    }

    /** 공통 조건: 읽은 판 그대로이고, 살아 있고, 상담 자동 저장이고, 과목 사실이 아니다. 어긋나면 그 이유. */
    static String blocker(UserContext before, UserContext cur) {
        if (before == null || cur == null || !Objects.equals(cur.getVersion(), before.getVersion())) {
            return CHANGED_SINCE;
        }
        if (!cleanable(cur)) {
            return NOT_CLEANABLE;
        }
        return null;
    }

    /** 정리가 건드릴 수 있는 기억인가(매퍼의 대상 조건과 같다). */
    static boolean cleanable(UserContext c) {
        FactKind kind = c.getFactKind();
        return UserContextService.isLive(c) && c.getSourceType() == ContextSourceType.CONSULT_AUTO
                && (kind == null || kind == FactKind.GOAL || kind == FactKind.PREFERENCE || kind == FactKind.CONSTRAINT
                || kind == FactKind.OTHER);
    }

    private Outcome keep(Long userId, UserContext before, UserContext cur) {
        if (cur == null || !Objects.equals(cur.getVersion(), before.getVersion())) {
            return Outcome.skipped(CHANGED_SINCE);
        }
        userContextMapper.markCleanupChecked(before.getContextId(), userId, before.getVersion());
        return Outcome.kept();
    }

    /** 잘못된 판정: 건너뛰되, 읽은 판 그대로면 그 판을 본 것으로 적는다(같은 입력으로 같은 판정을 되풀이하지 않게). */
    private Outcome invalid(Long userId, UserContext before, String why) {
        userContextMapper.markCleanupChecked(before.getContextId(), userId, before.getVersion());
        return Outcome.skipped(why);
    }

    private Outcome archive(Long userId, Long runId, Decision d, UserContext before, UserContext cur) {
        if (userContextMapper.updateStatusIfVersion(cur.getContextId(), userId, UserContextStatus.ARCHIVED,
                before.getVersion()) != 1) {
            return Outcome.skipped(CHANGED_SINCE);
        }
        UserContext after = userContextMapper.findByIdAndUserId(cur.getContextId(), userId);
        Long changeId = record(UserContextChange.builder()
                .userId(userId).contextId(cur.getContextId())
                .action(UserContextChange.ARCHIVED).actor(UserContextChange.ACTOR_CLEANUP)
                .prevStatus(UserContextService.liveStatus(cur))
                .prevScopeStart(cur.getScopeStart()).prevScopeEnd(cur.getScopeEnd())
                .newScopeStart(cur.getScopeStart()).newScopeEnd(cur.getScopeEnd())
                .contextVersion(after == null ? null : after.getVersion())
                .reason(reason(d)).runId(runId).build());
        return Outcome.applied(changeId);
    }

    private Outcome scope(Long userId, Long runId, Decision d, UserContext before, UserContext cur) {
        if (cur.getScopeStart() != null || cur.getScopeEnd() != null) {
            return invalid(userId, before, ALREADY_SCOPED);
        }
        LocalDate start;
        LocalDate end;
        try {
            start = date(d.scopeStart());
            end = date(d.scopeEnd());
        } catch (DateTimeParseException e) {
            return invalid(userId, before, BAD_DATES);
        }
        if ((start == null && end == null) || (start != null && end != null && start.isAfter(end))
                || !storable(start) || !storable(end)) {
            return invalid(userId, before, BAD_DATES);
        }
        if (UserContextService.hasSameLive(userContextMapper, userId, cur, start, end, List.of(cur.getContextId()))) {
            // 같은 기억(상담 저장이 합치는 기준)이 그 기간으로 이미 있다 — 기간을 붙이면 둘이 된다.
            return invalid(userId, before, DUPLICATE);
        }
        // 기간을 바꾸며 그 변경으로 생긴 판을 본 것으로 적는다(매퍼) — 같은 대상을 다음 정리가 다시 판정하지 않는다.
        if (userContextMapper.updateScopeIfVersion(cur.getContextId(), userId, start, end, before.getVersion()) != 1) {
            return Outcome.skipped(CHANGED_SINCE);
        }
        UserContext after = userContextMapper.findByIdAndUserId(cur.getContextId(), userId);
        Long changeId = record(UserContextChange.builder()
                .userId(userId).contextId(cur.getContextId())
                .action(UserContextChange.SCOPED).actor(UserContextChange.ACTOR_CLEANUP)
                .prevStatus(UserContextService.liveStatus(cur))
                .prevScopeStart(cur.getScopeStart()).prevScopeEnd(cur.getScopeEnd())
                .newScopeStart(start).newScopeEnd(end)
                .contextVersion(after == null ? null : after.getVersion())
                .reason(reason(d)).runId(runId).build());
        return Outcome.applied(changeId);
    }

    /**
     * 대상 C가 옛 기억 O를 교체한다. O는 이번 입력(대상·참고 목록)에 있어야 하고, 둘 다 공통 조건을 만족하고, C가 더 늦은 말이고, O가
     * 사용자의 말이면 C도 사용자의 말이고, C의 범위가 O의 범위를 다 덮어야 한다(22번 §5). C는 이미 있던 기억이라 되돌려도 C는 남는다.
     */
    private Outcome replace(Long userId, Long runId, Decision d, Map<Long, UserContext> read, UserContext before,
                            UserContext cur) {
        Long oldId = d.replaces();
        if (oldId == null || !read.containsKey(oldId)) {
            return invalid(userId, before, NOT_IN_INPUT);
        }
        if (oldId.equals(cur.getContextId())) {
            return invalid(userId, before, SELF);
        }
        UserContext oldBefore = read.get(oldId);
        UserContext old = userContextMapper.findByIdAndUserId(oldId, userId);
        if (blocker(oldBefore, old) != null) {
            // 옛 기억이 그사이(이 실행의 앞 판정 포함) 바뀌었거나 정리할 수 없는 기억이다.
            return invalid(userId, before, OLD_CHANGED);
        }
        if (!UserContextService.isLater(UserContextService.saidAtOf(cur), cur.getSourceMessageId(), old)) {
            return invalid(userId, before, NOT_LATER);
        }
        if (userSaid(old) && !userSaid(cur)) {
            return invalid(userId, before, NOT_USER_SAID);
        }
        if (!UserContextService.covers(cur.getScopeStart(), cur.getScopeEnd(), cur.getCourseId(),
                old.getScopeStart(), old.getScopeEnd(), old.getCourseId())) {
            return invalid(userId, before, NOT_COVERED);
        }
        if (userContextMapper.updateStatusIfVersion(oldId, userId, UserContextStatus.SUPERSEDED,
                oldBefore.getVersion()) != 1) {
            return invalid(userId, before, OLD_CHANGED);
        }
        UserContext oldAfter = userContextMapper.findByIdAndUserId(oldId, userId);
        Long changeId = record(UserContextChange.builder()
                .userId(userId).contextId(oldId).newContextId(cur.getContextId()).newCreated(false)
                .action(UserContextChange.REPLACED).actor(UserContextChange.ACTOR_CLEANUP)
                .prevStatus(UserContextService.liveStatus(old))
                .prevScopeStart(old.getScopeStart()).prevScopeEnd(old.getScopeEnd())
                .newScopeStart(cur.getScopeStart()).newScopeEnd(cur.getScopeEnd())
                .contextVersion(oldAfter == null ? null : oldAfter.getVersion())
                .newContextVersion(cur.getVersion())
                .reason(reason(d)).runId(runId).build());
        userContextMapper.markCleanupChecked(cur.getContextId(), userId, before.getVersion());
        return Outcome.applied(changeId);
    }

    private static boolean userSaid(UserContext c) {
        return c.getEvidenceType() == ContextEvidenceType.STATED || c.getEvidenceType() == ContextEvidenceType.SELF_REPORT;
    }

    /** DB DATE에 담기는 날짜인가(1000~9999년). 담기지 않는 날짜는 반영 전체를 실패시키지 않고 이 판정만 건너뛴다. */
    private static boolean storable(LocalDate d) {
        return d == null || (d.getYear() >= 1000 && d.getYear() <= 9999);
    }

    private static LocalDate date(String raw) {
        if (raw == null || raw.isBlank() || "null".equalsIgnoreCase(raw.strip())) {
            return null;
        }
        return LocalDate.parse(raw.strip());
    }

    private static String reason(Decision d) {
        String r = d.reason() == null ? "" : d.reason().replaceAll("\\s+", " ").strip();
        if (r.isEmpty()) {
            r = "정리";
        }
        return r.length() > REASON_MAX ? r.substring(0, REASON_MAX) : r;
    }

    private Long record(UserContextChange change) {
        changeMapper.insert(change);
        return change.getChangeId();
    }

    private static Map<String, Object> entry(Decision d, Outcome outcome, boolean defaulted) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", d.id());
        m.put("action", d.action());
        if (d.scopeStart() != null) {
            m.put("scopeStart", d.scopeStart());
        }
        if (d.scopeEnd() != null) {
            m.put("scopeEnd", d.scopeEnd());
        }
        if (d.replaces() != null) {
            m.put("replaces", d.replaces());
        }
        if (d.reason() != null) {
            m.put("reason", cut(d.reason(), 500));
        }
        m.put("result", outcome.result());
        if (outcome.skip() != null) {
            m.put("skip", outcome.skip());
        }
        if (outcome.changeId() != null) {
            m.put("changeId", outcome.changeId());
        }
        if (defaulted) {
            m.put("defaulted", true);
        }
        return m;
    }

    private String toJson(List<Map<String, Object>> results) {
        try {
            return objectMapper.writeValueAsString(Map.of("results", results));
        } catch (Exception e) {
            // 기록을 못 남겨도 반영은 그대로 한다. 이력(user_context_changes)이 원본이다.
            log.warn("기억 정리: 판정 기록을 JSON으로 만들지 못했다. {}", e.getClass().getSimpleName());
            return null;
        }
    }

    static String cut(String s, int max) {
        if (s == null) {
            return null;
        }
        return s.length() <= max ? s : s.substring(0, max);
    }
}
