package com.jungwoo.project.memo.execution;

import com.jungwoo.project.memo.common.security.UserPrincipal;
import com.jungwoo.project.memo.execution.dto.SlotHistoryRequest;
import com.jungwoo.project.memo.execution.dto.SlotHistoryResponse;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 자리 기록 조회. 읽기만 한다 — POST인 것은 자리 여러 개를 한 번에 보내기 위해서다(계획 하나에 최대 30개).
 */
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/execution-items")
public class SlotHistoryController {

    private final SlotHistoryService slotHistoryService;

    @PostMapping("/slot-history")
    public List<SlotHistoryResponse> slotHistory(
            @AuthenticationPrincipal UserPrincipal principal,
            @Valid @RequestBody SlotHistoryRequest request
    ) {
        return slotHistoryService.history(principal.getUserId(), request.getSlots());
    }
}
