package com.jungwoo.project.memo.ai;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jungwoo.project.memo.ai.MemoryCleanupService.Applied;
import com.jungwoo.project.memo.ai.MemoryCleanupService.Decision;
import com.jungwoo.project.memo.ai.MemoryCleanupService.Snapshot;
import com.jungwoo.project.memo.ai.domain.ContextEvidenceType;
import com.jungwoo.project.memo.ai.domain.MemoryCleanupRun;
import com.jungwoo.project.memo.ai.domain.UserContext;
import com.jungwoo.project.memo.ai.domain.UserContextChange;
import com.jungwoo.project.memo.ai.domain.UserContextStatus;
import com.jungwoo.project.memo.common.exception.BusinessException;
import com.jungwoo.project.memo.common.exception.ConflictException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;

import javax.sql.DataSource;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 기억의 수명(설계 22번)의 SQL을 실제 DB(memo_test)에서 본다 — 판(version)과 정리가 본 판(cleanup_checked_version), DB 시각으로
 * 재는 임대·조용한 시간·실패 뒤 대기·하루 한도, 출처 대화 조각, 정리의 시작·반영과 되살리기, 같은 사용자의 동시 저장(22번 §13).
 *
 * <p>모델은 부르지 않는다 — 판정은 테스트가 직접 넘긴다(모델의 판단은 실제 상담 검증이 본다). 합성 사용자만 쓴다(실 사용자 데이터
 * 없음). 스키마가 레포에 없어 CI에서는 -PexcludeDbTests로 제외된다.
 */
@SpringBootTest
class MemoryLifespanDbTest {

    private static final long USER = 999_000_721L;
    private static final long OTHER = 999_000_722L;
    private static final LocalDate MON = LocalDate.of(2026, 12, 7);
    private static final LocalDate SUN = LocalDate.of(2026, 12, 13);

    @Autowired
    private MemoryCleanupMapper cleanupMapper;
    @Autowired
    private MemoryCleanupService cleanupService;
    @Autowired
    private UserContextMapper contextMapper;
    @Autowired
    private UserContextChangeService changeService;
    @Autowired
    private UserContextService userContextService;
    @Autowired
    private UserContextChangeMapper changeMapper;
    @Autowired
    private DataSource dataSource;

    private JdbcTemplate jdbc;
    private final ObjectMapper om = new ObjectMapper();

    @BeforeEach
    void setUp() {
        jdbc = new JdbcTemplate(dataSource);
        cleanUp();
        for (long u : new long[]{USER, OTHER}) {
            jdbc.update("INSERT INTO users (user_id, email, password_hash, nickname, role, status) "
                    + "VALUES (?, ?, '!no-login', '기억 수명 테스트', 'USER', 'ACTIVE')", u, "memory-lifespan-" + u + "@memo-test.invalid");
        }
    }

    @AfterEach
    void cleanUp() {
        if (jdbc == null) {
            jdbc = new JdbcTemplate(dataSource);
        }
        for (long u : new long[]{USER, OTHER}) {
            jdbc.update("DELETE FROM user_context_changes WHERE user_id = ?", u);
            jdbc.update("DELETE FROM memory_cleanup_runs WHERE user_id = ?", u);
            jdbc.update("DELETE FROM user_contexts WHERE user_id = ?", u);
            jdbc.update("DELETE FROM ai_messages WHERE user_id = ?", u);
            jdbc.update("DELETE FROM ai_conversations WHERE user_id = ?", u);
            jdbc.update("DELETE FROM users WHERE user_id = ?", u);
        }
    }

    // ===== 대상 고르기 =====

    @Test
    void 대상은_정리가_본_판과_지금_판이_다른_정리_가능_기억이다() {
        long fresh = new Row("새로 저장한 말").insert();                                         // 본 적 없음(NULL)
        long seen = new Row("이미 본 말").kind("GOAL").version(2).checked(2).insert();            // 본 판 그대로 → 참고 목록
        long restated = new Row("다시 말해 바뀐 말").kind("PREFERENCE").version(3).checked(1).insert(); // 본 뒤에 바뀜
        long stale = new Row("오래된 말").status("STALE").kind("CONSTRAINT").insert();            // STALE도 살아 있다
        new Row("수업은 Unit 4까지").kind("PROGRESS").insert();                                  // 과목 사실 — 정리하지 않는다
        new Row("내가 고친 말").source("USER_EDITED").insert();                                  // 사용자가 고친 것
        new Row("보관된 말").status("ARCHIVED").insert();                                        // 살아 있지 않다
        new Row("남의 말").user(OTHER).insert();

        assertThat(ids(cleanupMapper.findTargets(USER, 60))).containsExactly(fresh, restated, stale);
        assertThat(ids(cleanupMapper.findTargets(USER, 2))).containsExactly(fresh, restated);
        assertThat(ids(cleanupMapper.findReferences(USER, List.of(fresh, restated, stale), 100))).containsExactly(seen);
    }

    @Test
    void 본_판_기록은_판도_갱신_시각도_올리지_않고_그_판일_때만_적는다() {
        long id = new Row("평일엔 9시부터 근무").version(4).minutesAgo(300).insert();
        LocalDateTime updated = updatedAt(id);

        assertThat(contextMapper.markCleanupChecked(id, USER, 3)).isZero(); // 읽은 뒤 바뀐 판
        assertThat(contextMapper.markCleanupChecked(id, OTHER, 4)).isZero(); // 남의 것
        assertThat(contextMapper.markCleanupChecked(id, USER, 4)).isEqualTo(1);

        UserContext row = row(id);
        assertThat(row.getVersion()).isEqualTo(4);
        assertThat(row.getCleanupCheckedVersion()).isEqualTo(4);
        // 보는 것은 바꾸는 것이 아니다 — 갱신 시각이 그대로여야 조용한 시간이 다시 시작되지 않는다.
        assertThat(updatedAt(id)).isEqualTo(updated);
        assertThat(cleanupMapper.findTargets(USER, 60)).isEmpty();
    }

