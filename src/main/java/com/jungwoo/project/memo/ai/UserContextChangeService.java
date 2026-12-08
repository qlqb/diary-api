package com.jungwoo.project.memo.ai;

import com.jungwoo.project.memo.ai.domain.FactKind;
import com.jungwoo.project.memo.ai.domain.UserContext;
import com.jungwoo.project.memo.ai.domain.UserContextChange;
import com.jungwoo.project.memo.ai.domain.UserContextStatus;
import com.jungwoo.project.memo.ai.dto.UserContextResponse;
import com.jungwoo.project.memo.common.exception.ConflictException;
import com.jungwoo.project.memo.common.exception.ErrorCode;
import com.jungwoo.project.memo.common.exception.NotFoundException;
import com.jungwoo.project.memo.course.CourseMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;

/**
 * 기억 변경 이력 보기와 되살리기(설계 22번 §7).
 *
 * <p>기억의 교체·보관·기간 붙임은 승인 없이 일어난다(상담 턴, 백그라운드 정리, 기억 화면). 대신 <b>있던 기억이 바뀐 일</b>은 이력에
 * 남고, 사용자가 화면에서 보고 되살릴 수 있다.
 *
 * <p>되살릴 수 있는 것은 그 기억의 마지막 변경뿐이다.
 * <ol>
 *   <li>아직 되돌리지 않았다.</li>
 *   <li>이 변경 뒤에 같은 기억(옛 행·새 행)을 건드린 이력이 없다(되돌린 것 포함).</li>
 *   <li>두 행의 지금 판이 이 변경 직후의 판과 같다 — 이력에 남지 않는 변경(다시 말함·확인·사진 단원)도 판을 올리므로, 그 뒤에
 *       사용자가 다시 말하거나 확인한 기억을 되돌려 지우지 않는다.</li>
 *   <li>되살린 뒤에도 불변 조건이 지켜진다: 같은 문장·같은 범위의 살아 있는 기억이 없고, 같은 과목·종류·시험 이름의 현재 진도·시험
 *       범위가 없고, 같은 내용이 "다시 기억하지 않기"로 막혀 있지 않다.</li>
 * </ol>
 * 앞의 변경까지 차례로 되돌리지는 않는다 — 앞의 상태가 필요하면 그 말을 다시 하면 된다. 행은 어떤 경우에도 지우지 않는다.
 *
 * <p>한 새 기억이 생기며 여러 기억을 함께 바꿨으면(같은 턴의 진도 현재 값 대체 + replaces, 고치기 + 다른 현재 값) 그 교체들은 한
 * 묶음이다. 어느 줄을 되살려도 묶음 전체를 되살리고 새 기억을 보관한다 — 하나만 되살리면 새 기억이 남아 현재 값이 둘이 되거나
 * 아무것도 되살릴 수 없다({@link #group}).
 *
 * <p>화면의 [되살리기] 버튼({@link ChangeView#restorable()})과 되살리기({@link #restore})는 같은 검사({@link #blocker})를 쓴다.
 * 되살리기는 사용자 → 과목 → 기억 순으로 잠근 뒤 다시 읽고 검사한다(다른 기억 변경과 같은 줄).
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class UserContextChangeService {

    static final int DEFAULT_DAYS = 14;
    static final int MAX_DAYS = 90;
    static final int DEFAULT_LIMIT = 50;
    static final int MAX_LIMIT = 100;

    /** 되살릴 수 없는 이유(409 details.reason, 로그). */
    static final String UNDONE = "UNDONE";
    static final String CHANGED_SINCE = "CHANGED_SINCE";
    static final String LATER_CHANGE = "LATER_CHANGE";
    static final String DUPLICATE = "DUPLICATE";
    static final String CURRENT_EXISTS = "CURRENT_EXISTS";
    static final String WITHDRAWN_BLOCK = "WITHDRAWN_BLOCK";
    static final String UNSUPPORTED = "UNSUPPORTED";

    private final UserContextChangeMapper changeMapper;
    private final UserContextMapper userContextMapper;
    private final CourseMapper courseMapper;

    /** 학습 이벤트(설계 20번). 없으면(단위 테스트) 이벤트 없이 바꾼다. */
    @Autowired(required = false)
    private com.jungwoo.project.memo.learning.events.MemoryEventRecorder memoryEvents;

    void setMemoryEvents(com.jungwoo.project.memo.learning.events.MemoryEventRecorder memoryEvents) {
        this.memoryEvents = memoryEvents;
    }

    /**
     * 이력 한 줄(기억 화면의 "최근 바뀐 기억", 22번 §12).
     *
     * @param contextId    상태·기간이 바뀐 기억(교체면 옛 기억)
     * @param status       그 기억의 지금 상태
     * @param newContextId 교체한 새 기억(REPLACED). 그 밖에는 null
     * @param newCreated   새 기억이 이 변경으로 생겼나 — 되살리면 새 기억도 보관한다(같은 턴의 다른 교체가 그 새 기억을 쓰면 남긴다)
     * @param reason       정리는 AI가 쓴 한 문장, 거두기는 사용자 인용
     * @param restorable   지금 되살릴 수 있나
     */
    public record ChangeView(Long changeId, String action, String actor, LocalDateTime createdAt,
                             LocalDateTime undoneAt, Long contextId, String content, UserContextStatus status,
                             Long courseId, String courseTitle, Long newContextId, String newContent,
                             UserContextStatus newStatus, boolean newCreated, LocalDate prevScopeStart,
                             LocalDate prevScopeEnd, LocalDate newScopeStart, LocalDate newScopeEnd, String reason,
                             Long runId, boolean restorable) {
    }

    /**
     * 되살린 결과.
     *
     * @param context           되살린 기억(지금 상태) — 누른 변경의 기억
     * @param archivedContextId 함께 보관한 새 기억(교체를 되돌렸을 때). 없으면 null
     * @param undoneChangeIds   함께 되돌린 변경(누른 것 포함, 번호순). 묶음이면 여럿이다
     */
    public record Restored(Long changeId, UserContextResponse context, Long archivedContextId,
                           List<Long> undoneChangeIds) {
    }

    /** 최근 바뀐 기억(새것부터). days 기본 14·최대 90, limit 기본 50·최대 100. */
    @Transactional(readOnly = true)
    public List<ChangeView> recentChanges(Long userId, Integer days, Integer limit) {
        int d = clamp(days, DEFAULT_DAYS, MAX_DAYS);
        int n = clamp(limit, DEFAULT_LIMIT, MAX_LIMIT);
        List<UserContextChange> changes = changeMapper.findRecentByUserId(userId, LocalDateTime.now().minusDays(d), n);
        if (changes == null || changes.isEmpty()) {
            return List.of();
        }
        Set<Long> ids = new TreeSet<>();
        for (UserContextChange c : changes) {
            ids.add(c.getContextId());
            if (c.getNewContextId() != null) {
                ids.add(c.getNewContextId());
            }
        }
        Map<Long, UserContext> rows = new HashMap<>();
        for (UserContext row : userContextMapper.findByIdsAndUserId(userId, ids)) {
            rows.put(row.getContextId(), row);
        }
        Map<Long, String> titles = UserContextService.courseTitles(courseMapper, userId);
        Map<Long, List<UserContextChange>> groups = new HashMap<>();
        List<ChangeView> out = new ArrayList<>();
        for (UserContextChange c : changes) {
            List<UserContextChange> group = group(userId, c, groups);
            boolean restorable = blocker(userId, group, withRows(userId, group, rows)) == null;
            UserContext old = rows.get(c.getContextId());
            UserContext next = c.getNewContextId() == null ? null : rows.get(c.getNewContextId());
            out.add(new ChangeView(c.getChangeId(), c.getAction(), c.getActor(), c.getCreatedAt(), c.getUndoneAt(),
                    c.getContextId(), old == null ? null : old.getContent(), old == null ? null : old.getStatus(),
                    old == null ? null : old.getCourseId(),
                    old == null || old.getCourseId() == null ? null : titles.get(old.getCourseId()),
                    c.getNewContextId(), next == null ? null : next.getContent(), next == null ? null : next.getStatus(),
                    c.isNewCreated(), c.getPrevScopeStart(), c.getPrevScopeEnd(), c.getNewScopeStart(),
                    c.getNewScopeEnd(), c.getReason(), c.getRunId(), restorable));
        }
        return out;
    }

    /**
     * 되살리기(22번 §7). 교체면 옛 기억을 이전 상태로 되살리고, 새 기억이 이 교체로 생겼으면 보관한다. 보관·철회면 이전 상태로,
     * 기간 붙임이면 이전 기간으로. 묶음({@link #group})이면 묶음 전체를 함께. 되살릴 수 없으면 409(E409_056, details.reason)이고
     * 아무것도 바꾸지 않는다.
     */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Restored restore(Long userId, Long changeId) {
        userContextMapper.lockUser(userId);
        UserContextChange change = changeMapper.findByIdAndUserIdForUpdate(changeId, userId);
        if (change == null) {
            throw new NotFoundException(ErrorCode.CONTEXT_CHANGE_NOT_FOUND);
        }
        List<UserContextChange> group = group(userId, change, null);
        TreeSet<Long> courses = new TreeSet<>();
        for (UserContext row : userContextMapper.findByIdsAndUserId(userId, idsOf(group))) {
            if (row.getCourseId() != null) {
                courses.add(row.getCourseId());
            }
        }
        // 과목 id 순으로 잠근 뒤 다시 읽는다(사진 단원 재지정은 과목 잠금만 잡고 판을 올린다).
        courses.forEach(c -> courseMapper.findByIdAndUserIdForUpdate(c, userId));
        Map<Long, UserContext> rows = withRows(userId, group, new HashMap<>());
        String blocked = blocker(userId, group, rows);
        if (blocked != null) {
            log.info("기억 되살리기 거절: userId={}, changeId={}, reason={}", userId, changeId, blocked);
            throw new ConflictException(ErrorCode.CONTEXT_RESTORE_UNAVAILABLE, Map.of("reason", blocked));
        }

        UserContext next = sharedNew(group, rows);
        Long archived = null;
        if (archivesNew(group, next)) {
            if (userContextMapper.updateStatusIfVersion(next.getContextId(), userId, UserContextStatus.ARCHIVED,
                    next.getVersion()) == 0) {
                throw restoreConflict(CHANGED_SINCE);
            }
            archived = next.getContextId();
        }
        LocalDateTime now = LocalDateTime.now();
        List<Long> undone = new ArrayList<>();
        for (UserContextChange c : group) {
            UserContext old = rows.get(c.getContextId());
            if (UserContextChange.SCOPED.equals(c.getAction())) {
                if (userContextMapper.updateScopeIfVersion(old.getContextId(), userId, c.getPrevScopeStart(),
                        c.getPrevScopeEnd(), old.getVersion()) == 0) {
                    throw restoreConflict(CHANGED_SINCE);
                }
            } else {
                if (userContextMapper.restoreStatus(old.getContextId(), userId,
                        UserContextStatus.valueOf(c.getPrevStatus()), old.getVersion()) == 0) {
                    throw restoreConflict(CHANGED_SINCE);
                }
                if (archived != null && memoryEvents != null && old.getFactKind() == FactKind.RESOLVED) {
                    // 고치기로 새 해결 행에 옮겼던 막힘 연결을 되살린 해결 행으로 돌린다(연결이 없으면 아무 일도 없다).
                    memoryEvents.resolverReplaced(userId, archived, old.getContextId());
                }
            }
            if (changeMapper.markUndone(c.getChangeId(), userId, now) == 0) {
                throw restoreConflict(UNDONE);
            }
            undone.add(c.getChangeId());
        }
        if (memoryEvents != null) {
            courses.forEach(c -> memoryEvents.syncCourse(userId, c));
        }
        UserContext old = rows.get(change.getContextId());
        UserContext after = userContextMapper.findByIdAndUserId(old.getContextId(), userId);
        log.info("기억 되살리기: userId={}, changeId={}, action={}, contextId={}, archived={}, undone={}", userId,
                changeId, change.getAction(), old.getContextId(), archived, undone);
        return new Restored(changeId,
                UserContextService.toResponse(after == null ? old : after,
                        UserContextService.courseTitles(courseMapper, userId)),
                archived, undone);
    }

    /**
     * 함께 되돌릴 변경들(번호순). 새 기억을 만들며 여러 기억을 바꾼 교체는 같은 새 기억을 가리키는 교체(new_created = 1)를 모두
     * 묶는다 — 새 기억은 한 턴(한 고치기)에서만 생기므로 묶음은 그 턴의 교체들이다. 이미 되돌린 것은 빼고, 누른 변경이 이미
     * 되돌린 것이면 그 하나만(UNDONE). 그 밖의 변경은 그 하나.
     *
     * @param cache 새 기억 id별 묶음(목록 화면에서 같은 묶음을 한 번만 읽는다). null이면 읽기만 한다
     */
    private List<UserContextChange> group(Long userId, UserContextChange c, Map<Long, List<UserContextChange>> cache) {
        if (!UserContextChange.REPLACED.equals(c.getAction()) || !c.isNewCreated() || c.getNewContextId() == null
                || c.getUndoneAt() != null) {
            return List.of(c);
        }
        List<UserContextChange> all = cache == null ? changeMapper.findCreatedGroup(userId, c.getNewContextId())
                : cache.computeIfAbsent(c.getNewContextId(), n -> changeMapper.findCreatedGroup(userId, n));
        List<UserContextChange> out = new ArrayList<>();
        out.add(c);
        for (UserContextChange m : all == null ? List.<UserContextChange>of() : all) {
            if (!m.getChangeId().equals(c.getChangeId()) && m.getUndoneAt() == null) {
                out.add(m);
            }
        }
        out.sort(Comparator.comparing(UserContextChange::getChangeId));
        return out;
    }

    /** 묶음이 건드린 기억 행을 known에 채운다(이미 있는 것은 다시 읽지 않는다). */
    private Map<Long, UserContext> withRows(Long userId, List<UserContextChange> group, Map<Long, UserContext> known) {
        List<Long> missing = idsOf(group).stream().filter(id -> !known.containsKey(id)).toList();
        if (!missing.isEmpty()) {
            for (UserContext row : userContextMapper.findByIdsAndUserId(userId, missing)) {
                known.put(row.getContextId(), row);
            }
        }
        return known;
    }

    /** 교체 묶음이 함께 가리키는 새 기억(교체가 아니면 null). */
    private static UserContext sharedNew(List<UserContextChange> group, Map<Long, UserContext> rows) {
        UserContextChange first = group.get(0);
        if (!UserContextChange.REPLACED.equals(first.getAction()) || first.getNewContextId() == null) {
            return null;
        }
        return rows.get(first.getNewContextId());
    }

    /**
     * 되살릴 수 없는 이유. 없으면 null. rows는 지금 읽은 행(되살리기는 잠근 뒤에 읽은 것)이다. 묶음은 모든 변경이 각각 되살릴 수 있고,
     * 묶음 밖의 뒤 변경이 없고, 다 되살린 뒤에도 불변 조건이 지켜질 때만 되살린다.
     */
    String blocker(Long userId, List<UserContextChange> group, Map<Long, UserContext> rows) {
        for (UserContextChange c : group) {
            String stale = stale(c, rows.get(c.getContextId()),
                    c.getNewContextId() == null ? null : rows.get(c.getNewContextId()));
            if (stale != null) {
                return stale;
            }
        }
        List<Long> groupIds = group.stream().map(UserContextChange::getChangeId).toList();
        if (changeMapper.countLater(userId, group.get(0).getChangeId(), idsOf(group), groupIds) > 0) {
            return LATER_CHANGE;
        }
        // 되살린 뒤의 불변 조건. 함께 되살릴 옛 기억들과 함께 보관할 새 기억은 세지 않는다(되살리면 바뀌기 전 그대로다).
        List<Long> exclude = new ArrayList<>();
        group.forEach(c -> exclude.add(c.getContextId()));
        UserContext next = sharedNew(group, rows);
        if (archivesNew(group, next)) {
            exclude.add(next.getContextId());
        }
        for (UserContextChange c : group) {
            String broken = invariant(userId, c, rows.get(c.getContextId()), exclude);
            if (broken != null) {
                return broken;
            }
        }
        return null;
    }

    /** 이 변경 하나가 이력에 적힌 그대로인가(되돌리지 않았고, 두 행의 판·상태가 변경 직후와 같다). 아니면 이유. */
    private static String stale(UserContextChange c, UserContext old, UserContext next) {
        if (c.getUndoneAt() != null) {
            return UNDONE;
        }
        String action = c.getAction();
        boolean scoped = UserContextChange.SCOPED.equals(action);
        UserContextStatus expected = switch (action == null ? "" : action) {
            case UserContextChange.REPLACED -> UserContextStatus.SUPERSEDED;
            case UserContextChange.ARCHIVED -> UserContextStatus.ARCHIVED;
            case UserContextChange.WITHDRAWN -> UserContextStatus.WITHDRAWN;
            case UserContextChange.SCOPED -> null;
            default -> UserContextStatus.ACTIVE; // 모르는 동작
        };
        if (!scoped && expected == UserContextStatus.ACTIVE) {
            return UNSUPPORTED;
        }
        if (!scoped && !"ACTIVE".equals(c.getPrevStatus()) && !"STALE".equals(c.getPrevStatus())) {
            return UNSUPPORTED;
        }
        if (old == null || c.getContextVersion() == null || !c.getContextVersion().equals(old.getVersion())) {
            return CHANGED_SINCE;
        }
        if (c.getNewContextId() != null && (next == null || c.getNewContextVersion() == null
                || !c.getNewContextVersion().equals(next.getVersion()))) {
            return CHANGED_SINCE;
        }
        if (scoped ? !UserContextService.isLive(old) : old.getStatus() != expected) {
            return CHANGED_SINCE;
        }
        return null;
    }

    /** 이 변경을 되살린 뒤에도 불변 조건이 지켜지나(겹침·현재 값·막음). exclude는 세지 않는다. 아니면 이유. */
    private String invariant(Long userId, UserContextChange c, UserContext old, List<Long> exclude) {
        boolean scoped = UserContextChange.SCOPED.equals(c.getAction());
        LocalDate start = scoped ? c.getPrevScopeStart() : old.getScopeStart();
        LocalDate end = scoped ? c.getPrevScopeEnd() : old.getScopeEnd();
        if (UserContextService.hasSameLive(userContextMapper, userId, old, start, end, exclude)) {
            return DUPLICATE;
        }
        if (scoped) {
            return null; // 같은 행이 살아 있는 채로 기간만 돌아간다
        }
        FactKind kind = old.getFactKind();
        if (kind != null && kind.singleCurrent() && old.getCourseId() != null
                && userContextMapper.findActiveAndStaleByCourse(userId, old.getCourseId()).stream()
                .anyMatch(e -> !exclude.contains(e.getContextId()) && e.getFactKind() == kind
                        && Objects.equals(e.getFactLabel(), old.getFactLabel()))) {
            return CURRENT_EXISTS;
        }
        if (withdrawnElsewhere(userId, old)) {
            return WITHDRAWN_BLOCK;
        }
        return null;
    }

    /**
     * 교체를 되돌릴 때 새 기억도 보관하나: 그 교체(묶음)로 생겼고 살아 있을 때. 그 새 기억으로 다른 기억을 바꾼 뒤 변경이 있으면
     * 묶음 밖의 뒤 변경이라 애초에 되살리지 않는다(LATER_CHANGE).
     */
    private static boolean archivesNew(List<UserContextChange> group, UserContext next) {
        UserContextChange first = group.get(0);
        return UserContextChange.REPLACED.equals(first.getAction()) && first.isNewCreated() && next != null
                && UserContextService.isLive(next);
    }

    /**
     * 같은 내용이 다른 행으로 "다시 기억하지 않기"에 막혀 있나(자기 자신은 빼고). 본문 키 없는 예전 행은 상담 저장과 같이 과목과 무관하게
     * 같은 정규화로 비교한다 — 저장이 막히는 내용은 되살리지도 않는다.
     */
    private boolean withdrawnElsewhere(Long userId, UserContext old) {
        String k = old.getContentKey();
        if (k != null) {
            int n = userContextMapper.countWithdrawnByKey(userId, old.getCourseId(), old.getTopicId(), k);
            if (old.getStatus() == UserContextStatus.WITHDRAWN) {
                n -= 1;
            }
            if (n > 0) {
                return true;
            }
        }
        String key = UserContextService.key(old.getContent());
        if (key.isEmpty()) {
            return false;
        }
        return userContextMapper.findLegacyWithdrawnByUserId(userId).stream()
                .anyMatch(w -> !w.getContextId().equals(old.getContextId())
                        && UserContextService.key(w.getContent()).equals(key));
    }

    /** 묶음이 건드린 기억(옛 것·새 것, 번호순·중복 없음). */
    private static List<Long> idsOf(List<UserContextChange> group) {
        TreeSet<Long> ids = new TreeSet<>();
        for (UserContextChange c : group) {
            ids.add(c.getContextId());
            if (c.getNewContextId() != null) {
                ids.add(c.getNewContextId());
            }
        }
        return new ArrayList<>(ids);
    }

    private static ConflictException restoreConflict(String reason) {
        return new ConflictException(ErrorCode.CONTEXT_RESTORE_UNAVAILABLE, Map.of("reason", reason));
    }

    private static int clamp(Integer value, int fallback, int max) {
        if (value == null || value < 1) {
            return fallback;
        }
        return Math.min(value, max);
    }
}
