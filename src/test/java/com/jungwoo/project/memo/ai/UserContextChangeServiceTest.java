package com.jungwoo.project.memo.ai;

import com.jungwoo.project.memo.ai.domain.ContextEvidenceType;
import com.jungwoo.project.memo.ai.domain.FactKind;
import com.jungwoo.project.memo.ai.domain.UserContext;
import com.jungwoo.project.memo.ai.domain.UserContextChange;
import com.jungwoo.project.memo.ai.domain.UserContextStatus;
import com.jungwoo.project.memo.common.exception.BusinessException;
import com.jungwoo.project.memo.common.exception.ConflictException;
import com.jungwoo.project.memo.common.exception.NotFoundException;
import com.jungwoo.project.memo.course.CourseMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 기억 되살리기(설계 22번 §7): 그 기억의 마지막 변경만, 판이 같을 때만, 되살려도 불변 조건이 지켜질 때만.
 * 화면의 [되살리기] 버튼과 되살리기는 같은 검사를 쓴다.
 */
class UserContextChangeServiceTest {

    private static final long USER = 7L;
    private static final long COURSE = 1L;

    private final UserContextChangeMapper changeMapper = mock(UserContextChangeMapper.class);
    private final UserContextMapper mapper = mock(UserContextMapper.class);
    private final CourseMapper courseMapper = mock(CourseMapper.class);
    private final UserContextChangeService service = new UserContextChangeService(changeMapper, mapper, courseMapper);

    private final List<UserContext> rows = new ArrayList<>();
    private final List<UserContextChange> changes = new ArrayList<>();

    @BeforeEach
    void setUp() {
        when(courseMapper.findByUserIdAndStatus(eq(USER), any())).thenReturn(List.of());
        when(mapper.findByIdAndUserId(any(), eq(USER))).thenAnswer(inv -> row(inv.getArgument(0)));
        when(mapper.findByIdsAndUserId(eq(USER), any())).thenAnswer(inv -> {
            Collection<Long> ids = inv.getArgument(1);
            return rows.stream().filter(r -> ids.contains(r.getContextId())).toList();
        });
        when(mapper.findActiveAndStaleByCourse(eq(USER), any())).thenAnswer(inv -> rows.stream()
                .filter(r -> Objects.equals(r.getCourseId(), inv.getArgument(1)) && UserContextService.isLive(r))
                .toList());
        when(mapper.findActiveAndStaleByUserId(eq(USER), any())).thenAnswer(inv -> rows.stream()
                .filter(UserContextService::isLive).toList());
        when(mapper.countWithdrawnByKey(eq(USER), any(), any(), any())).thenAnswer(inv -> (int) rows.stream()
                .filter(r -> r.getStatus() == UserContextStatus.WITHDRAWN
                        && Objects.equals(r.getContentKey(), inv.getArgument(3))
                        && Objects.equals(r.getCourseId(), inv.getArgument(1))).count());
        when(mapper.findLegacyWithdrawnByUserId(USER)).thenReturn(List.of());
        when(mapper.updateStatusIfVersion(any(), eq(USER), any(), any())).thenAnswer(inv -> {
            UserContext r = row(inv.getArgument(0));
            Integer expected = inv.getArgument(3);
            if (r == null || !UserContextService.isLive(r) || (expected != null && !expected.equals(r.getVersion()))) {
                return 0;
            }
            r.setStatus(inv.getArgument(2));
            r.setVersion(r.getVersion() + 1);
            return 1;
        });
        when(mapper.restoreStatus(any(), eq(USER), any(), any())).thenAnswer(inv -> {
            UserContext r = row(inv.getArgument(0));
            if (r == null || UserContextService.isLive(r) || !inv.getArgument(3).equals(r.getVersion())) {
                return 0;
            }
            r.setStatus(inv.getArgument(2));
            r.setVersion(r.getVersion() + 1);
            return 1;
        });
        when(mapper.updateScopeIfVersion(any(), eq(USER), any(), any(), any())).thenAnswer(inv -> {
            UserContext r = row(inv.getArgument(0));
            if (r == null || !UserContextService.isLive(r) || !inv.getArgument(4).equals(r.getVersion())) {
                return 0;
            }
            r.setScopeStart(inv.getArgument(2));
            r.setScopeEnd(inv.getArgument(3));
            r.setVersion(r.getVersion() + 1);
            return 1;
        });
        when(changeMapper.findByIdAndUserIdForUpdate(any(), eq(USER))).thenAnswer(inv -> change(inv.getArgument(0)));
        when(changeMapper.findRecentByUserId(eq(USER), any(), anyInt())).thenAnswer(inv -> {
            List<UserContextChange> out = new ArrayList<>(changes);
            out.sort((a, b) -> Long.compare(b.getChangeId(), a.getChangeId()));
            return out;
        });
        when(changeMapper.countLater(eq(USER), any(), any(), any())).thenAnswer(inv -> {
            Long after = inv.getArgument(1);
            Collection<Long> ids = inv.getArgument(2);
            Collection<Long> group = inv.getArgument(3);
            return (int) changes.stream().filter(c -> c.getChangeId() > after && !group.contains(c.getChangeId())
                    && (ids.contains(c.getContextId()) || ids.contains(c.getNewContextId()))).count();
        });
        when(changeMapper.findCreatedGroup(eq(USER), any())).thenAnswer(inv -> changes.stream()
                .filter(c -> UserContextChange.REPLACED.equals(c.getAction()) && c.isNewCreated()
                        && Objects.equals(c.getNewContextId(), inv.getArgument(1)))
                .sorted((a, b) -> Long.compare(a.getChangeId(), b.getChangeId())).toList());
        when(changeMapper.markUndone(any(), eq(USER), any())).thenAnswer(inv -> {
            UserContextChange c = change(inv.getArgument(0));
            if (c == null || c.getUndoneAt() != null) {
                return 0;
            }
            c.setUndoneAt(inv.getArgument(2));
            return 1;
        });
    }

