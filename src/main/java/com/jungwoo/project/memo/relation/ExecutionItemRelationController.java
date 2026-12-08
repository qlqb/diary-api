package com.jungwoo.project.memo.relation;

import com.jungwoo.project.memo.common.security.UserPrincipal;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 관계 말풍선의 두 버튼(설계 23번 3단계). 사람이 옮긴 자리가 관계를 어기면 일정 탭이 블록 아래 말풍선을 띄우고, 이 둘을 부른다.
 *
 * POST /api/execution-items/{id}/relation-alternatives     관계를 지키는 다른 자리 하나(서버가 빈 곳을 세고 AI가 고른다). DB는 그대로.
 * POST /api/execution-items/{id}/relation-acknowledgements 그대로 두기 — body {"keys":["관계id@경계"]}, 응답 {"acknowledged":[...]}
 *
 * [옮기기]는 화면이 기존 POST /{id}/move로 한다(새 길을 두지 않는다).
 */
@Slf4j
@RestController
@RequestMapping("/api/execution-items")
@RequiredArgsConstructor
public class ExecutionItemRelationController {

    private final RelationBubbleService bubbleService;

    public record AcknowledgeRequest(List<String> keys) {
    }

    @PostMapping("/{executionItemId}/relation-alternatives")
    public ResponseEntity<RelationBubbleService.Answer> alternatives(
            @AuthenticationPrincipal UserPrincipal principal,
            @PathVariable Long executionItemId
    ) {
        log.info("POST /api/execution-items/{}/relation-alternatives - userId={}", executionItemId, principal.getUserId());
        return ResponseEntity.ok(bubbleService.alternatives(principal.getUserId(), executionItemId));
    }

    @PostMapping("/{executionItemId}/relation-acknowledgements")
    public ResponseEntity<RelationBubbleService.Acknowledged> acknowledge(
            @AuthenticationPrincipal UserPrincipal principal,
            @PathVariable Long executionItemId,
            @RequestBody(required = false) AcknowledgeRequest request
    ) {
        List<String> keys = request == null || request.keys() == null ? List.of() : request.keys();
        log.info("POST /api/execution-items/{}/relation-acknowledgements - userId={}, keys={}",
                executionItemId, principal.getUserId(), keys.size());
        return ResponseEntity.ok(bubbleService.acknowledge(principal.getUserId(), executionItemId, keys));
    }
}
