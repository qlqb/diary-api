package com.jungwoo.project.memo.scheduling.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * 이번 계산에서 배치하지 못한 항목. 오류가 아니라 "배치 가능한 시간이 부족함" 같은 사유를 담는다.
 *
 * <p>화면이 사용자에게 바로 고를 거리를 줄 수 있게 처리 힌트를 함께 싣는다(없으면 null). 힌트는 제안일 뿐이다 —
 * 서버는 이 값으로 아무것도 놓지 않는다. 사용자가 고르면 화면이 그 시각을 고정(fixedStartAt)하거나 분을 줄여 다시 계산한다.
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class UnplacedItemDto {
    private Long proposalItemId;
    private String title;
    private String reason;
    /** 이번 계산에 쓴 길이(분). */
    private Integer expectedMinutes;
    /** 계획 기간이 끝난 뒤 가장 가까운 빈 시간(이 길이 그대로). 계획 초안이 아니거나 7일 안에 없으면 null. */
    private LocalDateTime nextSlotStartAt;
    private LocalDateTime nextSlotEndAt;
    /** 계획 기간 안의 남은 빈 시간에 들어가는 가장 긴 길이(분, 5분 단위). 줄여도 15분이 안 되면 null. */
    private Integer fitMinutes;
    /** fitMinutes 길이로 놓을 자리의 시작 시각. */
    private LocalDateTime fitStartAt;

    public UnplacedItemDto(Long proposalItemId, String title, String reason) {
        this(proposalItemId, title, reason, null, null, null, null, null);
    }
}