    @Test
    void 교체를_되살리면_옛_기억이_이전_상태로_돌아오고_이_변경으로_생긴_새_기억은_보관된다() {
        UserContext old = add(10L, "앞으로 아침엔 공부 안 해", UserContextStatus.SUPERSEDED, 2, null, null);
        UserContext next = add(11L, "앞으로 아침에도 공부해도 된다", UserContextStatus.ACTIVE, 0, null, null);
        replaced(1L, old, next, true, "ACTIVE");

        UserContextChangeService.Restored restored = service.restore(USER, 1L);

        assertThat(old.getStatus()).isEqualTo(UserContextStatus.ACTIVE);
        assertThat(next.getStatus()).isEqualTo(UserContextStatus.ARCHIVED);
        assertThat(restored.archivedContextId()).isEqualTo(11L);
        assertThat(restored.context().getContextId()).isEqualTo(10L);
        assertThat(change(1L).getUndoneAt()).isNotNull();
        verify(mapper).lockUser(USER);
    }

    @Test
    void 다시_말한_기억으로_교체된_것을_되살리면_그_기억은_그대로_둔다() {
        UserContext old = add(10L, "아침엔 공부 안 해", UserContextStatus.SUPERSEDED, 1, null, null);
        UserContext same = add(11L, "아침에도 해도 된다", UserContextStatus.ACTIVE, 3, null, null);
        replaced(1L, old, same, false, "STALE");

        UserContextChangeService.Restored restored = service.restore(USER, 1L);

        assertThat(old.getStatus()).isEqualTo(UserContextStatus.STALE);
        assertThat(same.getStatus()).isEqualTo(UserContextStatus.ACTIVE);
        assertThat(restored.archivedContextId()).isNull();
    }

