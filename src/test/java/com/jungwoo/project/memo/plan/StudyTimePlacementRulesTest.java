package com.jungwoo.project.memo.plan;

import com.jungwoo.project.memo.ai.dto.AiProposalApplyRequest;
import com.jungwoo.project.memo.execution.domain.PlacementType;
import com.jungwoo.project.memo.scheduling.domain.AvailabilityConfidence;
import com.jungwoo.project.memo.scheduling.domain.AvailabilitySource;
import com.jungwoo.project.memo.scheduling.domain.AvailabilityWindow;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** 배치·확정 규칙: 자정에서 나누기, 확정 항목끼리 겹침 거절. */
class StudyTimePlacementRulesTest {

    private static final LocalDate DAY = LocalDate.of(2026, 10, 25);

    @Test
    void 자정을_넘는_남는_시간은_자정에서_나뉘어_다음_날짜_칸이_된다() {
        List<AvailabilityWindow> split = PlanPlacementService.splitAtMidnight(List.of(new AvailabilityWindow(
                DAY.atTime(22, 0), DAY.plusDays(1).atTime(1, 0), AvailabilitySource.CURRENT_CONVERSATION,
                AvailabilityConfidence.HIGH, "말한 시간")));
        assertThat(split).hasSize(2);
        assertThat(split.get(0).endAt()).isEqualTo(DAY.plusDays(1).atStartOfDay());
        assertThat(split.get(1).startAt()).isEqualTo(DAY.plusDays(1).atStartOfDay());
        assertThat(split.get(1).endAt()).isEqualTo(DAY.plusDays(1).atTime(1, 0));
    }

    private static AiProposalApplyRequest.EditedProposalItem item(long id, LocalDateTime start, LocalDateTime end) {
        AiProposalApplyRequest.EditedProposalItem edit = new AiProposalApplyRequest.EditedProposalItem();
        edit.setProposalItemId(id);
        edit.setPlacementType(PlacementType.TIME_FIXED);
        edit.setScheduledStartAt(start);
        edit.setScheduledEndAt(end);
        return edit;
    }

    /*
     * (2026-11-28) 예전에는 말한 범위 밖(OUTSIDE_STUDY_TIME)·식사 시간(IN_EXCLUSION)도 확정 거절 사유였다.
     * (2026-11-29) 이제 확정은 말한 시간 조건을 아예 받지 않는다. 항목끼리 겹침만 남는다(데이터 보호).
     */
    @Test
    void 확정_항목끼리_겹칠_때만_거절_사유가_남는다() {
        List<Map<String, Object>> v = PlanConfirmScheduleGuard.itemOverlaps(List.of(
                item(1, DAY.atTime(14, 0), DAY.atTime(15, 0)),
                item(2, DAY.atTime(20, 0), DAY.atTime(21, 0)),
                item(3, DAY.atTime(18, 30), DAY.atTime(19, 0)),
                item(4, DAY.atTime(14, 30), DAY.atTime(15, 30))  // 1번과 겹침
        ));

        assertThat(v).extracting(m -> m.get("proposalItemId") + ":" + m.get("reason"))
                .containsExactly("1:ITEM_OVERLAP");
    }

    @Test
    void 자정을_넘겨_이어지는_항목은_겹치지_않으면_거절하지_않는다() {
        List<Map<String, Object>> v = PlanConfirmScheduleGuard.itemOverlaps(List.of(
                item(1, DAY.atTime(23, 0), DAY.plusDays(1).atStartOfDay()),
                item(2, DAY.plusDays(1).atStartOfDay(), DAY.plusDays(1).atTime(1, 0))));
        assertThat(v).isEmpty();
    }
}
