package com.jungwoo.project.memo.plan.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 「이전 초안으로」 요청. 경로의 proposalId가 되살릴 초안이고, 이 값은 그 초안을 대체한 지금 열린 초안이다.
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class PlanReinstateRequest {
    private Long replacingProposalId;
}