    @Test
    void 한_새_기억이_둘을_바꿨으면_어느_줄을_눌러도_둘_다_되살리고_새_기억은_보관한다() {
        UserContext progress = add(10L, "Unit 4까지 나감", UserContextStatus.SUPERSEDED, 1, null, null);
        UserContext other = add(12L, "평일엔 한 시간만", UserContextStatus.SUPERSEDED, 1, null, null);
        UserContext next = add(11L, "Unit 5까지 나감, 평일엔 두 시간", UserContextStatus.ACTIVE, 0, null, null);
        replaced(1L, progress, next, true, "ACTIVE");
        replaced(2L, other, next, true, "ACTIVE");

        assertThat(service.recentChanges(USER, null, null))
                .extracting(UserContextChangeService.ChangeView::restorable).containsExactly(true, true);

        UserContextChangeService.Restored restored = service.restore(USER, 2L);

        assertThat(progress.getStatus()).isEqualTo(UserContextStatus.ACTIVE);
        assertThat(other.getStatus()).isEqualTo(UserContextStatus.ACTIVE);
        assertThat(next.getStatus()).isEqualTo(UserContextStatus.ARCHIVED);
        assertThat(restored.archivedContextId()).isEqualTo(11L);
        assertThat(restored.context().getContextId()).isEqualTo(12L);
        assertThat(restored.undoneChangeIds()).containsExactly(1L, 2L);
        assertThat(reason(() -> service.restore(USER, 1L))).isEqualTo(UserContextChangeService.UNDONE);
    }

    @Test
    void 고친_추정_진도가_함께_있던_추정_진도도_대체했으면_묶음을_되살려_고치기_전_그대로_돌아간다() {
        // 추정 진도는 서로를 대체하지 않아 둘이 함께 살아 있을 수 있다(18번). 그중 하나를 고치면 고친 진도가 둘 다 대체하고,
        // 되살리면 고치기 전처럼 둘 다 돌아온다 — 묶음의 옛 기억끼리는 현재 값 검사에서 서로 세지 않는다(바뀌기 전에 함께 있었다).
        UserContext edited = add(10L, "Unit 3까지 나감", UserContextStatus.SUPERSEDED, 1, null, null);
        UserContext twin = add(12L, "Unit 3 끝남", UserContextStatus.SUPERSEDED, 1, null, null);
        UserContext next = add(11L, "Unit 4까지 나감", UserContextStatus.ACTIVE, 0, null, null);
        for (UserContext r : List.of(edited, twin, next)) {
            r.setCourseId(COURSE);
            r.setFactKind(FactKind.PROGRESS);
        }
        edited.setEvidenceType(ContextEvidenceType.INFERRED);
        twin.setEvidenceType(ContextEvidenceType.INFERRED);
        replaced(1L, edited, next, true, "ACTIVE");
        replaced(2L, twin, next, true, "STALE");

        UserContextChangeService.Restored restored = service.restore(USER, 1L);

        assertThat(edited.getStatus()).isEqualTo(UserContextStatus.ACTIVE);
        assertThat(twin.getStatus()).isEqualTo(UserContextStatus.STALE);
        assertThat(next.getStatus()).isEqualTo(UserContextStatus.ARCHIVED);
        assertThat(restored.undoneChangeIds()).containsExactly(1L, 2L);
    }

    @Test
    void 묶음의_한_기억이라도_그_뒤에_바뀌었으면_묶음_전체를_되살리지_않는다() {
        UserContext progress = add(10L, "Unit 4까지 나감", UserContextStatus.SUPERSEDED, 1, null, null);
        UserContext other = add(12L, "평일엔 한 시간만", UserContextStatus.SUPERSEDED, 1, null, null);
        UserContext next = add(11L, "Unit 5까지 나감, 평일엔 두 시간", UserContextStatus.ACTIVE, 0, null, null);
        replaced(1L, progress, next, true, "ACTIVE");
        replaced(2L, other, next, true, "ACTIVE");
        other.setVersion(2); // 그 뒤 이력 없이 바뀌었다

        assertThat(reason(() -> service.restore(USER, 1L))).isEqualTo(UserContextChangeService.CHANGED_SINCE);
        assertThat(progress.getStatus()).isEqualTo(UserContextStatus.SUPERSEDED);
        assertThat(next.getStatus()).isEqualTo(UserContextStatus.ACTIVE);
        verify(changeMapper, never()).markUndone(any(), anyLong(), any());

        // 묶음 밖의 뒤 변경(새 기억을 다시 다른 기억의 교체에 썼다)도 막는다.
        other.setVersion(1);
        UserContext third = add(13L, "주말엔 쉬기", UserContextStatus.SUPERSEDED, 1, null, null);
        replaced(3L, third, next, false, "ACTIVE");
        assertThat(reason(() -> service.restore(USER, 2L))).isEqualTo(UserContextChangeService.LATER_CHANGE);
    }

