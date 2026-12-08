package com.jungwoo.project.memo.ai;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jungwoo.project.memo.ai.domain.ContextEvidenceType;
import com.jungwoo.project.memo.ai.domain.ContextSourceType;
import com.jungwoo.project.memo.ai.domain.FactKind;
import com.jungwoo.project.memo.ai.domain.MemoryCleanupRun;
import com.jungwoo.project.memo.ai.domain.UserContext;
import com.jungwoo.project.memo.ai.domain.UserContextChange;
import com.jungwoo.project.memo.ai.domain.UserContextStatus;
import com.jungwoo.project.memo.course.CourseMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 백그라운드 기억 정리(설계 22번 §11)의 시작·반영 규칙. 매퍼는 메모리 위의 행으로 흉내 낸다 — 조회는 실제처럼 새 객체를 돌려주고,
 * 조건부 갱신은 판이 같을 때만 1행이다.
 */
class MemoryCleanupServiceTest {

    private static final long USER = 7L;
    private static final long COURSE = 3L;
    private static final LocalDateTime T0 = LocalDateTime.of(2026, 12, 1, 21, 0);

    private final MemoryCleanupMapper cleanupMapper = mock(MemoryCleanupMapper.class);
    private final UserContextMapper mapper = mock(UserContextMapper.class);
    private final UserContextChangeMapper changeMapper = mock(UserContextChangeMapper.class);
    private final CourseMapper courseMapper = mock(CourseMapper.class);
    private final MemoryCleanupService service = new MemoryCleanupService(cleanupMapper, mapper, changeMapper,
            courseMapper);

    private final List<UserContext> rows = new ArrayList<>();
    private final List<UserContextChange> changes = new ArrayList<>();
    private final List<Object[]> finished = new ArrayList<>();
    private MemoryCleanupRun run;
    private int openRuns;
    private int recentFailures;
    private int runsToday;
    private int recentlyChanged;

    @BeforeEach
    void setUp() {
        when(courseMapper.findByUserIdAndStatus(eq(USER), any())).thenReturn(List.of());
        when(mapper.findByIdAndUserId(any(), eq(USER))).thenAnswer(inv -> copy(row(inv.getArgument(0))));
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
        when(mapper.updateScopeIfVersion(any(), eq(USER), any(), any(), any())).thenAnswer(inv -> {
            UserContext r = row(inv.getArgument(0));
            if (r == null || !UserContextService.isLive(r) || !inv.getArgument(4).equals(r.getVersion())) {
                return 0;
            }
            r.setScopeStart(inv.getArgument(2));
            r.setScopeEnd(inv.getArgument(3));
            r.setCleanupCheckedVersion(r.getVersion() + 1);
            r.setVersion(r.getVersion() + 1);
            return 1;
        });
        when(mapper.markCleanupChecked(any(), eq(USER), any())).thenAnswer(inv -> {
            UserContext r = row(inv.getArgument(0));
            if (r == null || !inv.getArgument(2).equals(r.getVersion())) {
                return 0;
            }
            r.setCleanupCheckedVersion(r.getVersion());
            return 1;
        });
        when(mapper.findActiveAndStaleByUserId(eq(USER), any())).thenAnswer(inv -> rows.stream()
                .filter(UserContextService::isLive).toList());
        when(mapper.findActiveAndStaleByCourse(eq(USER), any())).thenAnswer(inv -> rows.stream()
                .filter(r -> Objects.equals(r.getCourseId(), inv.getArgument(1)) && UserContextService.isLive(r))
                .toList());
        org.mockito.Mockito.doAnswer(inv -> {
            UserContextChange c = inv.getArgument(0);
            c.setChangeId(100L + changes.size());
            changes.add(c);
            return null;
        }).when(changeMapper).insert(any());

        when(cleanupMapper.countOpenRuns(USER)).thenAnswer(inv -> openRuns);
        when(cleanupMapper.countRecentFailures(eq(USER), anyInt())).thenAnswer(inv -> recentFailures);
        when(cleanupMapper.countRunsToday(USER)).thenAnswer(inv -> runsToday);
        when(cleanupMapper.countRecentlyChangedTargets(eq(USER), anyInt())).thenAnswer(inv -> recentlyChanged);
        when(cleanupMapper.findTargets(eq(USER), anyInt())).thenAnswer(inv -> rows.stream()
                .filter(r -> MemoryCleanupService.cleanable(r)
                        && !Objects.equals(r.getCleanupCheckedVersion(), r.getVersion()))
                .sorted(Comparator.comparing(UserContext::getContextId))
                .limit((int) inv.getArgument(1)).map(MemoryCleanupServiceTest::copy).toList());
        when(cleanupMapper.findReferences(eq(USER), any(), anyInt())).thenAnswer(inv -> {
            Collection<Long> exclude = inv.getArgument(1);
            return rows.stream().filter(r -> MemoryCleanupService.cleanable(r) && !exclude.contains(r.getContextId()))
                    .limit((int) inv.getArgument(2)).map(MemoryCleanupServiceTest::copy).toList();
        });
        when(cleanupMapper.findMessagesAround(eq(USER), any(), anyInt(), anyInt())).thenReturn(List.of());
        org.mockito.Mockito.doAnswer(inv -> {
            MemoryCleanupRun r = inv.getArgument(0);
            r.setRunId(500L);
            run = MemoryCleanupRun.builder().runId(500L).userId(USER).status(MemoryCleanupRun.RUNNING).leaseToken(0L)
                    .leaseAlive(true).candidateCount(r.getCandidateCount()).referenceCount(r.getReferenceCount())
                    .build();
            return null;
        }).when(cleanupMapper).insertRun(any(), anyInt());
        when(cleanupMapper.findRun(anyLong(), eq(USER))).thenAnswer(inv -> run);
        when(cleanupMapper.lockRun(anyLong(), eq(USER))).thenAnswer(inv -> run);
        when(cleanupMapper.finishRun(anyLong(), eq(USER), any(), any(), anyInt(), any(), any(), any()))
                .thenAnswer(inv -> {
                    if (run == null || !MemoryCleanupRun.RUNNING.equals(run.getStatus())
                            || !Objects.equals(run.getLeaseToken(), inv.getArgument(2))) {
                        return 0;
                    }
                    run.setStatus(inv.getArgument(3));
                    finished.add(inv.getArguments());
                    return 1;
                });
    }

