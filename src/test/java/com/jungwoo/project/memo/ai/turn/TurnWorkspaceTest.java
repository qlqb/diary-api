package com.jungwoo.project.memo.ai.turn;

import com.jungwoo.project.memo.ai.change.ChangeOp;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Codex 코드 리뷰 2회차(2026-10-26): 철회 뒤 번호 재사용 금지, 도구 결과 길이 상한. */
class TurnWorkspaceTest {

    private static TurnWorkspace ws() {
        return new TurnWorkspace(1L, 2L, 3L, LocalDate.of(2026, 10, 26), LocalDate.of(2026, 10, 26).atTime(10, 0), List.of());
    }

    private static ChangeOp op(String key) {
        ChangeOp op = mock(ChangeOp.class);
        when(op.targetKey()).thenReturn(key);
        return op;
    }

    @Test
    void 철회한_번호는_다시_쓰지_않는다() {
        TurnWorkspace ws = ws();
        ws.stage(op("a"), true, "PROPOSED", null, null);
        TurnWorkspace.Staged second = ws.stage(op("b"), true, "PROPOSED", null, null);
        ws.withdraw(1);
        TurnWorkspace.Staged third = ws.stage(op("c"), true, "PROPOSED", null, null);
        assertThat(third.no()).isEqualTo(3);
        ws.withdraw(3);
        assertThat(ws.staged()).extracting(TurnWorkspace.Staged::no).containsExactly(second.no());
    }

    /**
     * 대화 2176(2026-11-29): 19:20까지로 6개를 옮기는 안이 적용 전인 채로 "새벽 3시까지로 늘려 다시 정리해줘"가 왔다. 같은 대상을 다시
     * 제안하면 이전 묶음이 통째로 대체되고, 다른 묶음의 적용 전 변경은 그대로 남는다.
     */
    @Test
    void 적용_전_대상을_다시_제안하면_그_묶음이_대체되고_다른_묶음은_남는다() {
        TurnWorkspace ws = ws();
        ws.pending("execution:1", "자료구조 → 17:40로 옮기기", 13L);
        ws.pending("execution:2", "빅데이터 → 17:52로 옮기기", 13L);
        ws.pending("routine:9", "근무 빼기", 12L);
        assertThat(ws.pendingSummaries()).hasSize(3);
        assertThat(ws.replacedSummaries()).isEmpty();

        assertThat(ws.closedAlongWith("execution:1")).containsExactly("빅데이터 → 17:52로 옮기기");
        ws.stage(op("execution:1"), true, "PROPOSED", null, null);

        assertThat(ws.replacedSummaries()).containsExactly("자료구조 → 17:40로 옮기기", "빅데이터 → 17:52로 옮기기");
        assertThat(ws.pendingSummaries()).containsExactly("근무 빼기");
        // 같은 묶음의 나머지도 다시 제안하면 더 닫힐 것이 없다
        assertThat(ws.closedAlongWith("execution:2")).isEmpty();
    }

    @Test
    void 도구_결과는_상한까지만_남기고_잘렸다고_표시한다() {
        TurnWorkspace ws = ws();
        // 상한이 바뀌어도 넘치게 넣는다(2026-12-05에 12000자 → 60000자로 올렸다)
        String big = "x".repeat(1400);
        for (int i = 0; i < TurnWorkspace.MAX_DETAIL_CHARS / 1400 + 3; i++) {
            ws.detail("find_schedule", big);
        }
        List<String> d = ws.details();
        assertThat(d.get(d.size() - 1)).startsWith("(이후 도구 결과");
        assertThat(d.stream().filter(s -> s.startsWith("(이후")).count()).isEqualTo(1);
        assertThat(d.stream().mapToInt(String::length).sum()).isLessThan(TurnWorkspace.MAX_DETAIL_CHARS + 100);
    }
}
