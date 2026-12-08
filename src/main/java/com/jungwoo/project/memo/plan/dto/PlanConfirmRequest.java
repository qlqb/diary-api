package com.jungwoo.project.memo.plan.dto;

import com.jungwoo.project.memo.ai.dto.AiProposalApplyRequest;
import com.jungwoo.project.memo.execution.dto.ExecutionItemCreateRequest;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

/**
 * 계획 확정 요청.
 *
 * ★ 기간·강도·목표 시간을 받지 않는다. 전부 ai_proposals에서 읽는다 — 클라이언트가 다시
 * 보내게 하면 초안과 다른 값으로 확정될 수 있고, 그러면 스냅샷의 기간과 항목의 planning_* 가
 * 어긋난다. 어긋났을 때 어느 쪽이 진실인지 알 방법이 없다.
 *
 * 항목 편집·제외는 기존 제안 적용과 같은 형식을 그대로 쓴다.
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class PlanConfirmRequest {

    private List<AiProposalApplyRequest.EditedProposalItem> editedItems;

    /** 초안에서 체크를 푼 항목. */
    private List<Long> excludedItemIds;

    /**
     * 사용자가 AI 초안에 직접 더한 항목(2026-12-06, 일정표 빈 칸 우클릭). 제안 항목이 아니라서 id가 없고, 확정 때 초안 항목과
     * 같은 트랜잭션에서 실행 항목으로 만들어져 같은 판(plan_version)에 들어간다. 출처는 직접 만든 것(MANUAL)으로 남는다 —
     * AI가 만든 것처럼 기록하지 않는다. 시각을 주면 그 시각에, 날짜만 주면 그날에 놓인다(직접 만들기와 같은 규칙).
     */
    private List<ExecutionItemCreateRequest> addedItems;

    private String title;

    private String goalSummary;
}
