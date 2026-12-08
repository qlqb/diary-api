package com.jungwoo.project.memo.ai;

import com.jungwoo.project.memo.ai.dto.UserContextResponse;
import com.jungwoo.project.memo.common.security.UserPrincipal;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * "AI가 이해한 내 상황". 조회와, 사용자가 직접 하는 고치기·확인·지우기.
 *
 * <p>모든 변경 응답의 staleDraftIds는 그 내용을 근거로 든 <b>열린</b> 계획 초안이다 — 화면이 "갱신 필요"로 표시한다.
 * 이미 적용한 일정은 바뀌지 않는다.
 *
 * <p>(2026-12-07, 설계 22번 §7) 지우기는 두 가지다: {@code POST /{id}/archive}(이것만 보관 — 같은 말을 다시 하면 다시 기억한다)와
 * {@code DELETE /{id}}(다시 기억하지 않기 — 같은 내용 저장을 막는다). 있던 기억이 바뀐 일은 {@code GET /changes}로 보고
 * {@code POST /changes/{changeId}/restore}로 되살린다(그 기억의 마지막 변경만).
 */
@Slf4j
@RestController
@RequestMapping("/api/contexts")
@RequiredArgsConstructor
public class UserContextController {

    private final UserContextService userContextService;
    private final UserContextChangeService changeService;

    /**
     * 고치기. content 말고는 선택 — 비우면 그대로 둔다.
     *
     * @param kind    종류(PROGRESS·EXAM_SCOPE·DIFFICULTY·RESOLVED·GOAL·PREFERENCE·CONSTRAINT·OTHER)
     * @param topicId 단원(그 과목의 단원만). 0이면 단원 연결을 끊는다
     * @param help    해결의 도움 수준 SOLO / GUIDED
     * @param label   시험 이름(시험 범위)
     */
    public record EditRequest(String content, String kind, Long topicId, String help, String label) {

        public EditRequest(String content) {
            this(content, null, null, null, null);
        }
    }

    /** @param staleDraftIds 이 내용을 근거로 든 열린 계획 초안 */
    public record ChangeResponse(UserContextResponse context, List<Long> staleDraftIds) {
    }

    @GetMapping
    public ResponseEntity<List<UserContextResponse>> list(
            @AuthenticationPrincipal UserPrincipal principal
    ) {
        return ResponseEntity.ok(userContextService.listActiveAndStale(principal.getUserId()));
    }

    @PatchMapping("/{contextId}")
    public ResponseEntity<ChangeResponse> edit(
            @AuthenticationPrincipal UserPrincipal principal,
            @PathVariable Long contextId,
            @RequestBody EditRequest request
    ) {
        log.info("PATCH /api/contexts/{} - userId={}", contextId, principal.getUserId());
        UserContextService.Change change = userContextService.edit(principal.getUserId(), contextId,
                request == null ? new UserContextService.Edit(null, null, null, null, null)
                        : new UserContextService.Edit(request.content(),
                        com.jungwoo.project.memo.ai.domain.FactKind.parse(request.kind()), request.topicId(),
                        request.help(), request.label()));
        return ResponseEntity.ok(new ChangeResponse(change.context(), change.staleDraftIds()));
    }

    @PostMapping("/{contextId}/confirm")
    public ResponseEntity<ChangeResponse> confirm(
            @AuthenticationPrincipal UserPrincipal principal,
            @PathVariable Long contextId
    ) {
        UserContextService.Change change = userContextService.confirm(principal.getUserId(), contextId);
        return ResponseEntity.ok(new ChangeResponse(change.context(), change.staleDraftIds()));
    }

    @DeleteMapping("/{contextId}")
    public ResponseEntity<ChangeResponse> withdraw(
            @AuthenticationPrincipal UserPrincipal principal,
            @PathVariable Long contextId
    ) {
        log.info("DELETE /api/contexts/{} - userId={}", contextId, principal.getUserId());
        UserContextService.Change change = userContextService.withdraw(principal.getUserId(), contextId);
        return ResponseEntity.ok(new ChangeResponse(change.context(), change.staleDraftIds()));
    }

    /** 지우기(보관). 같은 말을 다시 하면 다시 기억한다. 이력에 남아 되살릴 수 있다. */
    @PostMapping("/{contextId}/archive")
    public ResponseEntity<ChangeResponse> archive(
            @AuthenticationPrincipal UserPrincipal principal,
            @PathVariable Long contextId
    ) {
        log.info("POST /api/contexts/{}/archive - userId={}", contextId, principal.getUserId());
        UserContextService.Change change = userContextService.archive(principal.getUserId(), contextId);
        return ResponseEntity.ok(new ChangeResponse(change.context(), change.staleDraftIds()));
    }

    /**
     * 최근 바뀐 기억(새것부터).
     *
     * @param days  며칠 전까지(기본 14, 최대 90)
     * @param limit 최대 개수(기본 50, 최대 100)
     */
    @GetMapping("/changes")
    public ResponseEntity<List<UserContextChangeService.ChangeView>> changes(
            @AuthenticationPrincipal UserPrincipal principal,
            @RequestParam(required = false) Integer days,
            @RequestParam(required = false) Integer limit
    ) {
        return ResponseEntity.ok(changeService.recentChanges(principal.getUserId(), days, limit));
    }

    /** 되살리기. 남의 것·없는 번호는 404(E404_035), 되살릴 수 없으면 409(E409_056, details.reason). */
    @PostMapping("/changes/{changeId}/restore")
    public ResponseEntity<UserContextChangeService.Restored> restore(
            @AuthenticationPrincipal UserPrincipal principal,
            @PathVariable Long changeId
    ) {
        log.info("POST /api/contexts/changes/{}/restore - userId={}", changeId, principal.getUserId());
        return ResponseEntity.ok(changeService.restore(principal.getUserId(), changeId));
    }
}