    // ===== 시작 =====

    @Test
    void 대상이_있으면_실행을_만들고_읽은_판을_담는다() {
        add(10L, "앞으로 아침엔 공부 안 해", null, null);
        add(11L, "이번 주는 아침도 해도 돼", null, null);

        MemoryCleanupService.Snapshot snap = service.start(USER, "owner-1", "m");

        assertThat(snap).isNotNull();
        assertThat(snap.runId()).isEqualTo(500L);
        assertThat(snap.leaseToken()).isZero();
        assertThat(snap.targets()).extracting(UserContext::getContextId).containsExactly(10L, 11L);
        assertThat(run.getCandidateCount()).isEqualTo(2);
        verify(mapper).lockUser(USER);
    }

    @Test
    void 열린_실행_최근_실패_하루_한도_최근_변경이_있으면_시작하지_않는다() {
        add(10L, "앞으로 아침엔 공부 안 해", null, null);

        openRuns = 1;
        assertThat(service.start(USER, "o", "m")).isNull();
        openRuns = 0;
        recentFailures = 1;
        assertThat(service.start(USER, "o", "m")).isNull();
        recentFailures = 0;
        runsToday = 30;
        assertThat(service.start(USER, "o", "m")).isNull();
        runsToday = 0;
        recentlyChanged = 1;
        assertThat(service.start(USER, "o", "m")).isNull();
        verify(cleanupMapper, never()).insertRun(any(), anyInt());
    }

    @Test
    void 대상이_없으면_시작하지_않는다_본_판_고친_것_과목_사실은_대상이_아니다() {
        UserContext checked = add(10L, "앞으로 아침엔 공부 안 해", null, null);
        checked.setCleanupCheckedVersion(checked.getVersion());
        add(11L, "영어 3단원까지 나갔어", null, null).setFactKind(FactKind.PROGRESS);
        add(12L, "저녁엔 운동", null, null).setSourceType(ContextSourceType.USER_EDITED);

        assertThat(service.start(USER, "o", "m")).isNull();
    }