    @Test
    void 되살린_판과_기간을_바꾼_판은_정리가_본_것으로_적히고_읽은_뒤_바뀐_판은_바꾸지_않는다() {
        long id = new Row("이번 주는 아침도 가능").status("ARCHIVED").version(4).checked(2).insert();

        assertThat(contextMapper.restoreStatus(id, USER, UserContextStatus.ACTIVE, 3)).isZero();
        assertThat(contextMapper.restoreStatus(id, USER, UserContextStatus.ACTIVE, 4)).isEqualTo(1);
        UserContext restored = row(id);
        assertThat(restored.getStatus()).isEqualTo(UserContextStatus.ACTIVE);
        assertThat(restored.getVersion()).isEqualTo(5);
        assertThat(restored.getCleanupCheckedVersion()).isEqualTo(5);

        assertThat(contextMapper.updateScopeIfVersion(id, USER, MON, SUN, 4)).isZero();
        assertThat(contextMapper.updateScopeIfVersion(id, USER, MON, SUN, 5)).isEqualTo(1);
        UserContext scoped = row(id);
        assertThat(scoped.getScopeStart()).isEqualTo(MON);
        assertThat(scoped.getScopeEnd()).isEqualTo(SUN);
        assertThat(scoped.getVersion()).isEqualTo(6);
        assertThat(scoped.getCleanupCheckedVersion()).isEqualTo(6);
        assertThat(cleanupMapper.findTargets(USER, 60)).isEmpty();

        assertThat(contextMapper.updateStatusIfVersion(id, USER, UserContextStatus.ARCHIVED, 5)).isZero();
        assertThat(contextMapper.updateStatusIfVersion(id, USER, UserContextStatus.ARCHIVED, 6)).isEqualTo(1);
        assertThat(row(id).getVersion()).isEqualTo(7);
        assertThat(row(id).getStatus()).isEqualTo(UserContextStatus.ARCHIVED);
    }

    // ===== 실행 기록·임대 =====

    @Test
    void 실행은_사용자당_하나만_열리고_토큰이_같을_때만_닫힌다() {
        MemoryCleanupRun run = newRun(USER);
        cleanupMapper.insertRun(run, 600);
        assertThat(run.getRunId()).isNotNull();
        MemoryCleanupRun saved = cleanupMapper.findRun(run.getRunId(), USER);
        assertThat(saved.getStatus()).isEqualTo(MemoryCleanupRun.RUNNING);
        assertThat(saved.getLeaseToken()).isZero();
        assertThat(jdbc.queryForObject("SELECT lease_until > NOW() + INTERVAL 590 SECOND FROM memory_cleanup_runs "
                + "WHERE run_id = ?", Boolean.class, run.getRunId())).isTrue();
        assertThat(cleanupMapper.findRun(run.getRunId(), OTHER)).isNull();

        // 열린 실행은 사용자당 하나(고유 키). 다른 사용자는 따로 연다.
        assertThatThrownBy(() -> cleanupMapper.insertRun(newRun(USER), 600))
                .isInstanceOf(DataIntegrityViolationException.class);
        cleanupMapper.insertRun(newRun(OTHER), 600);

        assertThat(cleanupMapper.lockRun(run.getRunId(), USER).getLeaseAlive()).isTrue();
        assertThat(cleanupMapper.finishRun(run.getRunId(), USER, 1L, MemoryCleanupRun.DONE, 0, null, null, null)).isZero();
        assertThat(cleanupMapper.finishRun(run.getRunId(), OTHER, 0L, MemoryCleanupRun.DONE, 0, null, null, null)).isZero();
        assertThat(cleanupMapper.finishRun(run.getRunId(), USER, 0L, MemoryCleanupRun.DONE, 2, "{\"results\":[]}", null,
                null)).isEqualTo(1);
        // 닫힌 실행은 다시 닫지 못한다.
        assertThat(cleanupMapper.finishRun(run.getRunId(), USER, 0L, MemoryCleanupRun.FAILED, 0, null, "X", "x")).isZero();
        MemoryCleanupRun done = cleanupMapper.findRun(run.getRunId(), USER);
        assertThat(done.getStatus()).isEqualTo(MemoryCleanupRun.DONE);
        assertThat(done.getChangeCount()).isEqualTo(2);
        assertThat(done.getLeaseUntil()).isNull();
        assertThat(done.getFinishedAt()).isNotNull();

        // 닫힌 실행은 고유 키에 걸리지 않는다.
        MemoryCleanupRun next = newRun(USER);
        cleanupMapper.insertRun(next, 600);
        assertThat(next.getRunId()).isGreaterThan(run.getRunId());
    }

    @Test
    void 기한이_지난_임대는_DB_시각으로_거두고_토큰을_올린다() {
        MemoryCleanupRun run = newRun(USER);
        cleanupMapper.insertRun(run, 600);
        jdbc.update("UPDATE memory_cleanup_runs SET lease_until = NOW() - INTERVAL 1 SECOND WHERE run_id = ?", run.getRunId());
        MemoryCleanupRun alive = newRun(OTHER);
        cleanupMapper.insertRun(alive, 600);

        assertThat(cleanupMapper.lockRun(run.getRunId(), USER).getLeaseAlive()).isFalse();
        assertThat(cleanupMapper.expireLeases()).isGreaterThanOrEqualTo(1);

        MemoryCleanupRun expired = cleanupMapper.findRun(run.getRunId(), USER);
        assertThat(expired.getStatus()).isEqualTo(MemoryCleanupRun.FAILED);
        assertThat(expired.getErrorCode()).isEqualTo("LEASE_EXPIRED");
        assertThat(expired.getLeaseToken()).isEqualTo(1L);
        assertThat(expired.getLeaseUntil()).isNull();
        assertThat(expired.getFinishedAt()).isNotNull();
        // 늦게 돌아온 작업자(옛 토큰)는 닫지 못한다. 살아 있는 임대는 건드리지 않는다.
        assertThat(cleanupMapper.finishRun(run.getRunId(), USER, 0L, MemoryCleanupRun.DONE, 0, null, null, null)).isZero();
        assertThat(cleanupMapper.findRun(alive.getRunId(), OTHER).getStatus()).isEqualTo(MemoryCleanupRun.RUNNING);
    }