    @Test
    void 그_뒤에_다시_말해_판이_오른_기억은_되살리지_않는다() {
        UserContext old = add(10L, "아침엔 공부 안 해", UserContextStatus.SUPERSEDED, 1, null, null);
        UserContext next = add(11L, "아침에도 해도 된다", UserContextStatus.ACTIVE, 0, null, null);
        replaced(1L, old, next, true, "ACTIVE");
        next.setVersion(1); // 같은 말을 다시 해 발화 시각이 새로워졌다(이력 없음)

        assertThat(reason(() -> service.restore(USER, 1L))).isEqualTo(UserContextChangeService.CHANGED_SINCE);
        assertThat(old.getStatus()).isEqualTo(UserContextStatus.SUPERSEDED);
        assertThat(next.getStatus()).isEqualTo(UserContextStatus.ACTIVE);
        verify(changeMapper, never()).markUndone(any(), anyLong(), any());
    }

    @Test
    void 같은_문장이라도_다른_단원의_막힘이면_겹침이_아니고_본문_키_없는_예전_행은_겹침이다() {
        UserContext old = add(10L, "연립방정식이 어려워", UserContextStatus.ARCHIVED, 1, null, null);
        old.setCourseId(COURSE);
        old.setFactKind(FactKind.DIFFICULTY);
        old.setTopicId(5L);
        archived(1L, old, "ACTIVE");
        UserContext otherTopic = add(20L, "연립방정식이 어려워", UserContextStatus.ACTIVE, 0, null, null);
        otherTopic.setCourseId(COURSE);
        otherTopic.setFactKind(FactKind.DIFFICULTY);
        otherTopic.setTopicId(6L);

        UserContextChangeService.Restored restored = service.restore(USER, 1L);
        assertThat(restored.context().getContextId()).isEqualTo(10L);
        assertThat(old.getStatus()).isEqualTo(UserContextStatus.ACTIVE);

        // 본문 키가 없던 예전 행도 같은 말이면 겹친다(상담 저장이 합치는 기준과 같다).
        UserContext gone = add(30L, "주말엔 늦잠", UserContextStatus.ARCHIVED, 1, null, null);
        archived(2L, gone, "ACTIVE");
        UserContext legacy = add(31L, "주말엔 늦잠.", UserContextStatus.ACTIVE, 0, null, null);
        legacy.setContentKey(null);

        assertThat(reason(() -> service.restore(USER, 2L))).isEqualTo(UserContextChangeService.DUPLICATE);
    }

    @Test
    void 이미_되돌린_변경은_다시_되돌리지_않는다() {
        UserContext old = add(10L, "아침엔 공부 안 해", UserContextStatus.ARCHIVED, 1, null, null);
        archived(1L, old, "ACTIVE");
        service.restore(USER, 1L);

        assertThat(reason(() -> service.restore(USER, 1L))).isEqualTo(UserContextChangeService.UNDONE);
    }

    @Test
    void 보관한_뒤_같은_말을_다시_해_새_기억이_생겼으면_겹쳐서_되살리지_않는다() {
        UserContext old = add(10L, "아침엔 공부 안 해", UserContextStatus.ARCHIVED, 1, null, null);
        archived(1L, old, "ACTIVE");
        add(20L, "아침엔 공부 안 해", UserContextStatus.ACTIVE, 0, null, null);

        assertThat(reason(() -> service.restore(USER, 1L))).isEqualTo(UserContextChangeService.DUPLICATE);
        assertThat(old.getStatus()).isEqualTo(UserContextStatus.ARCHIVED);
    }

