package com.jungwoo.project.memo.ai.turn;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jungwoo.project.memo.ai.change.ChangeBundleService;
import com.jungwoo.project.memo.ai.change.ChangeCheck;
import com.jungwoo.project.memo.ai.change.ChangeModule;
import com.jungwoo.project.memo.ai.change.ChangeOp;
import com.jungwoo.project.memo.ai.change.ChangeRegistry;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 대화 2176(2026-11-29): 이전 턴 제안(19:20까지로 옮기기)이 적용 전인 대상은 다시 제안할 수 없어서, "새벽 3시까지로 늘려 다시 정리해줘"가
 * 재배치되지 못하고 분량만 줄이는 옛 조정 경로로 넘어갔다. 이제 같은 대상의 새 제안은 받아서 이전 제안을 대체한다.
 */
class ProposeChangeToolTest {

    private final ObjectMapper json = new ObjectMapper();

    private static ChangeOp op(String key, String summary) {
        ChangeOp op = mock(ChangeOp.class);
        when(op.targetKey()).thenReturn(key);
        when(op.summary()).thenReturn(summary);
        when(op.type()).thenReturn("EXECUTION_MOVE");
        return op;
    }

    private ProposeChangeTool tool(ChangeOp op) {
        ChangeModule module = mock(ChangeModule.class);
        when(module.opTypes()).thenReturn(Map.of("EXECUTION_MOVE", ChangeOp.class));
        when(module.fromToolArgs(eq("EXECUTION_MOVE"), any())).thenReturn(op);
        when(module.linked(any(), any())).thenReturn(List.of());
        ChangeRegistry registry = mock(ChangeRegistry.class);
        when(registry.knows("EXECUTION_MOVE")).thenReturn(true);
        when(registry.modules()).thenReturn(List.of(module));
        ChangeBundleService bundles = mock(ChangeBundleService.class);
        when(bundles.safeCheck(any(), any())).thenReturn(ChangeCheck.ok(op));
        return new ProposeChangeTool(registry, bundles);
    }

    private JsonNode call(ProposeChangeTool tool, TurnWorkspace ws) throws Exception {
        return json.readTree(tool.call(ws, json.readTree("{\"op\":\"EXECUTION_MOVE\",\"args\":{\"executionItemId\":1}}")));
    }

    @Test
    void 이전_턴에_제안된_대상도_다시_제안할_수_있고_함께_닫히는_변경을_알려_준다() throws Exception {
        TurnWorkspace ws = new TurnWorkspace(1L, 2L, 3L, LocalDate.of(2026, 11, 29),
                LocalDate.of(2026, 11, 29).atTime(17, 41), List.of());
        ws.pending("execution:1", "자료구조 → 11/29 17:40~17:52로 옮기기", 13L);
        ws.pending("execution:2", "빅데이터분석 → 11/29 17:52~18:04로 옮기기", 13L);

        JsonNode out = call(tool(op("execution:1", "자료구조 → 11/29 23:00~23:30로 옮기기")), ws);

        assertThat(out.path("result").asText()).isEqualTo("OK");
        assertThat(out.path("replaces").asText()).isNotBlank();
        assertThat(out.path("closedWithPrevious")).hasSize(1);
        assertThat(out.path("closedWithPrevious").get(0).asText()).contains("빅데이터분석");
        assertThat(ws.staged()).hasSize(1);
    }

    @Test
    void 이번_턴에_이미_올린_대상은_여전히_하나만_받는다() throws Exception {
        TurnWorkspace ws = new TurnWorkspace(1L, 2L, 3L, LocalDate.of(2026, 11, 29),
                LocalDate.of(2026, 11, 29).atTime(17, 41), List.of());
        ProposeChangeTool tool = tool(op("execution:1", "자료구조 → 11/29 23:00~23:30로 옮기기"));
        call(tool, ws);

        JsonNode second = call(tool, ws);

        assertThat(second.path("result").asText()).isEqualTo(ChangeCheck.CONFLICT);
        assertThat(ws.staged()).hasSize(1);
    }
}
