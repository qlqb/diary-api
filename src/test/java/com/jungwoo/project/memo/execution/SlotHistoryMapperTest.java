package com.jungwoo.project.memo.execution;

import com.jungwoo.project.memo.execution.domain.ExecutionItem;
import com.jungwoo.project.memo.execution.domain.ExecutionOriginType;
import com.jungwoo.project.memo.execution.domain.ExecutionPriority;
import com.jungwoo.project.memo.execution.domain.ExecutionRecord;
import com.jungwoo.project.memo.execution.domain.ExecutionRecordOutcome;
import com.jungwoo.project.memo.execution.domain.ExecutionStatus;
import com.jungwoo.project.memo.execution.domain.PlacementType;
import com.jungwoo.project.memo.execution.dto.SlotHistoryRow;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * findSlotHistoryRows의 SQL을 실제 로컬 DB에 대고 검증한다. 테스트는 사용자 DB(memo)가 아니라 스키마만 복제한
 * memo_test에 붙는다(build.gradle). 테스트가 만든 과목·조각은 제목이 'SHT-'로 시작하고 앞뒤로 지운다.
 * CI에서는 -PexcludeDbTests로 제외된다.
 *
 * 증명할 것: 기간 안에 시작한 시각 정한 조각의 기록을 결과와 상관없이 전부 잡고(최신 1건 고르기는 서비스 몫),
 * 지운 조각·기간 밖·다른 과목은 잡지 않는다.
 */
@SpringBootTest
class SlotHistoryMapperTest {

    private static final LocalDateTime FROM = LocalDateTime.parse("2031-03-01T00:00:00");
    private static final LocalDateTime TO = LocalDateTime.parse("2031-03-29T00:00:00");

    @Autowired
    private ExecutionItemMapper executionItemMapper;
    @Autowired
    private ExecutionRecordMapper executionRecordMapper;
    @Autowired
    private DataSource dataSource;

    private long[] userAndCourse;

    /** 앞선 실행이 도중에 끊겨 남긴 행이 있어도 결과가 흔들리지 않게 시작할 때도 지운다. */
    @BeforeEach
    void cleanBefore() throws Exception {
        cleanUp();
    }

    @AfterEach
    void cleanUp() throws Exception {
        try (Connection conn = dataSource.getConnection()) {
            try (PreparedStatement ps = conn.prepareStatement(
                    "DELETE r FROM execution_records r JOIN execution_items i ON i.execution_item_id = r.execution_item_id"
                            + " WHERE i.title LIKE 'SHT-%'")) {
                ps.executeUpdate();
            }
            try (PreparedStatement ps = conn.prepareStatement("DELETE FROM execution_items WHERE title LIKE 'SHT-%'")) {
                ps.executeUpdate();
            }
            try (PreparedStatement ps = conn.prepareStatement("DELETE FROM courses WHERE title LIKE 'SHT-%'")) {
                ps.executeUpdate();
            }
        }
        userAndCourse = null;
    }

    @Test
    void 기간_안_시각_정한_조각의_기록을_결과와_상관없이_잡는다() {
        long kept = item("SHT-잡힘", "2031-03-06T19:00:00", 180, false);
        record(kept, ExecutionRecordOutcome.COMPLETED, 100);
        long partial = item("SHT-부분", "2031-03-13T19:00:00", 120, false);
        record(partial, ExecutionRecordOutcome.PARTIAL, 50);

        long deleted = item("SHT-지운조각", "2031-03-20T19:00:00", 60, true);
        record(deleted, ExecutionRecordOutcome.COMPLETED, 60);
        long notDone = item("SHT-안함", "2031-03-20T20:00:00", 60, false);
        record(notDone, ExecutionRecordOutcome.NOT_DONE, null);
        long unknown = item("SHT-모름", "2031-03-21T19:00:00", 60, false);
        record(unknown, ExecutionRecordOutcome.COMPLETED, null);
        long outside = item("SHT-기간밖", "2031-03-29T19:00:00", 60, false);
        record(outside, ExecutionRecordOutcome.COMPLETED, 60);

        List<SlotHistoryRow> rows = executionRecordMapper.findSlotHistoryRows(
                userAndCourse()[0], List.of(userAndCourse()[1]), FROM, TO);

        // 최신 1건을 고른 뒤 쓸 수 있는지 판단하려면 NOT_DONE·실제 시간 모름도 받아야 한다.
        assertThat(rows).extracting(SlotHistoryRow::getExecutionItemId).containsExactly(kept, partial, notDone, unknown);
        assertThat(rows).extracting(SlotHistoryRow::getOutcome).containsExactly("COMPLETED", "PARTIAL", "NOT_DONE", "COMPLETED");
        assertThat(rows.get(0).getExecutionRecordId()).isNotNull();
        SlotHistoryRow first = rows.get(0);
        assertThat(first.getCourseId()).isEqualTo(userAndCourse()[1]);
        assertThat(first.getScheduledStartAt()).isEqualTo(LocalDateTime.parse("2031-03-06T19:00:00"));
        assertThat(first.getScheduledEndAt()).isEqualTo(LocalDateTime.parse("2031-03-06T22:00:00"));
        assertThat(first.getExpectedMinutes()).isEqualTo(180);
        assertThat(first.getActualMinutes()).isEqualTo(100);
        assertThat(first.getRecordedAt()).isNotNull();
    }