    // ===== 반영: 임대 =====

    @Test
    void 임대_토큰이_바뀌었으면_결과를_통째로_버린다() {
        add(10L, "이번 초안만 가볍게", null, null);
        MemoryCleanupService.Snapshot snap = service.start(USER, "o", "m");
        run.setLeaseToken(1L); // 거둔 뒤 토큰이 올랐다

        MemoryCleanupService.Applied applied = service.apply(snap, List.of(decision(10L, "ARCHIVE")));

        assertThat(applied.lost()).isTrue();
        assertThat(row(10L).getStatus()).isEqualTo(UserContextStatus.ACTIVE);
        assertThat(changes).isEmpty();
        assertThat(finished).isEmpty();
    }

    @Test
    void 임대_기한이_지났으면_거두기_전이어도_버리고_실패로_닫는다() {
        add(10L, "이번 초안만 가볍게", null, null);
        MemoryCleanupService.Snapshot snap = service.start(USER, "o", "m");
        run.setLeaseAlive(false);

        MemoryCleanupService.Applied applied = service.apply(snap, List.of(decision(10L, "ARCHIVE")));

        assertThat(applied.lost()).isTrue();
        assertThat(row(10L).getStatus()).isEqualTo(UserContextStatus.ACTIVE);
        assertThat(changes).isEmpty();
        assertThat(run.getStatus()).isEqualTo(MemoryCleanupRun.FAILED);
        assertThat(finished.get(0)[6]).isEqualTo("LEASE_EXPIRED");
    }

    @Test
    void 이미_닫힌_실행이면_버린다() {
        add(10L, "이번 초안만 가볍게", null, null);
        MemoryCleanupService.Snapshot snap = service.start(USER, "o", "m");
        run.setStatus(MemoryCleanupRun.FAILED);

        assertThat(service.apply(snap, List.of(decision(10L, "ARCHIVE"))).lost()).isTrue();
        assertThat(row(10L).getStatus()).isEqualTo(UserContextStatus.ACTIVE);
    }

    // ===== 반영: 판정 =====

    @Test
    void KEEP은_읽은_판을_본_것으로_적는다() {
        UserContext r = add(10L, "평일엔 9시부터 6시까지 근무", null, null);
        MemoryCleanupService.Snapshot snap = service.start(USER, "o", "m");

        MemoryCleanupService.Applied applied = service.apply(snap, List.of(decision(10L, "keep")));

        assertThat(applied.keptCount()).isEqualTo(1);
        assertThat(r.getCleanupCheckedVersion()).isEqualTo(r.getVersion());
        assertThat(r.getStatus()).isEqualTo(UserContextStatus.ACTIVE);
        assertThat(run.getStatus()).isEqualTo(MemoryCleanupRun.DONE);
    }

    @Test
    void ARCHIVE는_보관하고_정리_이력을_남긴다() {
        add(10L, "이번 초안만 가볍게", null, null);
        MemoryCleanupService.Snapshot snap = service.start(USER, "o", "m");

        MemoryCleanupService.Applied applied = service.apply(snap,
                List.of(new MemoryCleanupService.Decision(10L, "ARCHIVE", null, null, null, "초안 하나에만 쓴 지시")));

        assertThat(applied.changeCount()).isEqualTo(1);
        assertThat(row(10L).getStatus()).isEqualTo(UserContextStatus.ARCHIVED);
        UserContextChange c = changes.get(0);
        assertThat(c.getAction()).isEqualTo(UserContextChange.ARCHIVED);
        assertThat(c.getActor()).isEqualTo(UserContextChange.ACTOR_CLEANUP);
        assertThat(c.getRunId()).isEqualTo(500L);
        assertThat(c.getReason()).isEqualTo("초안 하나에만 쓴 지시");
        assertThat(c.getPrevStatus()).isEqualTo("ACTIVE");
        assertThat(c.getContextVersion()).isEqualTo(row(10L).getVersion());
        assertThat(finished.get(0)[4]).isEqualTo(1); // change_count
    }

