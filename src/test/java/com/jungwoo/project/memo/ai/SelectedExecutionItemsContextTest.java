package com.jungwoo.project.memo.ai;

import com.jungwoo.project.memo.execution.ExecutionItemMapper;
import com.jungwoo.project.memo.execution.domain.ExecutionItem;
import com.jungwoo.project.memo.execution.domain.ExecutionPriority;
import com.jungwoo.project.memo.execution.domain.ExecutionStatus;
import com.jungwoo.project.memo.execution.domain.PlacementType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * [일정표에서 고른 일정] 블록의 계약. 화면이 보낸 id는 믿지 않는다 — 요청한 사용자의 지우지 않은 항목만 싣고, 실을 것이 없으면
 * 오류 없이 블록이 없다.
 */
@ExtendWith(MockitoExtension.class)
class SelectedExecutionItemsContextTest {

    private static final Long USER_ID = 2L;
    private static final LocalDate TODAY = LocalDate.of(2026, 12, 5);
    private static final LocalDateTime NOW = TODAY.atTime(19, 40);
    private static final LocalDate UNTIL = LocalDate.of(2026, 12, 6);

    @Mock
    private ExecutionItemMapper executionItemMapper;

    @InjectMocks
    private SelectedExecutionItemsContext context;

    @Test
    void 고른_항목이_날짜_시각_순으로_기간_끝과_함께_실린다() {
        when(executionItemMapper.findByIdAndUserId(13818L, USER_ID))
                .thenReturn(timed(13818L, "자료구조 · 9주차 자료 훑기", TODAY, 10, 20, 60));
        when(executionItemMapper.findByIdAndUserId(13812L, USER_ID))
                .thenReturn(timed(13812L, "빅데이터분석 · 10주차 자료 훑기", TODAY.minusDays(2), 15, 0, 60));
        when(executionItemMapper.findByIdAndUserId(13834L, USER_ID))
                .thenReturn(untimed(13834L, "자료구조 · 13주차 자료 훑기 (남은 분량)", UNTIL, 41));

        // 화면이 보낸 순서(고른 순서)와 상관없이 날짜·시각 순이다.
        String block = context.block(USER_ID, List.of(13834L, 13818L, 13812L), UNTIL, NOW);

        assertThat(block).startsWith("[일정표에서 고른 일정] 사용자가 일정표에서 직접 고른 할 일 3개(합계 161분)다.");
        assertThat(block).contains("다시 배치할 기간: 지금부터 2026-12-06(일) 끝까지.\n");
        // 항목 줄은 다른 블록과 같은 모양이다 — 같은 #번호로 변경을 제안한다.
        String first = "- #13812 2026-12-03 15:00~16:00 빅데이터분석 · 10주차 자료 훑기 [PLANNED, MUST, 60분, 예정 시간 지남]\n";
        String second = "- #13818 2026-12-05 10:20~11:20 자료구조 · 9주차 자료 훑기 [PLANNED, MUST, 60분, 예정 시간 지남]\n";
        String third = "- #13834 2026-12-06 (시각 미정) 자료구조 · 13주차 자료 훑기 (남은 분량) [PLANNED, MUST, 41분]\n";
        assertThat(block).contains(first).contains(second).contains(third);
        assertThat(block.indexOf(first)).isLessThan(block.indexOf(second));
        assertThat(block.indexOf(second)).isLessThan(block.indexOf(third));
        assertThat(block).doesNotContain("싣지 못했다").endsWith("\n");
    }

    /** (2026-12-08, 설계 23번) 계획 때 건 관계를 줄 끝에 적는다 — 상담이 "시험 전" 항목을 시험 뒤로 옮기지 않게. */
    @Test
    void 관계가_걸린_항목은_줄_끝에_관계를_적는다() {
        com.jungwoo.project.memo.relation.ScheduleRelationService relations =
                mock(com.jungwoo.project.memo.relation.ScheduleRelationService.class);
        org.springframework.test.util.ReflectionTestUtils.setField(context, "scheduleRelationService", relations);
        when(executionItemMapper.findByIdAndUserId(13818L, USER_ID))
                .thenReturn(timed(13818L, "자료구조 · 9주차 자료 훑기", TODAY, 10, 20, 60));
        when(relations.notesForItems(eq(USER_ID), eq(List.of(13818L)), eq(NOW)))
                .thenReturn(Map.of(13818L, "자료구조 시험(12/8 화 14:00) 전"));

        String block = context.block(USER_ID, List.of(13818L), UNTIL, NOW);

        assertThat(block).contains("- #13818 2026-12-05 10:20~11:20 자료구조 · 9주차 자료 훑기 "
                + "[PLANNED, MUST, 60분, 예정 시간 지남, 관계: 자료구조 시험(12/8 화 14:00) 전]\n");
    }