    @Test
    void 기간이_다른_같은_문장은_겹침이_아니다() {
        UserContext old = add(10L, "아침에도 해도 된다", UserContextStatus.ARCHIVED, 1, null, null);
        archived(1L, old, "ACTIVE");
        add(20L, "아침에도 해도 된다", UserContextStatus.ACTIVE, 0, LocalDate.of(2026, 12, 7), LocalDate.of(2026, 12, 13));

        service.restore(USER, 1L);

        assertThat(old.getStatus()).isEqualTo(UserContextStatus.ACTIVE);
    }

    @Test
    void 현재_진도가_이미_있으면_옛_진도를_되살리지_않는다() {
        UserContext old = add(10L, "Unit 3까지 나감", UserContextStatus.ARCHIVED, 1, null, null);
        old.setCourseId(COURSE);
        old.setFactKind(FactKind.PROGRESS);
        archived(1L, old, "ACTIVE");
        UserContext current = add(20L, "Unit 5까지 나감", UserContextStatus.ACTIVE, 0, null, null);
        current.setCourseId(COURSE);
        current.setFactKind(FactKind.PROGRESS);

        assertThat(reason(() -> service.restore(USER, 1L))).isEqualTo(UserContextChangeService.CURRENT_EXISTS);
    }

    @Test
    void 진도_교체를_되돌리면_새_진도를_보관하고_옛_진도가_현재가_된다() {
        UserContext old = add(10L, "Unit 3까지 나감", UserContextStatus.SUPERSEDED, 1, null, null);
        old.setCourseId(COURSE);
        old.setFactKind(FactKind.PROGRESS);
        UserContext next = add(11L, "Unit 5까지 나감", UserContextStatus.ACTIVE, 0, null, null);
        next.setCourseId(COURSE);
        next.setFactKind(FactKind.PROGRESS);
        replaced(1L, old, next, true, "ACTIVE");

        service.restore(USER, 1L);

        assertThat(old.getStatus()).isEqualTo(UserContextStatus.ACTIVE);
        assertThat(next.getStatus()).isEqualTo(UserContextStatus.ARCHIVED);
    }

    @Test
    void 다시_기억하지_않기를_되돌리면_자기_자신은_막음으로_세지_않는다() {
        UserContext old = add(10L, "주말엔 공부 안 해", UserContextStatus.WITHDRAWN, 1, null, null);
        changes.add(UserContextChange.builder().changeId(1L).userId(USER).contextId(10L)
                .action(UserContextChange.WITHDRAWN).actor(UserContextChange.ACTOR_USER).prevStatus("ACTIVE")
                .contextVersion(1).build());

        service.restore(USER, 1L);

        assertThat(old.getStatus()).isEqualTo(UserContextStatus.ACTIVE);
    }

    @Test
    void 같은_내용이_다른_행으로_막혀_있으면_되살리지_않는다() {
        UserContext old = add(10L, "주말엔 공부 안 해", UserContextStatus.ARCHIVED, 1, null, null);
        archived(1L, old, "ACTIVE");
        add(30L, "주말엔 공부 안 해", UserContextStatus.WITHDRAWN, 1, null, null);

        assertThat(reason(() -> service.restore(USER, 1L))).isEqualTo(UserContextChangeService.WITHDRAWN_BLOCK);
    }

    @Test
    void 기간_붙임을_되돌리면_이전_기간으로_돌아간다() {
        LocalDate start = LocalDate.of(2026, 12, 7);
        LocalDate end = LocalDate.of(2026, 12, 13);
        UserContext row = add(10L, "아침에도 해도 된다", UserContextStatus.ACTIVE, 4, start, end);
        changes.add(UserContextChange.builder().changeId(1L).userId(USER).contextId(10L)
                .action(UserContextChange.SCOPED).actor(UserContextChange.ACTOR_CLEANUP).prevStatus("ACTIVE")
                .prevScopeStart(null).prevScopeEnd(null).newScopeStart(start).newScopeEnd(end)
                .contextVersion(4).runId(5L).reason("이번 주 얘기였다").build());

        service.restore(USER, 1L);

        assertThat(row.getScopeStart()).isNull();
        assertThat(row.getScopeEnd()).isNull();
        assertThat(row.getStatus()).isEqualTo(UserContextStatus.ACTIVE);
    }