    @Test
    void SCOPE는_기간을_붙이고_그_변경으로_생긴_판을_본_것으로_적는다() {
        add(10L, "이번 주는 아침도 해도 돼", null, null);
        MemoryCleanupService.Snapshot snap = service.start(USER, "o", "m");

        service.apply(snap, List.of(new MemoryCleanupService.Decision(10L, "SCOPE", "2026-11-30", "2026-12-06", null,
                "12/1에 '이번 주는'이라고 말했다")));

        UserContext r = row(10L);
        assertThat(r.getScopeStart()).isEqualTo(LocalDate.of(2026, 11, 30));
        assertThat(r.getScopeEnd()).isEqualTo(LocalDate.of(2026, 12, 6));
        assertThat(r.getCleanupCheckedVersion()).isEqualTo(r.getVersion()); // 다음 정리의 대상이 아니다
        UserContextChange c = changes.get(0);
        assertThat(c.getAction()).isEqualTo(UserContextChange.SCOPED);
        assertThat(c.getPrevScopeStart()).isNull();
        assertThat(c.getNewScopeEnd()).isEqualTo(LocalDate.of(2026, 12, 6));
        assertThat(c.getContextVersion()).isEqualTo(r.getVersion());
    }

    @Test
    void SCOPE의_잘못된_날짜_이미_있는_기간_같은_기억이_있으면_건너뛰고_본_것으로_적는다() {
        UserContext badDates = add(10L, "이번 주는 아침도 해도 돼", null, null);
        UserContext reversed = add(11L, "시험 주간엔 운동 쉼", null, null);
        UserContext scoped = add(12L, "이번 주는 저녁 늦게까지", LocalDate.of(2026, 12, 7), LocalDate.of(2026, 12, 13));
        UserContext dup = add(13L, "이번 주는 영어 먼저", null, null);
        add(14L, "이번 주는 영어 먼저", LocalDate.of(2026, 12, 7), LocalDate.of(2026, 12, 13))
                .setCleanupCheckedVersion(0);
        MemoryCleanupService.Snapshot snap = service.start(USER, "o", "m");

        MemoryCleanupService.Applied applied = service.apply(snap, List.of(
                new MemoryCleanupService.Decision(10L, "SCOPE", "12월 7일", "2026-12-13", null, "x"),
                new MemoryCleanupService.Decision(11L, "SCOPE", "2026-12-13", "2026-12-07", null, "x"),
                new MemoryCleanupService.Decision(12L, "SCOPE", "2026-12-07", "2026-12-20", null, "x"),
                new MemoryCleanupService.Decision(13L, "SCOPE", "2026-12-07", "2026-12-13", null, "x")));

        assertThat(applied.changeCount()).isZero();
        assertThat(changes).isEmpty();
        for (UserContext r : List.of(badDates, reversed, scoped, dup)) {
            assertThat(r.getCleanupCheckedVersion()).isEqualTo(r.getVersion());
        }
        assertThat(scoped.getScopeEnd()).isEqualTo(LocalDate.of(2026, 12, 13));
        assertThat(skips()).containsExactly("BAD_DATES", "BAD_DATES", "ALREADY_SCOPED", "DUPLICATE");
    }

    @Test
    void REPLACE는_옛_기억을_교체하고_새_기억은_되돌려도_남게_적는다() {
        UserContext old = add(10L, "앞으로 아침엔 공부 안 해", null, null);
        old.setCleanupCheckedVersion(old.getVersion()); // 이미 본 기억 — 참고 목록
        UserContext next = add(11L, "앞으로는 아침에도 공부할게", null, null);
        next.setSaidAt(T0.plusDays(2));
        next.setSourceMessageId(900L);
        MemoryCleanupService.Snapshot snap = service.start(USER, "o", "m");
        assertThat(snap.references()).extracting(UserContext::getContextId).containsExactly(10L);

        MemoryCleanupService.Applied applied = service.apply(snap, List.of(
                new MemoryCleanupService.Decision(11L, "REPLACE", null, null, 10L, "아침 공부 여부를 다시 정했다")));

        assertThat(applied.changeCount()).isEqualTo(1);
        assertThat(row(10L).getStatus()).isEqualTo(UserContextStatus.SUPERSEDED);
        assertThat(row(11L).getStatus()).isEqualTo(UserContextStatus.ACTIVE);
        assertThat(row(11L).getCleanupCheckedVersion()).isEqualTo(row(11L).getVersion());
        UserContextChange c = changes.get(0);
        assertThat(c.getAction()).isEqualTo(UserContextChange.REPLACED);
        assertThat(c.getContextId()).isEqualTo(10L);
        assertThat(c.getNewContextId()).isEqualTo(11L);
        assertThat(c.isNewCreated()).isFalse();
        assertThat(c.getContextVersion()).isEqualTo(row(10L).getVersion());
        assertThat(c.getNewContextVersion()).isEqualTo(row(11L).getVersion());
    }