    @Test
    void 관계를_못_읽어도_블록은_관계_없이_실린다() {
        com.jungwoo.project.memo.relation.ScheduleRelationService relations =
                mock(com.jungwoo.project.memo.relation.ScheduleRelationService.class);
        org.springframework.test.util.ReflectionTestUtils.setField(context, "scheduleRelationService", relations);
        when(executionItemMapper.findByIdAndUserId(13818L, USER_ID))
                .thenReturn(timed(13818L, "자료구조 · 9주차 자료 훑기", TODAY, 10, 20, 60));
        when(relations.notesForItems(any(), any(), any())).thenThrow(new IllegalStateException("관계 조회 실패"));

        String block = context.block(USER_ID, List.of(13818L), UNTIL, NOW);

        assertThat(block).contains("- #13818 2026-12-05 10:20~11:20 자료구조 · 9주차 자료 훑기 [PLANNED, MUST, 60분, 예정 시간 지남]\n");
    }

    @Test
    void 고른_것이_없으면_조회하지_않고_블록이_없다() {
        assertThat(context.block(USER_ID, null, UNTIL, NOW)).isEmpty();
        assertThat(context.block(USER_ID, List.of(), UNTIL, NOW)).isEmpty();
        verifyNoInteractions(executionItemMapper);
    }

    @Test
    void 남의_항목과_지운_항목은_빼고_몇_개가_빠졌는지_적는다() {
        when(executionItemMapper.findByIdAndUserId(1L, USER_ID)).thenReturn(timed(1L, "웹서버 · 9주차", TODAY, 13, 0, 60));
        // 2는 다른 사용자의 항목이라 조회 조건(user_id)에서 걸러진다. 3은 지운 항목이다.
        when(executionItemMapper.findByIdAndUserId(2L, USER_ID)).thenReturn(null);
        ExecutionItem deleted = timed(3L, "지운 항목", TODAY, 14, 0, 60);
        deleted.setIsDeleted(true);
        when(executionItemMapper.findByIdAndUserId(3L, USER_ID)).thenReturn(deleted);

        // 같은 id가 두 번 와도 한 번만 싣고, null은 건너뛴다.
        String block = context.block(USER_ID, Arrays.asList(1L, 2L, 3L, 1L, null), UNTIL, NOW);

        assertThat(block).contains("할 일 1개(합계 60분)").contains("- #1 ");
        assertThat(block).doesNotContain("- #2 ").doesNotContain("- #3 ");
        assertThat(block).contains("(화면이 보낸 것 중 2개는 지워졌거나 찾을 수 없어 싣지 못했다)\n");
    }

    @Test
    void 실을_항목이_하나도_없으면_블록이_없다() {
        when(executionItemMapper.findByIdAndUserId(anyLong(), eq(USER_ID))).thenReturn(null);

        assertThat(context.block(USER_ID, List.of(7L, 8L), UNTIL, NOW)).isEmpty();
    }

    @Test
    void 기간_끝이_없으면_그_줄만_빠진다() {
        when(executionItemMapper.findByIdAndUserId(1L, USER_ID)).thenReturn(timed(1L, "웹서버 · 9주차", TODAY, 21, 0, 60));

        String block = context.block(USER_ID, List.of(1L), null, NOW);

        assertThat(block).contains("- #1 2026-12-05 21:00~22:00 웹서버 · 9주차 [PLANNED, MUST, 60분]\n");
        assertThat(block).doesNotContain("다시 배치할 기간");
    }

    @Test
    void 상한을_넘는_항목은_싣지_못한_개수로만_적는다() {
        when(executionItemMapper.findByIdAndUserId(anyLong(), eq(USER_ID)))
                .thenAnswer(call -> timed(call.getArgument(0), "항목", TODAY, 21, 0, 10));
        List<Long> ids = new ArrayList<>();
        for (long id = 1; id <= SelectedExecutionItemsContext.MAX_ITEMS + 3; id++) {
            ids.add(id);
        }

        String block = context.block(USER_ID, ids, UNTIL, NOW);

        assertThat(block).contains("할 일 " + SelectedExecutionItemsContext.MAX_ITEMS + "개(");
        assertThat(block).contains("(화면이 보낸 것 중 3개는 지워졌거나 찾을 수 없어 싣지 못했다)\n");
    }

    @Test
    void 조회가_실패하면_예외_없이_블록이_없다() {
        when(executionItemMapper.findByIdAndUserId(any(), any())).thenThrow(new IllegalStateException("DB"));

        assertThat(context.block(USER_ID, List.of(1L), UNTIL, NOW)).isEmpty();
    }

    // ===== 픽스처 =====

    private ExecutionItem timed(Long id, String title, LocalDate date, int hour, int minute, int minutes) {
        return ExecutionItem.builder()
                .executionItemId(id).userId(USER_ID).title(title)
                .placementType(PlacementType.TIME_FIXED)
                .scheduledDate(date)
                .scheduledStartAt(date.atTime(hour, minute))
                .scheduledEndAt(date.atTime(hour, minute).plusMinutes(minutes))
                .expectedMinutes(minutes)
                .status(ExecutionStatus.PLANNED)
                .priority(ExecutionPriority.MUST)
                .build();
    }

    private ExecutionItem untimed(Long id, String title, LocalDate date, int minutes) {
        return ExecutionItem.builder()
                .executionItemId(id).userId(USER_ID).title(title)
                .placementType(PlacementType.DATE_ONLY)
                .scheduledDate(date)
                .expectedMinutes(minutes)
                .status(ExecutionStatus.PLANNED)
                .priority(ExecutionPriority.MUST)
                .build();
    }
}