    @Test
    void 정리할_때는_조용한_시간과_실패_뒤_대기와_하루_한도를_DB_시각으로_본다() {
        long id = new Row("평일엔 9시부터 근무").minutesAgo(40).insert();
        new Row("이미 본 말").version(1).checked(1).minutesAgo(1).insert(); // 대상이 아닌 기억의 변경은 기다리지 않는다

        assertThat(due(30, 30, 30)).contains(USER);
        assertThat(due(60, 30, 30)).doesNotContain(USER); // 대상의 마지막 변경이 아직 조용한 시간 안

        MemoryCleanupRun run = newRun(USER);
        cleanupMapper.insertRun(run, 600);
        assertThat(due(30, 30, 30)).doesNotContain(USER); // 열린 실행
        cleanupMapper.finishRun(run.getRunId(), USER, 0L, MemoryCleanupRun.FAILED, 0, null, "MODEL_ERROR", "x");
        assertThat(due(30, 30, 30)).doesNotContain(USER); // 30분 안의 실패
        jdbc.update("UPDATE memory_cleanup_runs SET finished_at = NOW() - INTERVAL 31 MINUTE WHERE run_id = ?", run.getRunId());
        assertThat(due(30, 30, 30)).contains(USER);

        assertThat(due(30, 30, 1)).doesNotContain(USER); // 오늘 실행 수가 한도(실패도 센다)
        assertThat(due(30, 30, 2)).contains(USER);
        jdbc.update("UPDATE memory_cleanup_runs SET started_at = CURDATE() - INTERVAL 1 SECOND WHERE run_id = ?",
                run.getRunId());
        assertThat(due(30, 30, 1)).contains(USER); // 어제 실행은 세지 않는다

        contextMapper.markCleanupChecked(id, USER, 0);
        assertThat(due(30, 30, 30)).doesNotContain(USER); // 다 봤다
    }

    @Test
    void 대화가_이어지는_동안에는_시작하지_않는다() {
        new Row("평일엔 9시부터 근무").minutesAgo(10).insert();

        assertThat(cleanupService.start(USER, "db-test", "m")).isNull();
        assertThat(runCount()).isZero();
    }

    @Test
    void 두_작업자가_동시에_시작해도_실행은_하나만_열린다() throws Exception {
        new Row("평일엔 9시부터 근무").insert();

        CountDownLatch go = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        List<Snapshot> started = new ArrayList<>();
        try {
            List<Future<Snapshot>> futures = new ArrayList<>();
            for (String owner : List.of("server-a", "server-b")) {
                futures.add(pool.submit(() -> {
                    go.await(10, TimeUnit.SECONDS);
                    return cleanupService.start(USER, owner, "m");
                }));
            }
            go.countDown();
            for (Future<Snapshot> f : futures) {
                started.add(f.get(30, TimeUnit.SECONDS));
            }
        } finally {
            pool.shutdownNow();
        }
        assertThat(started.stream().filter(Objects::nonNull).count()).isEqualTo(1);
        assertThat(runCount()).isEqualTo(1);
    }

    // ===== 출처 대화 =====

    @Test
    void 출처_대화_조각은_같은_대화의_앞뒤만_싣고_남의_메시지는_싣지_않는다() {
        long conv = conversation(USER);
        long otherConv = conversation(USER);
        long[] m = new long[6];
        for (int i = 0; i < 6; i++) {
            m[i] = message(conv, i % 2 == 0 ? "USER" : "ASSISTANT", "말 " + i);
            if (i == 2) {
                message(otherConv, "USER", "다른 대화의 말"); // 번호가 사이에 끼어도 다른 대화는 싣지 않는다
            }
        }

        assertThat(lineIds(cleanupMapper.findMessagesAround(USER, m[2], 2, 1))).containsExactly(m[0], m[1], m[2], m[3]);
        assertThat(lineIds(cleanupMapper.findMessagesAround(USER, m[0], 2, 1))).containsExactly(m[0], m[1]);
        assertThat(lineIds(cleanupMapper.findMessagesAround(USER, m[5], 2, 1))).containsExactly(m[3], m[4], m[5]);
        assertThat(cleanupMapper.findMessagesAround(OTHER, m[2], 2, 1)).isEmpty();

        List<MemoryCleanupMapper.SourceLine> only = cleanupMapper.findMessagesAround(USER, m[2], 0, 0);
        assertThat(only).hasSize(1);
        assertThat(only.get(0).role()).isEqualTo("USER");
        assertThat(only.get(0).content()).isEqualTo("말 2");
        assertThat(only.get(0).createdAt()).isNotNull();
    }

    @Test
    void 처음_말한_곳과_마지막으로_말한_곳의_조각을_합쳐_싣는다() {
        long conv = conversation(USER);
        long[] m = new long[8];
        for (int i = 0; i < 8; i++) {
            m[i] = message(conv, i % 2 == 0 ? "USER" : "ASSISTANT", "말 " + i);
        }
        // 처음 m2에서 말하고 m6에서 다시 말한 기억 하나, m4에서 말한 기억 하나 — m2·m4·m6의 조각은 서로 겹친다.
        long twice = new Row("평일엔 9시부터 근무").firstMessage(m[2]).message(m[6]).insert();
        long once = new Row("금요일 밤은 비움").message(m[4]).insert();

        Snapshot snap = cleanupService.start(USER, "db-test", "m");
        MemoryCleanupService.Sources sources = cleanupService.loadSources(snap);

        assertThat(sources.blocks()).hasSize(1);
        assertThat(sources.blocks().get(0).lines()).extracting(MemoryCleanupMapper.SourceLine::messageId)
                .containsExactly(m[0], m[1], m[2], m[3], m[4], m[5], m[6], m[7]);
        assertThat(sources.blocks().get(0).marked()).containsExactlyInAnyOrder(m[2], m[4], m[6]);
        assertThat(sources.labelsByTarget().get(twice)).containsExactly("S1");
        assertThat(sources.labelsByTarget().get(once)).containsExactly("S1");
    }

    // ===== 정리: 시작과 반영 =====