    @Test
    void REPLACE의_조건이_어긋나면_둘_다_남긴다() {
        UserContext stated = add(10L, "앞으로 아침엔 공부 안 해", null, null);
        // 늦지 않은 말
        UserContext earlier = add(11L, "아침에도 해도 돼", null, null);
        earlier.setSaidAt(T0.minusDays(1));
        // AI 짐작은 사용자의 말을 바꾸지 못한다
        UserContext inferred = add(12L, "아침형인 것 같다", null, null);
        inferred.setEvidenceType(ContextEvidenceType.INFERRED);
        inferred.setSaidAt(T0.plusDays(1));
        // 기간 한정 말은 상시 말을 덮지 못한다
        UserContext scoped = add(13L, "이번 주는 아침도 해도 돼", LocalDate.of(2026, 12, 7), LocalDate.of(2026, 12, 13));
        scoped.setSaidAt(T0.plusDays(2));
        // 입력에 없는 번호, 자기 자신
        UserContext other = add(14L, "앞으로 저녁엔 쉬어", null, null);
        other.setSaidAt(T0.plusDays(3));
        MemoryCleanupService.Snapshot snap = service.start(USER, "o", "m");

        service.apply(snap, List.of(
                new MemoryCleanupService.Decision(11L, "REPLACE", null, null, 10L, "x"),
                new MemoryCleanupService.Decision(12L, "REPLACE", null, null, 10L, "x"),
                new MemoryCleanupService.Decision(13L, "REPLACE", null, null, 10L, "x"),
                new MemoryCleanupService.Decision(14L, "REPLACE", null, null, 999L, "x"),
                new MemoryCleanupService.Decision(10L, "REPLACE", null, null, 10L, "x")));

        assertThat(stated.getStatus()).isEqualTo(UserContextStatus.ACTIVE);
        assertThat(changes).isEmpty();
        assertThat(skips()).containsExactly("NOT_LATER", "NOT_USER_SAID", "NOT_COVERED", "NOT_IN_INPUT", "SELF");
        for (long id = 10L; id <= 14L; id++) {
            assertThat(row(id).getCleanupCheckedVersion()).isEqualTo(row(id).getVersion());
        }
    }

    @Test
    void 한_실행에서_한_행은_한_번만_바뀐다() {
        add(10L, "앞으로 아침엔 공부 안 해", null, null);
        UserContext a = add(11L, "앞으로는 아침에도 할게", null, null);
        a.setSaidAt(T0.plusDays(1));
        UserContext b = add(12L, "아침엔 영어만", null, null);
        b.setSaidAt(T0.plusDays(2));
        MemoryCleanupService.Snapshot snap = service.start(USER, "o", "m");

        service.apply(snap, List.of(
                new MemoryCleanupService.Decision(11L, "REPLACE", null, null, 10L, "x"),
                new MemoryCleanupService.Decision(12L, "REPLACE", null, null, 10L, "x"),
                // 앞 판정이 바꾼 행(10)에 대한 판정은 판이 달라 건너뛴다
                new MemoryCleanupService.Decision(10L, "ARCHIVE", null, null, null, "x")));

        assertThat(changes).hasSize(1);
        assertThat(changes.get(0).getNewContextId()).isEqualTo(11L);
        assertThat(skips()).containsExactly("OLD_CHANGED", "CHANGED_SINCE");
        assertThat(row(10L).getStatus()).isEqualTo(UserContextStatus.SUPERSEDED);
    }