    @Test
    void 없는_번호나_남의_이력은_404() {
        assertThatThrownBy(() -> service.restore(USER, 999L)).isInstanceOf(NotFoundException.class);
    }

    @Test
    void 목록은_마지막_변경만_되살릴_수_있다고_보인다() {
        UserContext first = add(10L, "아침엔 공부 안 해", UserContextStatus.SUPERSEDED, 1, null, null);
        UserContext second = add(11L, "아침에도 해도 된다", UserContextStatus.SUPERSEDED, 1, null, null);
        UserContext third = add(12L, "아침엔 가볍게만", UserContextStatus.ACTIVE, 0, null, null);
        replaced(1L, first, second, true, "ACTIVE");
        second.setVersion(1);
        replaced(2L, second, third, true, "ACTIVE");
        // first의 교체 직후 판은 0이었다고 적어 둔다(그 뒤 second가 다시 바뀌어 판이 다르다).
        change(1L).setNewContextVersion(0);

        List<UserContextChangeService.ChangeView> list = service.recentChanges(USER, null, null);

        assertThat(list).extracting(UserContextChangeService.ChangeView::changeId).containsExactly(2L, 1L);
        assertThat(list).extracting(UserContextChangeService.ChangeView::restorable).containsExactly(true, false);
        assertThat(list.get(0).content()).isEqualTo("아침에도 해도 된다");
        assertThat(list.get(0).newContent()).isEqualTo("아침엔 가볍게만");
    }

    // ===== 픽스처 =====

    private UserContext add(Long id, String content, UserContextStatus status, int version, LocalDate start,
                            LocalDate end) {
        UserContext c = UserContext.builder().contextId(id).userId(USER).content(content)
                .contentKey(UserContextService.contentKey(content)).status(status)
                .evidenceType(ContextEvidenceType.STATED).scopeStart(start).scopeEnd(end)
                .saidAt(LocalDateTime.of(2026, 12, 1, 9, 0)).build();
        c.setVersion(version);
        rows.add(c);
        return c;
    }

    private void replaced(Long changeId, UserContext old, UserContext next, boolean created, String prevStatus) {
        changes.add(UserContextChange.builder().changeId(changeId).userId(USER).contextId(old.getContextId())
                .newContextId(next.getContextId()).newCreated(created).action(UserContextChange.REPLACED)
                .actor(UserContextChange.ACTOR_CONSULT).prevStatus(prevStatus)
                .contextVersion(old.getVersion()).newContextVersion(next.getVersion()).build());
    }

    private void archived(Long changeId, UserContext old, String prevStatus) {
        changes.add(UserContextChange.builder().changeId(changeId).userId(USER).contextId(old.getContextId())
                .action(UserContextChange.ARCHIVED).actor(UserContextChange.ACTOR_CONSULT).prevStatus(prevStatus)
                .contextVersion(old.getVersion()).reason("사용자 말: 아침 얘기는 이제 아니야").build());
    }

    private UserContext row(Long id) {
        return rows.stream().filter(r -> r.getContextId().equals(id)).findFirst().orElse(null);
    }

    private UserContextChange change(Long id) {
        return changes.stream().filter(c -> c.getChangeId().equals(id)).findFirst().orElse(null);
    }

    @SuppressWarnings("unchecked")
    private static String reason(Runnable call) {
        try {
            call.run();
        } catch (ConflictException e) {
            Object details = ((BusinessException) e).getDetails();
            return details instanceof Map<?, ?> m ? String.valueOf(m.get("reason")) : null;
        }
        throw new AssertionError("409가 나야 한다");
    }
}