    @Test
    void 반영은_판정마다_다시_검사하고_이력과_실행_기록을_남기며_되살린_판은_다시_정리하지_않는다() throws Exception {
        LocalDateTime d1 = LocalDateTime.of(2026, 12, 1, 21, 0);
        LocalDateTime d5 = LocalDateTime.of(2026, 12, 5, 21, 0);
        long keep = new Row("평일엔 9시부터 근무").said(d1).insert();
        long draftOnly = new Row("이번 초안만 가볍게").said(d5).insert();
        long thisWeek = new Row("이번 주는 아침도 해도 돼").said(d5).insert();
        long oldRule = new Row("앞으로 아침엔 공부 안 해").said(d1).message(100L).version(1).checked(1).insert();
        long newRule = new Row("앞으로는 아침에도 공부할게").said(d5).message(200L).insert();
        // 같은 말·같은 기간의 기억이 이미 있다(사용자가 확인한 것 — 정리 대상은 아니다). 기간을 붙이면 둘이 된다.
        new Row("이번 주 금요일은 쉬어").source("USER_CONFIRMED").scope(MON, SUN).insert();
        long dup = new Row("이번 주 금요일은 쉬어").said(d5).insert();

        Snapshot snap = cleanupService.start(USER, "db-test", "test-model");
        assertThat(snap).isNotNull();
        assertThat(ids(snap.targets())).containsExactly(keep, draftOnly, thisWeek, newRule, dup);
        assertThat(ids(snap.references())).containsExactly(oldRule);
        assertThat(cleanupService.start(USER, "db-test", "test-model")).isNull(); // 열린 실행이 있다

        Applied applied = cleanupService.apply(snap, List.of(
                new Decision(keep, "KEEP", null, null, null, "상시 근무 시간이다"),
                new Decision(draftOnly, "ARCHIVE", null, null, null, "이번 초안 하나에 대한 지시다"),
                new Decision(thisWeek, "SCOPE", "2026-12-07", "2026-12-13", null, "이번 주라고 했다"),
                new Decision(newRule, "REPLACE", null, null, oldRule, "더 나중에 아침 규칙을 다시 정했다"),
                new Decision(dup, "SCOPE", "2026-12-07", "2026-12-13", null, "이번 주라고 했다")));

        assertThat(applied.lost()).isFalse();
        assertThat(applied.changeCount()).isEqualTo(3);
        assertThat(applied.keptCount()).isEqualTo(1);
        assertThat(applied.skippedCount()).isEqualTo(1);

        assertThat(row(keep).getVersion()).isZero();
        assertThat(row(keep).getCleanupCheckedVersion()).isZero();
        assertThat(row(draftOnly).getStatus()).isEqualTo(UserContextStatus.ARCHIVED);
        assertThat(row(draftOnly).getVersion()).isEqualTo(1);
        // SCOPE 직후 본 판 기록은 그 변경으로 생긴 판이다.
        assertThat(row(thisWeek).getScopeStart()).isEqualTo(MON);
        assertThat(row(thisWeek).getScopeEnd()).isEqualTo(SUN);
        assertThat(row(thisWeek).getContent()).isEqualTo("이번 주는 아침도 해도 돼");
        assertThat(row(thisWeek).getVersion()).isEqualTo(1);
        assertThat(row(thisWeek).getCleanupCheckedVersion()).isEqualTo(1);
        assertThat(row(oldRule).getStatus()).isEqualTo(UserContextStatus.SUPERSEDED);
        assertThat(row(oldRule).getVersion()).isEqualTo(2);
        assertThat(row(newRule).getStatus()).isEqualTo(UserContextStatus.ACTIVE);
        assertThat(row(newRule).getCleanupCheckedVersion()).isZero();
        // 잘못된 판정(같은 말이 이미 있음)은 건너뛰되 읽은 판을 본 것으로 적는다.
        assertThat(row(dup).getScopeStart()).isNull();
        assertThat(row(dup).getCleanupCheckedVersion()).isZero();

        List<Map<String, Object>> changes = jdbc.queryForList("SELECT context_id, new_context_id, new_created, action, "
                + "actor, run_id, reason, context_version, new_context_version, prev_status, new_scope_start "
                + "FROM user_context_changes WHERE user_id = ? ORDER BY change_id", USER);
        assertThat(changes).hasSize(3);
        assertThat(changes).allSatisfy(c -> {
            assertThat(c.get("actor")).isEqualTo("CLEANUP");
            assertThat(((Number) c.get("run_id")).longValue()).isEqualTo(snap.runId());
            assertThat(c.get("prev_status")).isEqualTo("ACTIVE");
        });
        assertThat(changes.get(0)).containsEntry("action", "ARCHIVED").containsEntry("reason", "이번 초안 하나에 대한 지시다");
        assertThat(((Number) changes.get(0).get("context_id")).longValue()).isEqualTo(draftOnly);
        assertThat(((Number) changes.get(0).get("context_version")).intValue()).isEqualTo(1);
        assertThat(changes.get(1)).containsEntry("action", "SCOPED");
        assertThat(((Number) changes.get(1).get("context_id")).longValue()).isEqualTo(thisWeek);
        assertThat(changes.get(1).get("new_scope_start").toString()).isEqualTo("2026-12-07");
        assertThat(changes.get(2)).containsEntry("action", "REPLACED");
        assertThat(((Number) changes.get(2).get("context_id")).longValue()).isEqualTo(oldRule);
        assertThat(((Number) changes.get(2).get("new_context_id")).longValue()).isEqualTo(newRule);
        assertThat(truthy(changes.get(2).get("new_created"))).isFalse(); // 새 기억은 이미 있던 것 — 되돌려도 남는다
        assertThat(((Number) changes.get(2).get("context_version")).intValue()).isEqualTo(2);
        assertThat(((Number) changes.get(2).get("new_context_version")).intValue()).isZero();

        MemoryCleanupRun run = cleanupMapper.findRun(snap.runId(), USER);
        assertThat(run.getStatus()).isEqualTo(MemoryCleanupRun.DONE);
        assertThat(run.getChangeCount()).isEqualTo(3);
        assertThat(run.getCandidateCount()).isEqualTo(5);
        assertThat(run.getReferenceCount()).isEqualTo(1);
        assertThat(run.getModel()).isEqualTo("test-model");
        assertThat(run.getLeaseUntil()).isNull();
        JsonNode results = om.readTree(run.getDecisionsJson()).get("results");
        assertThat(results).hasSize(5);
        assertThat(results.get(0).get("result").asText()).isEqualTo("KEPT");
        assertThat(results.get(1).get("result").asText()).isEqualTo("APPLIED");
        assertThat(results.get(1).get("changeId").asLong()).isPositive();
        assertThat(results.get(3).get("replaces").asLong()).isEqualTo(oldRule);
        assertThat(results.get(4).get("skip").asText()).isEqualTo("DUPLICATE");

        // 다 봤다 — 다음 정리에 대상이 없다.
        assertThat(cleanupMapper.findTargets(USER, 60)).isEmpty();
        assertThat(cleanupService.start(USER, "db-test", "test-model")).isNull();

        // 사용자가 정리의 변경을 되살리면 그 판은 정리가 본 것이다 — 같은 판정을 되풀이해 되살리기를 되돌리지 않는다.
        changeService.restore(USER, changeIdOf(draftOnly, "ARCHIVED"));
        assertThat(row(draftOnly).getStatus()).isEqualTo(UserContextStatus.ACTIVE);
        assertThat(row(draftOnly).getCleanupCheckedVersion()).isEqualTo(row(draftOnly).getVersion());

        changeService.restore(USER, changeIdOf(thisWeek, "SCOPED"));
        assertThat(row(thisWeek).getScopeStart()).isNull();
        assertThat(row(thisWeek).getScopeEnd()).isNull();
        assertThat(row(thisWeek).getCleanupCheckedVersion()).isEqualTo(row(thisWeek).getVersion());

        changeService.restore(USER, changeIdOf(oldRule, "REPLACED"));
        assertThat(row(oldRule).getStatus()).isEqualTo(UserContextStatus.ACTIVE);
        assertThat(row(oldRule).getCleanupCheckedVersion()).isEqualTo(row(oldRule).getVersion());
        assertThat(row(newRule).getStatus()).isEqualTo(UserContextStatus.ACTIVE);

        assertThat(cleanupMapper.findTargets(USER, 60)).isEmpty();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM user_context_changes WHERE user_id = ? AND undone_at IS NOT NULL",
                Integer.class, USER)).isEqualTo(3);
    }

    @Test
    void 그사이_바뀐_대상과_대상_밖_번호는_건너뛰고_바뀐_대상은_다음_정리가_다시_본다() throws Exception {
        long id = new Row("이번 초안만 가볍게").insert();
        Snapshot snap = cleanupService.start(USER, "db-test", "m");
        // 정리가 모델을 기다리는 사이 상담에서 같은 말을 다시 했다(판이 오른다).
        jdbc.update("UPDATE user_contexts SET said_at = NOW(), version = version + 1 WHERE context_id = ?", id);

        Applied applied = cleanupService.apply(snap, List.of(
                new Decision(id, "ARCHIVE", null, null, null, "이번 초안 하나에 대한 지시다"),
                new Decision(9_999_999_999L, "ARCHIVE", null, null, null, "없는 번호")));

        assertThat(applied.changeCount()).isZero();
        assertThat(applied.skippedCount()).isEqualTo(2);
        assertThat(row(id).getStatus()).isEqualTo(UserContextStatus.ACTIVE);
        assertThat(row(id).getCleanupCheckedVersion()).isNull();
        assertThat(ids(cleanupMapper.findTargets(USER, 60))).containsExactly(id);
        JsonNode results = om.readTree(cleanupMapper.findRun(snap.runId(), USER).getDecisionsJson()).get("results");
        assertThat(results.get(0).get("skip").asText()).isEqualTo("CHANGED_SINCE");
        assertThat(results.get(1).get("skip").asText()).isEqualTo("NOT_TARGET");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM user_context_changes WHERE user_id = ?", Integer.class, USER))
                .isZero();
    }

    @Test
    void 기한이_지난_결과와_임대를_잃은_결과는_통째로_버리고_실패_뒤에는_기다린다() {
        long id = new Row("이번 초안만 가볍게").insert();
        List<Decision> archive = List.of(new Decision(id, "ARCHIVE", null, null, null, "이번 초안 하나에 대한 지시다"));

        // 기한이 지났지만 아직 거두지 않았다 — 반영하지 않고 실패로 닫는다.
        Snapshot first = cleanupService.start(USER, "db-test", "m");
        jdbc.update("UPDATE memory_cleanup_runs SET lease_until = NOW() - INTERVAL 1 SECOND WHERE run_id = ?", first.runId());
        assertThat(cleanupService.apply(first, archive).lost()).isTrue();
        assertThat(cleanupMapper.findRun(first.runId(), USER).getStatus()).isEqualTo(MemoryCleanupRun.FAILED);
        assertThat(cleanupMapper.findRun(first.runId(), USER).getErrorCode()).isEqualTo("LEASE_EXPIRED");
        assertThat(cleanupService.start(USER, "db-test", "m")).isNull(); // 실패 뒤 30분은 기다린다

        // 거둔 뒤(토큰이 올랐다)에 온 결과.
        jdbc.update("UPDATE memory_cleanup_runs SET finished_at = NOW() - INTERVAL 31 MINUTE WHERE run_id = ?", first.runId());
        Snapshot second = cleanupService.start(USER, "db-test", "m");
        assertThat(second).isNotNull();
        jdbc.update("UPDATE memory_cleanup_runs SET lease_until = NOW() - INTERVAL 1 SECOND WHERE run_id = ?", second.runId());
        assertThat(cleanupService.expireLeases()).isGreaterThanOrEqualTo(1);
        assertThat(cleanupService.apply(second, archive).lost()).isTrue();
        assertThat(cleanupMapper.findRun(second.runId(), USER).getLeaseToken()).isEqualTo(1L);

        // 모델 실패로 닫힌 실행도 아무것도 바꾸지 않는다.
        jdbc.update("UPDATE memory_cleanup_runs SET finished_at = NOW() - INTERVAL 31 MINUTE WHERE user_id = ?", USER);
        Snapshot third = cleanupService.start(USER, "db-test", "m");
        cleanupService.fail(third, "MODEL_ERROR", "모델 호출 실패");
        assertThat(cleanupMapper.findRun(third.runId(), USER).getErrorCode()).isEqualTo("MODEL_ERROR");

        assertThat(row(id).getStatus()).isEqualTo(UserContextStatus.ACTIVE);
        assertThat(row(id).getVersion()).isZero();
        assertThat(row(id).getCleanupCheckedVersion()).isNull();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM user_context_changes WHERE user_id = ?", Integer.class, USER))
                .isZero();
    }

    @Test
    void 대상이_60개를_넘는_첫_실행은_여러_번에_나뉘어_끝난다() {
        List<Long> all = new ArrayList<>();
        for (int i = 0; i < 70; i++) {
            all.add(new Row("규칙 " + i).insert());
        }

        Snapshot first = cleanupService.start(USER, "db-test", "m");
        assertThat(ids(first.targets())).containsExactlyElementsOf(all.subList(0, 60));
        assertThat(cleanupService.apply(first, List.of()).keptCount()).isEqualTo(60); // 판정이 없으면 KEEP

        // 본 판 기록은 갱신 시각을 건드리지 않는다 — 조용한 시간이 다시 시작되지 않아 곧바로 이어 간다.
        assertThat(due(30, 30, 30)).contains(USER);
        Snapshot second = cleanupService.start(USER, "db-test", "m");
        assertThat(ids(second.targets())).containsExactlyElementsOf(all.subList(60, 70));
        assertThat(second.references()).hasSize(60);
        cleanupService.apply(second, List.of());

        assertThat(cleanupService.start(USER, "db-test", "m")).isNull();
        assertThat(cleanupMapper.findRecentRuns(USER, 10)).extracting(MemoryCleanupRun::getStatus)
                .containsExactly(MemoryCleanupRun.DONE, MemoryCleanupRun.DONE);
    }

    // ===== 동시 저장 =====

    @Test
    void 한_새_기억이_여럿을_바꾼_묶음은_어느_줄로든_함께_되살리고_묶음_밖의_뒤_변경은_막는다() {
        long o1 = new Row("Unit 4까지 나감").status("SUPERSEDED").version(1).insert();
        long o2 = new Row("평일엔 한 시간만").status("SUPERSEDED").version(1).insert();
        long n = new Row("Unit 5까지 나감, 평일엔 두 시간").insert();
        long c1 = replacedChange(o1, n, true);
        long c2 = replacedChange(o2, n, true);

        // 묶음 밖의 뒤 변경(새 기억으로 다른 기억을 또 바꿈)이 있으면 묶음을 되살리지 않는다.
        long o3 = new Row("주말엔 쉬기").status("SUPERSEDED").version(1).insert();
        long c3 = replacedChange(o3, n, false);
        assertThat(conflictReason(() -> changeService.restore(USER, c1))).isEqualTo("LATER_CHANGE");
        jdbc.update("DELETE FROM user_context_changes WHERE change_id = ?", c3);

        assertThat(changeService.recentChanges(USER, null, null))
                .filteredOn(v -> v.changeId() == c1 || v.changeId() == c2)
                .extracting(UserContextChangeService.ChangeView::restorable).containsExactly(true, true);

        UserContextChangeService.Restored restored = changeService.restore(USER, c2);

        assertThat(restored.undoneChangeIds()).containsExactly(c1, c2);
        assertThat(restored.archivedContextId()).isEqualTo(n);
        assertThat(restored.context().getContextId()).isEqualTo(o2);
        assertThat(row(o1).getStatus()).isEqualTo(UserContextStatus.ACTIVE);
        assertThat(row(o2).getStatus()).isEqualTo(UserContextStatus.ACTIVE);
        assertThat(row(n).getStatus()).isEqualTo(UserContextStatus.ARCHIVED);
        assertThat(conflictReason(() -> changeService.restore(USER, c1))).isEqualTo("UNDONE");
    }

    @Test
    void 상담_턴의_교체_거두기_둘_다_남김이_이력에_남고_같은_새_말로_바꾼_두_줄은_함께_되살린다() {
        LocalDateTime d1 = LocalDateTime.of(2026, 12, 1, 21, 0);
        LocalDateTime d5 = LocalDateTime.of(2026, 12, 5, 21, 0);
        long oldRule = new Row("앞으로 아침엔 공부 안 해").said(d1).message(100L).insert();
        long morningOff = new Row("오전엔 쉬기").said(d1).message(100L).insert();
        long draftOnly = new Row("이번 초안만 가볍게").said(d1).message(100L).insert();
        long evenings = new Row("평일 저녁엔 영어").said(d1).message(100L).insert();
        String said = "앞으로는 아침에도 공부할게. 오전에도 할게. 초안 얘기는 잊어줘. 이번 주는 평일 저녁엔 수학";

        // 한 줄에 replaces는 하나 — 같은 새 말로 두 기억을 바꾸려면 두 줄을 쓴다.
        UserContextService.TurnSave turn = userContextService.saveTurn(USER, 200L, said, List.of(
                op("앞으로는 아침에도 공부할게", "앞으로는 아침에도 공부할게", null, null, oldRule),
                op("앞으로는 아침에도 공부할게", "오전에도 할게", null, null, morningOff),
                op(null, "초안 얘기는 잊어줘", null, null, draftOnly),
                op("이번 주는 평일 저녁엔 수학", "이번 주는 평일 저녁엔 수학", MON, SUN, evenings)),
                5, d5, null, null, true);

        assertThat(turn.changes()).extracting(UserContextService.TurnChange::kind)
                .containsExactly("REPLACED", "REPLACED", "ARCHIVED", "KEPT_BOTH");
        long n = turn.changes().get(0).newContextId();
        assertThat(turn.changes().get(1).newContextId()).isEqualTo(n);
        assertThat(row(oldRule).getStatus()).isEqualTo(UserContextStatus.SUPERSEDED);
        assertThat(row(morningOff).getStatus()).isEqualTo(UserContextStatus.SUPERSEDED);
        assertThat(row(draftOnly).getStatus()).isEqualTo(UserContextStatus.ARCHIVED);
        assertThat(row(evenings).getStatus()).isEqualTo(UserContextStatus.ACTIVE); // 이번 주 말은 상시 규칙을 덮지 못한다
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM user_context_changes WHERE user_id = ? AND action = 'REPLACED' "
                + "AND new_created = 1 AND new_context_id = ?", Integer.class, USER, n)).isEqualTo(2);

        UserContextChangeService.Restored restored = changeService.restore(USER, turn.changes().get(1).changeId());

        assertThat(restored.undoneChangeIds())
                .containsExactly(turn.changes().get(0).changeId(), turn.changes().get(1).changeId());
        assertThat(row(oldRule).getStatus()).isEqualTo(UserContextStatus.ACTIVE);
        assertThat(row(morningOff).getStatus()).isEqualTo(UserContextStatus.ACTIVE);
        assertThat(row(n).getStatus()).isEqualTo(UserContextStatus.ARCHIVED);

        changeService.restore(USER, turn.changes().get(2).changeId());
        assertThat(row(draftOnly).getStatus()).isEqualTo(UserContextStatus.ACTIVE);
    }

    @Test
    void 같은_턴의_다음_줄이_새_기억의_근거를_올려도_앞_줄의_교체와_한_묶음으로_되살린다() {
        LocalDateTime d1 = LocalDateTime.of(2026, 12, 1, 21, 0);
        LocalDateTime d5 = LocalDateTime.of(2026, 12, 5, 21, 0);
        long a = new Row("앞으로 아침엔 공부 안 해").said(d1).message(100L).insert();
        long b = new Row("오전엔 쉬기").said(d1).message(100L).insert();
        String said = "아침에도 공부할 수 있을 것 같아. 오전에도 할게. 앞으로는 아침에도 공부할게";

        // 추정으로 생긴 새 기억 → 자기평가로 A를 바꿈 → 같은 말을 확인된 말로 올리며(판이 오른다) B를 바꿈.
        UserContextService.TurnSave turn = userContextService.saveTurn(USER, 200L, said, List.of(
                op(ContextEvidenceType.INFERRED, "앞으로는 아침에도 공부할게", null, null),
                op(ContextEvidenceType.SELF_REPORT, "앞으로는 아침에도 공부할게", "아침에도 공부할 수 있을 것 같아", a),
                op(ContextEvidenceType.STATED, "앞으로는 아침에도 공부할게", "오전에도 할게", b)),
                5, d5, null, null, true);

        assertThat(turn.changes()).extracting(UserContextService.TurnChange::kind).containsExactly("REPLACED", "REPLACED");
        long n = turn.changes().get(0).newContextId();
        assertThat(row(n).getEvidenceType()).isEqualTo(ContextEvidenceType.STATED);
        // 두 이력 모두 턴이 끝난 뒤의 새 기억 판을 적었다.
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM user_context_changes WHERE user_id = ? AND new_context_id = ? "
                + "AND new_created = 1 AND new_context_version = ?", Integer.class, USER, n, row(n).getVersion()))
                .isEqualTo(2);

        UserContextChangeService.Restored restored = changeService.restore(USER, turn.changes().get(0).changeId());

        assertThat(restored.undoneChangeIds()).hasSize(2);
        assertThat(row(a).getStatus()).isEqualTo(UserContextStatus.ACTIVE);
        assertThat(row(b).getStatus()).isEqualTo(UserContextStatus.ACTIVE);
        assertThat(row(n).getStatus()).isEqualTo(UserContextStatus.ARCHIVED);
    }

    @Test
    void 자료_원문을_실은_턴은_교체도_거두기도_하지_않고_더하기만_한다() {
        LocalDateTime d1 = LocalDateTime.of(2026, 12, 1, 21, 0);
        LocalDateTime d5 = LocalDateTime.of(2026, 12, 5, 21, 0);
        long oldRule = new Row("앞으로 아침엔 공부 안 해").said(d1).message(100L).insert();
        long draftOnly = new Row("이번 초안만 가볍게").said(d1).message(100L).insert();

        UserContextService.TurnSave turn = userContextService.saveTurn(USER, 200L,
                "앞으로는 아침에도 공부할게. 초안 얘기는 잊어줘", List.of(
                        op("앞으로는 아침에도 공부할게", "앞으로는 아침에도 공부할게", null, null, oldRule),
                        op(null, "초안 얘기는 잊어줘", null, null, draftOnly)),
                5, d5, null, null, false);

        assertThat(turn.saved()).hasSize(1);
        assertThat(turn.changes()).extracting(UserContextService.TurnChange::kind).containsExactly("KEPT_BOTH");
        assertThat(row(oldRule).getStatus()).isEqualTo(UserContextStatus.ACTIVE);
        assertThat(row(draftOnly).getStatus()).isEqualTo(UserContextStatus.ACTIVE);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM user_context_changes WHERE user_id = ?", Integer.class,
                USER)).isZero();
    }

    @Test
    void 같은_사용자의_두_턴이_과목_없는_같은_말을_동시에_저장해도_하나만_남는다() throws Exception {
        String said = "평일엔 9시부터 근무야";
        LocalDateTime at = LocalDateTime.of(2026, 12, 7, 21, 0);
        CountDownLatch go = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            List<Future<UserContextService.TurnSave>> futures = new ArrayList<>();
            for (long message : new long[]{9_100_001L, 9_100_002L}) {
                futures.add(pool.submit(() -> {
                    go.await(10, TimeUnit.SECONDS);
                    return userContextService.saveTurn(USER, message, said, List.of(new UserContextService.AutoSave(
                                    "평일엔 9시부터 근무", ContextEvidenceType.STATED, null, null, null, "평일엔 9시부터 근무")),
                            5, at, null, null, true);
                }));
            }
            go.countDown();
            for (Future<UserContextService.TurnSave> f : futures) {
                f.get(30, TimeUnit.SECONDS);
            }
        } finally {
            pool.shutdownNow();
        }

        List<Map<String, Object>> live = jdbc.queryForList("SELECT source_message_id, first_source_message_id FROM "
                + "user_contexts WHERE user_id = ? AND status IN ('ACTIVE', 'STALE')", USER);
        assertThat(live).hasSize(1);
        // 같은 시각이면 번호가 큰 메시지가 마지막 출처이고, 처음 말한 메시지는 먼저 저장한 쪽 그대로다.
        assertThat(((Number) live.get(0).get("source_message_id")).longValue()).isEqualTo(9_100_002L);
        assertThat(((Number) live.get(0).get("first_source_message_id")).longValue()).isIn(9_100_001L, 9_100_002L);
    }

    // ===== 고정 자료 =====

    /** 기억 한 줄. 갱신 시각은 minutesAgo분 전(DB 시각), 기본은 조용한 시간이 지난 두 시간 전. */
    private final class Row {
        private final String content;
        private long user = USER;
        private String source = "CONSULT_AUTO";
        private String evidence = "STATED";
        private String kind;
        private String status = "ACTIVE";
        private int version;
        private Integer checked;
        private LocalDate start;
        private LocalDate end;
        private LocalDateTime said;
        private Long message;
        private Long firstMessage;
        private int minutesAgo = 120;

        Row(String content) {
            this.content = content;
        }

        Row user(long v) {
            user = v;
            return this;
        }

        Row source(String v) {
            source = v;
            return this;
        }

        Row kind(String v) {
            kind = v;
            return this;
        }

        Row status(String v) {
            status = v;
            return this;
        }

        Row version(int v) {
            version = v;
            return this;
        }

        Row checked(Integer v) {
            checked = v;
            return this;
        }

        Row scope(LocalDate s, LocalDate e) {
            start = s;
            end = e;
            return this;
        }

        Row said(LocalDateTime v) {
            said = v;
            return this;
        }

        Row message(Long v) {
            message = v;
            return this;
        }

        Row firstMessage(Long v) {
            firstMessage = v;
            return this;
        }

        Row minutesAgo(int v) {
            minutesAgo = v;
            return this;
        }

        long insert() {
            KeyHolder keys = new GeneratedKeyHolder();
            jdbc.update(c -> {
                PreparedStatement ps = c.prepareStatement("INSERT INTO user_contexts (user_id, content, content_key, "
                        + "status, source_type, evidence_type, fact_kind, scope_start, scope_end, source_message_id, "
                        + "first_source_message_id, said_at, version, cleanup_checked_version, created_at, updated_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, NOW() - INTERVAL ? MINUTE, "
                        + "NOW() - INTERVAL ? MINUTE)", Statement.RETURN_GENERATED_KEYS);
                ps.setLong(1, user);
                ps.setString(2, content);
                ps.setString(3, UserContextService.contentKey(content));
                ps.setString(4, status);
                ps.setString(5, source);
                ps.setString(6, evidence);
                ps.setString(7, kind);
                ps.setObject(8, start);
                ps.setObject(9, end);
                ps.setObject(10, message);
                ps.setObject(11, firstMessage != null ? firstMessage : message);
                ps.setObject(12, said == null ? null : Timestamp.valueOf(said));
                ps.setInt(13, version);
                ps.setObject(14, checked);
                ps.setInt(15, minutesAgo);
                ps.setInt(16, minutesAgo);
                return ps;
            }, keys);
            return Objects.requireNonNull(keys.getKey()).longValue();
        }
    }

    private MemoryCleanupRun newRun(long userId) {
        return MemoryCleanupRun.builder().userId(userId).leaseOwner("db-test").candidateCount(1).referenceCount(0)
                .model("m").build();
    }

    private long conversation(long userId) {
        KeyHolder keys = new GeneratedKeyHolder();
        jdbc.update(c -> {
            PreparedStatement ps = c.prepareStatement("INSERT INTO ai_conversations (user_id, scope) VALUES (?, 'PLAN')",
                    Statement.RETURN_GENERATED_KEYS);
            ps.setLong(1, userId);
            return ps;
        }, keys);
        return Objects.requireNonNull(keys.getKey()).longValue();
    }

    private long message(long conversationId, String role, String content) {
        KeyHolder keys = new GeneratedKeyHolder();
        jdbc.update(c -> {
            PreparedStatement ps = c.prepareStatement("INSERT INTO ai_messages (conversation_id, user_id, role, content) "
                    + "VALUES (?, ?, ?, ?)", Statement.RETURN_GENERATED_KEYS);
            ps.setLong(1, conversationId);
            ps.setLong(2, USER);
            ps.setString(3, role);
            ps.setString(4, content);
            return ps;
        }, keys);
        return Objects.requireNonNull(keys.getKey()).longValue();
    }

    private UserContext row(long id) {
        return contextMapper.findByIdAndUserId(id, USER);
    }

    private LocalDateTime updatedAt(long id) {
        return jdbc.queryForObject("SELECT updated_at FROM user_contexts WHERE context_id = ?", LocalDateTime.class, id);
    }

    private List<Long> due(int quiet, int backoff, int daily) {
        return cleanupMapper.findDueUsers(quiet, backoff, daily, 100_000);
    }

    private int runCount() {
        return Objects.requireNonNull(jdbc.queryForObject("SELECT COUNT(*) FROM memory_cleanup_runs WHERE user_id = ?",
                Integer.class, USER));
    }

    /** 상담 출력의 기억 한 줄(과목 없음, 사용자의 말). text가 null이면 거두기. */
    private static UserContextService.AutoSave op(String text, String quote, LocalDate start, LocalDate end,
                                                  Long replaces) {
        return new UserContextService.AutoSave(text, ContextEvidenceType.STATED, null, start, end, quote, null, null,
                null, null, null, replaces);
    }

    /** 근거 종류를 고른 기억 한 줄(과목·기간 없음). */
    private static UserContextService.AutoSave op(ContextEvidenceType type, String text, String quote, Long replaces) {
        return new UserContextService.AutoSave(text, type, null, null, null, quote, null, null, null, null, null,
                replaces);
    }

    /** 교체 이력 한 줄(판은 지금 행의 판 — 교체 직후 그대로라고 본다). */
    private long replacedChange(long oldId, long newId, boolean created) {
        UserContextChange c = UserContextChange.builder().userId(USER).contextId(oldId).newContextId(newId)
                .newCreated(created).action(UserContextChange.REPLACED).actor(UserContextChange.ACTOR_USER)
                .prevStatus("ACTIVE").contextVersion(row(oldId).getVersion())
                .newContextVersion(row(newId).getVersion()).build();
        changeMapper.insert(c);
        return c.getChangeId();
    }

    private static String conflictReason(Runnable call) {
        try {
            call.run();
        } catch (ConflictException e) {
            Object details = ((BusinessException) e).getDetails();
            return details instanceof Map<?, ?> m ? String.valueOf(m.get("reason")) : null;
        }
        throw new AssertionError("409가 나야 한다");
    }

    private long changeIdOf(long contextId, String action) {
        return Objects.requireNonNull(jdbc.queryForObject("SELECT change_id FROM user_context_changes WHERE user_id = ? "
                + "AND context_id = ? AND action = ?", Long.class, USER, contextId, action));
    }

    private static List<Long> ids(List<UserContext> rows) {
        return rows.stream().map(UserContext::getContextId).toList();
    }

    private static List<Long> lineIds(List<MemoryCleanupMapper.SourceLine> lines) {
        return lines.stream().map(MemoryCleanupMapper.SourceLine::messageId).toList();
    }

    private static boolean truthy(Object v) {
        if (v instanceof Boolean b) {
            return b;
        }
        return v instanceof Number n && n.intValue() != 0;
    }
}