    @Test
    void 그사이_바뀐_대상은_건너뛰고_확인_기록을_남기지_않는다() {
        UserContext r = add(10L, "이번 초안만 가볍게", null, null);
        MemoryCleanupService.Snapshot snap = service.start(USER, "o", "m");
        r.setVersion(r.getVersion() + 1); // 사용자가 그사이 다시 말했다

        service.apply(snap, List.of(decision(10L, "ARCHIVE")));

        assertThat(r.getStatus()).isEqualTo(UserContextStatus.ACTIVE);
        assertThat(r.getCleanupCheckedVersion()).isNull();
        assertThat(skips()).containsExactly("CHANGED_SINCE");
    }

    @Test
    void 판정을_빠뜨린_대상은_KEEP_대상_밖_번호와_두_번째_판정은_건너뛴다() {
        UserContext a = add(10L, "평일 근무 9-6", null, null);
        UserContext b = add(11L, "주말엔 늦잠", null, null);
        MemoryCleanupService.Snapshot snap = service.start(USER, "o", "m");

        MemoryCleanupService.Applied applied = service.apply(snap, List.of(
                decision(10L, "KEEP"),
                decision(10L, "ARCHIVE"),
                decision(77L, "ARCHIVE"),
                decision(null, "ARCHIVE")));

        assertThat(a.getStatus()).isEqualTo(UserContextStatus.ACTIVE);
        assertThat(b.getCleanupCheckedVersion()).isEqualTo(b.getVersion()); // 빠뜨린 대상 → KEEP
        assertThat(applied.keptCount()).isEqualTo(2);
        assertThat(skips()).containsExactly("SECOND_DECISION", "NOT_TARGET", "NOT_TARGET");
    }

    @Test
    void 모르는_판정은_건너뛰고_본_것으로_적는다() {
        UserContext r = add(10L, "평일 근무 9-6", null, null);
        MemoryCleanupService.Snapshot snap = service.start(USER, "o", "m");

        service.apply(snap, List.of(decision(10L, "DELETE")));

        assertThat(r.getStatus()).isEqualTo(UserContextStatus.ACTIVE);
        assertThat(r.getCleanupCheckedVersion()).isEqualTo(r.getVersion());
        assertThat(skips()).containsExactly("UNKNOWN_ACTION");
    }

    @Test
    void 대상이_60개를_넘으면_여러_번에_나뉘어_끝난다() {
        for (long id = 1; id <= 70; id++) {
            add(id, "기억 " + id, null, null);
        }
        MemoryCleanupService.Snapshot first = service.start(USER, "o", "m");
        assertThat(first.targets()).hasSize(60);
        service.apply(first, List.of()); // 모두 KEEP

        MemoryCleanupService.Snapshot second = service.start(USER, "o", "m");
        assertThat(second.targets()).extracting(UserContext::getContextId).startsWith(61L).hasSize(10);
        service.apply(second, List.of());

        assertThat(service.start(USER, "o", "m")).isNull();
    }

    @Test
    void 판정과_결과는_실행_기록에_JSON으로_남는다() throws Exception {
        add(10L, "이번 초안만 가볍게", null, null);
        add(11L, "평일 근무 9-6", null, null);
        MemoryCleanupService.Snapshot snap = service.start(USER, "o", "m");

        service.apply(snap, List.of(new MemoryCleanupService.Decision(10L, "ARCHIVE", null, null, null, "초안 지시")));

        JsonNode json = new ObjectMapper().readTree((String) finished.get(0)[5]);
        JsonNode results = json.get("results");
        assertThat(results).hasSize(2);
        assertThat(results.get(0).get("result").asText()).isEqualTo("APPLIED");
        assertThat(results.get(0).get("changeId").asLong()).isEqualTo(100L);
        assertThat(results.get(1).get("defaulted").asBoolean()).isTrue();
        assertThat(results.get(1).get("result").asText()).isEqualTo("KEPT");
    }

    @Test
    void 실패는_아무것도_바꾸지_않고_실행만_닫는다() {
        add(10L, "이번 초안만 가볍게", null, null);
        MemoryCleanupService.Snapshot snap = service.start(USER, "o", "m");

        service.fail(snap, "BAD_JSON", "판정 응답을 읽지 못했다");

        assertThat(run.getStatus()).isEqualTo(MemoryCleanupRun.FAILED);
        assertThat(row(10L).getCleanupCheckedVersion()).isNull();
        assertThat(changes).isEmpty();
    }