    @Test
    void 다른_과목은_잡지_않는다() {
        long kept = item("SHT-이과목", "2031-03-06T19:00:00", 60, false);
        record(kept, ExecutionRecordOutcome.COMPLETED, 60);

        List<SlotHistoryRow> rows = executionRecordMapper.findSlotHistoryRows(
                userAndCourse()[0], List.of(-1L), FROM, TO);

        assertThat(rows).isEmpty();
    }

    // ===== fixture =====

    private long item(String title, String start, int minutes, boolean deleted) {
        LocalDateTime s = LocalDateTime.parse(start);
        ExecutionItem item = ExecutionItem.builder()
                .userId(userAndCourse()[0])
                .courseId(userAndCourse()[1])
                .title(title)
                .placementType(PlacementType.TIME_FIXED)
                .scheduledDate(s.toLocalDate())
                .scheduledStartAt(s)
                .scheduledEndAt(s.plusMinutes(minutes))
                .expectedMinutes(minutes)
                .status(ExecutionStatus.DONE)
                .priority(ExecutionPriority.SHOULD)
                .orderIndex(0)
                .originType(ExecutionOriginType.MANUAL)
                .modifiedAfterCreation(false)
                .version(0L)
                .isDeleted(deleted)
                .build();
        executionItemMapper.insert(item);
        return item.getExecutionItemId();
    }

    private void record(long executionItemId, ExecutionRecordOutcome outcome, Integer actual) {
        // PARTIAL은 남은 부분 조각이 있어야 한다(chk_execution_records_remaining). 남은 조각은 기록이 없어 결과에 안 잡힌다.
        Long remaining = outcome == ExecutionRecordOutcome.PARTIAL
                ? item("SHT-남은부분", "2031-03-14T19:00:00", 60, false) : null;
        executionRecordMapper.insert(ExecutionRecord.builder()
                .remainingExecutionItemId(remaining)
                .userId(userAndCourse()[0])
                .executionItemId(executionItemId)
                .outcome(outcome)
                .actualMinutes(actual)
                .completionPercent(outcome == ExecutionRecordOutcome.COMPLETED ? 100 : outcome == ExecutionRecordOutcome.PARTIAL ? 50 : 0)
                .build());
    }

    /** memo_test의 합성 사용자를 빌리고, 그 사용자의 과목을 하나 만든다(execution_items.course_id에 FK가 있다). */
    private long[] userAndCourse() {
        if (userAndCourse != null) {
            return userAndCourse;
        }
        try (Connection conn = dataSource.getConnection()) {
            long userId;
            try (PreparedStatement ps = conn.prepareStatement("SELECT user_id FROM users ORDER BY user_id LIMIT 1");
                 ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new IllegalStateException("users 테이블이 비어 있어 테스트할 수 없다");
                }
                userId = rs.getLong(1);
            }
            try (PreparedStatement ps = conn.prepareStatement(
                    "INSERT INTO courses (user_id, title, status) VALUES (?, 'SHT-과목', 'ACTIVE')", Statement.RETURN_GENERATED_KEYS)) {
                ps.setLong(1, userId);
                ps.executeUpdate();
                try (ResultSet keys = ps.getGeneratedKeys()) {
                    keys.next();
                    userAndCourse = new long[]{userId, keys.getLong(1)};
                }
            }
            return userAndCourse;
        } catch (Exception e) {
            throw new IllegalStateException("테스트 준비 실패", e);
        }
    }
}