    // ===== 출처 대화 =====

    @Test
    void 출처_조각은_처음과_마지막_말한_곳이고_겹치면_합친다() {
        UserContext a = add(10L, "평일 근무 9-6", null, null);
        a.setFirstSourceMessageId(101L);
        a.setSourceMessageId(103L);
        UserContext b = add(11L, "주말엔 늦잠", null, null);
        b.setSourceMessageId(201L);
        when(cleanupMapper.findMessagesAround(eq(USER), eq(101L), anyInt(), anyInt()))
                .thenReturn(lines(99L, 100L, 101L, 102L));
        when(cleanupMapper.findMessagesAround(eq(USER), eq(103L), anyInt(), anyInt()))
                .thenReturn(lines(101L, 102L, 103L, 104L));
        when(cleanupMapper.findMessagesAround(eq(USER), eq(201L), anyInt(), anyInt()))
                .thenReturn(lines(199L, 200L, 201L));
        MemoryCleanupService.Snapshot snap = service.start(USER, "o", "m");

        MemoryCleanupService.Sources sources = service.loadSources(snap);

        assertThat(sources.blocks()).hasSize(2);
        assertThat(sources.blocks().get(0).lines()).extracting(MemoryCleanupMapper.SourceLine::messageId)
                .containsExactly(99L, 100L, 101L, 102L, 103L, 104L);
        assertThat(sources.blocks().get(0).marked()).containsExactlyInAnyOrder(101L, 103L);
        assertThat(sources.labelsByTarget().get(10L)).containsExactly("S1");
        assertThat(sources.labelsByTarget().get(11L)).containsExactly("S2");
    }

    // ===== 도움 =====

    private List<String> skips() {
        JsonNode results;
        try {
            results = new ObjectMapper().readTree((String) finished.get(finished.size() - 1)[5]).get("results");
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
        List<String> out = new ArrayList<>();
        results.forEach(r -> {
            if (r.has("skip")) {
                out.add(r.get("skip").asText());
            }
        });
        return out;
    }

    private static List<MemoryCleanupMapper.SourceLine> lines(Long... ids) {
        List<MemoryCleanupMapper.SourceLine> out = new ArrayList<>();
        for (Long id : ids) {
            out.add(new MemoryCleanupMapper.SourceLine(id, id % 2 == 0 ? "ASSISTANT" : "USER", "말 " + id, T0));
        }
        return out;
    }

    private static MemoryCleanupService.Decision decision(Long id, String action) {
        return new MemoryCleanupService.Decision(id, action, null, null, null, "이유");
    }

    private UserContext add(Long id, String content, LocalDate start, LocalDate end) {
        UserContext c = UserContext.builder()
                .contextId(id).userId(USER).content(content).contentKey(UserContextService.contentKey(content))
                .status(UserContextStatus.ACTIVE).sourceType(ContextSourceType.CONSULT_AUTO)
                .evidenceType(ContextEvidenceType.STATED).factKind(FactKind.PREFERENCE)
                .saidAt(T0).scopeStart(start).scopeEnd(end).sourceMessageId(id * 10)
                .createdAt(T0).updatedAt(T0).version(0).build();
        rows.add(c);
        return c;
    }

    private UserContext row(Long id) {
        return rows.stream().filter(r -> r.getContextId().equals(id)).findFirst().orElse(null);
    }

    static UserContext copy(UserContext r) {
        if (r == null) {
            return null;
        }
        return UserContext.builder()
                .contextId(r.getContextId()).userId(r.getUserId()).content(r.getContent()).contentKey(r.getContentKey())
                .status(r.getStatus()).sourceType(r.getSourceType()).evidenceType(r.getEvidenceType())
                .factKind(r.getFactKind()).saidAt(r.getSaidAt()).courseId(r.getCourseId())
                .scopeStart(r.getScopeStart()).scopeEnd(r.getScopeEnd()).sourceMessageId(r.getSourceMessageId())
                .firstSourceMessageId(r.getFirstSourceMessageId()).createdAt(r.getCreatedAt())
                .updatedAt(r.getUpdatedAt()).version(r.getVersion()).cleanupCheckedVersion(r.getCleanupCheckedVersion())
                .build();
    }
}
