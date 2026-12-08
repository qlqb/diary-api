package com.jungwoo.project.memo.ai;

import com.jungwoo.project.memo.ai.domain.AiContextChangeSuggestion;
import com.jungwoo.project.memo.ai.domain.ContextSourceType;
import com.jungwoo.project.memo.ai.domain.ContextSuggestionStatus;
import com.jungwoo.project.memo.ai.domain.UserContext;
import com.jungwoo.project.memo.ai.domain.UserContextStatus;
import com.jungwoo.project.memo.ai.dto.ContextChangeSuggestion;
import com.jungwoo.project.memo.ai.dto.ContextSuggestionResponse;
import com.jungwoo.project.memo.common.exception.ConflictException;
import com.jungwoo.project.memo.common.exception.ErrorCode;
import com.jungwoo.project.memo.common.exception.NotFoundException;
import com.jungwoo.project.memo.common.exception.ServiceUnavailableException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * 장기 컨텍스트 변경 후보(AiContextChangeSuggestion)의 검증·저장·적용·거절을 전담한다.
 *
 * AI 판단(ContextChangeSuggestion)을 그대로 신뢰하지 않는다 — createFromSuggestions가
 * 연산별 계약(ADD/SUPERSEDE/MARK_STALE/ARCHIVE/CONFIRM)과 소유권을 다시 검증한 뒤에만
 * ai_context_change_suggestions에 저장한다. 이 시점에는 user_contexts를 전혀 건드리지
 * 않는다 — 실제 장기 컨텍스트는 apply()로 사용자가 명시적으로 승인했을 때만 바뀐다.
 *
 * 이 서비스는 "이사했으니 이동시간을 무효로 해야 한다" 같은 의미 판단을 하지 않는다 —
 * 그 판단은 AI의 몫이고, 여기서는 계약 형태(필수 필드·길이·소유권·상태 전이 가능 여부)만 본다.
 *
 * (2026-12-07, 설계 22번 §7) 상담은 이 후보를 더 만들지 않는다(기억은 상담 턴이 바로 저장하고 replaces로 바꾼다). 이미 떠 있는
 * 후보는 예전처럼 승인·거절할 수 있다 — 적용은 다른 기억 변경과 같은 사용자 잠금을 잡고, 교체·보관은 이력에 USER로 남긴다.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ContextChangeSuggestionService {

    private static final int MAX_SUGGESTIONS_PER_TURN = 5;
    private static final int MAX_CONTENT_LENGTH = 1000;
    private static final int MAX_REASON_LENGTH = 500;

    private final UserContextMapper userContextMapper;
    private final AiContextChangeSuggestionMapper suggestionMapper;

    // ===== 생성(검증 포함) — AiTurnLifecycleService.completeTurnSuccess 트랜잭션 안에서 호출된다 =====

    /**
     * 이미 파싱된 모델 출력(raw)을 검증해 ai_context_change_suggestions에 저장한다.
     * 계약 위반이면 AiProposalService.validateAndNormalize와 같은 방식으로 조용히 고쳐 쓰지
     * 않고 턴 전체를 실패시킨다(ServiceUnavailableException) — 호출부(completeTurnSuccess)가
     * 같은 트랜잭션이므로 이미 만든 ASSISTANT 메시지·Proposal까지 함께 롤백된다.
     */
    public List<ContextSuggestionResponse> createFromSuggestions(
            Long userId, Long conversationId, Long sourceMessageId, List<ContextChangeSuggestion> raw
    ) {
        if (raw == null || raw.isEmpty()) {
            return List.of();
        }
        if (raw.size() > MAX_SUGGESTIONS_PER_TURN) {
            log.warn("Context 변경 후보 검증 실패: 개수 초과 (count={})", raw.size());
            throw new ServiceUnavailableException(ErrorCode.AI_GENERATION_FAILED);
        }

        List<ContextSuggestionResponse> result = new ArrayList<>();
        for (ContextChangeSuggestion candidate : raw) {
            UserContext target = validateContract(userId, candidate);

            AiContextChangeSuggestion entity = AiContextChangeSuggestion.builder()
                    .userId(userId)
                    .conversationId(conversationId)
                    .sourceMessageId(sourceMessageId)
                    .operation(candidate.operation())
                    .targetContextId(candidate.targetContextId())
                    .proposedContent(candidate.content())
                    .reason(candidate.reason())
                    .status(ContextSuggestionStatus.PROPOSED)
                    .build();
            suggestionMapper.insert(entity);

            result.add(toResponse(entity, target));
        }
        return result;
    }

    /** targetContextId가 있으면 소유권을 확인하고 그 Context를 반환한다(응답 표시용). */
    private UserContext validateContract(Long userId, ContextChangeSuggestion candidate) {
        if (candidate.operation() == null) {
            log.warn("Context 변경 후보 검증 실패: operation 누락");
            throw new ServiceUnavailableException(ErrorCode.AI_GENERATION_FAILED);
        }
        if (!hasText(candidate.reason()) || candidate.reason().length() > MAX_REASON_LENGTH) {
            log.warn("Context 변경 후보 검증 실패: reason 누락 또는 길이 초과 (operation={})", candidate.operation());
            throw new ServiceUnavailableException(ErrorCode.AI_GENERATION_FAILED);
        }

        boolean hasTarget = candidate.targetContextId() != null;
        boolean hasContent = hasText(candidate.content());
        if (hasContent && candidate.content().length() > MAX_CONTENT_LENGTH) {
            log.warn("Context 변경 후보 검증 실패: content 길이 초과 (operation={})", candidate.operation());
            throw new ServiceUnavailableException(ErrorCode.AI_GENERATION_FAILED);
        }

        UserContext target = null;
        switch (candidate.operation()) {
            case ADD -> {
                if (hasTarget) {
                    log.warn("Context 변경 후보 검증 실패: ADD인데 targetContextId 존재");
                    throw new ServiceUnavailableException(ErrorCode.AI_GENERATION_FAILED);
                }
                if (!hasContent) {
                    log.warn("Context 변경 후보 검증 실패: ADD인데 content 누락");
                    throw new ServiceUnavailableException(ErrorCode.AI_GENERATION_FAILED);
                }
            }
            case SUPERSEDE -> {
                if (!hasTarget) {
                    log.warn("Context 변경 후보 검증 실패: SUPERSEDE인데 targetContextId 누락");
                    throw new ServiceUnavailableException(ErrorCode.AI_GENERATION_FAILED);
                }
                if (!hasContent) {
                    log.warn("Context 변경 후보 검증 실패: SUPERSEDE인데 content 누락");
                    throw new ServiceUnavailableException(ErrorCode.AI_GENERATION_FAILED);
                }
                target = requireOwnedTarget(userId, candidate.targetContextId());
            }
            case MARK_STALE, ARCHIVE, CONFIRM -> {
                if (!hasTarget) {
                    log.warn("Context 변경 후보 검증 실패: {}인데 targetContextId 누락", candidate.operation());
                    throw new ServiceUnavailableException(ErrorCode.AI_GENERATION_FAILED);
                }
                if (hasContent) {
                    log.warn("Context 변경 후보 검증 실패: {}인데 content가 채워짐", candidate.operation());
                    throw new ServiceUnavailableException(ErrorCode.AI_GENERATION_FAILED);
                }
                target = requireOwnedTarget(userId, candidate.targetContextId());
            }
        }
        return target;
    }

    private UserContext requireOwnedTarget(Long userId, Long targetContextId) {
        UserContext target = userContextMapper.findByIdAndUserId(targetContextId, userId);
        if (target == null) {
            log.warn("Context 변경 후보 검증 실패: targetContextId={}가 존재하지 않거나 다른 사용자 소유", targetContextId);
            throw new ServiceUnavailableException(ErrorCode.AI_GENERATION_FAILED);
        }
        return target;
    }

    // ===== 조회 =====

    @Transactional(readOnly = true)
    public List<ContextSuggestionResponse> listPendingByConversation(Long conversationId, Long userId) {
        return suggestionMapper.findPendingByConversationIdAndUserId(conversationId, userId).stream()
                .map(this::toResponseWithTargetLookup)
                .toList();
    }

    /** idempotency 재생용 — 이 ASSISTANT 메시지가 만든 후보(상태 무관) 전체. */
    @Transactional(readOnly = true)
    public List<ContextSuggestionResponse> findBySourceMessageId(Long sourceMessageId, Long userId) {
        return suggestionMapper.findBySourceMessageIdAndUserId(sourceMessageId, userId).stream()
                .map(this::toResponseWithTargetLookup)
                .toList();
    }

    // ===== 적용/거절 =====

    /**
     * PROPOSED 후보를 실제 user_contexts에 반영한다. 이미 APPLIED면 새로 만들지 않고 그대로
     * 반환한다(idempotent). DISMISSED에는 적용할 수 없다. 후보를 만든 시점 이후 대상 Context의
     * 상태가 바뀌어(다른 후보가 먼저 적용되는 등) 안전하게 전이할 수 없으면 conflict로 처리하고
     * 조용히 덮어쓰지 않는다.
     */
    @Transactional(isolation = org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    public ContextSuggestionResponse apply(Long suggestionId, Long userId) {
        // 기억을 바꾸는 다른 길과 한 줄에 선다(사용자 → 후보 → 과목 → 기억, 22번 §7).
        userContextMapper.lockUser(userId);
        AiContextChangeSuggestion suggestion = suggestionMapper.findByIdAndUserIdForUpdate(suggestionId, userId);
        if (suggestion == null) {
            throw new NotFoundException(ErrorCode.CONTEXT_SUGGESTION_NOT_FOUND);
        }
        if (suggestion.getStatus() == ContextSuggestionStatus.DISMISSED) {
            throw new ConflictException(ErrorCode.CONTEXT_SUGGESTION_ALREADY_RESOLVED);
        }
        if (suggestion.getStatus() == ContextSuggestionStatus.APPLIED) {
            return toResponseWithTargetLookup(suggestion);
        }

        LocalDateTime now = LocalDateTime.now();
        // 과목이 있는 기억을 바꾸면 기억 쓰기와 같은 잠금(과목 행)을 잡고, 끝에서 그 과목의 학습 이벤트를 다시 맞춘다.
        Long courseId = courseOfTarget(suggestion, userId);
        if (courseId != null && courseMapper != null) {
            courseMapper.findByIdAndUserIdForUpdate(courseId, userId);
        }
        UserContext before = suggestion.getTargetContextId() == null ? null
                : userContextMapper.findByIdAndUserId(suggestion.getTargetContextId(), userId);
        Long resultingContextId = executeOperation(suggestion, userId, now);
        recordChange(userId, suggestion, before, resultingContextId);
        if (courseId != null && memoryEvents != null) {
            memoryEvents.syncCourse(userId, courseId);
        }

        int marked = suggestionMapper.markApplied(suggestionId, userId, now, resultingContextId);
        if (marked == 0) {
            log.warn("Context 변경 후보 적용 실패: 행 잠금 상태에서 예상치 못한 동시 갱신 (suggestionId={})", suggestionId);
            throw new ConflictException(ErrorCode.CONTEXT_APPLY_CONFLICT);
        }

        AiContextChangeSuggestion applied = suggestionMapper.findByIdAndUserId(suggestionId, userId);
        log.info("Context 변경 후보 적용 완료: suggestionId={}, userId={}, operation={}, resultingContextId={}",
                suggestionId, userId, suggestion.getOperation(), resultingContextId);
        return toResponseWithTargetLookup(applied);
    }

    /**
     * 사용자가 직접 확인해 준 사실을 맥락으로 남긴다. 후보(제안) 단계 없이 바로 확정된다.
     *
     * <p>계획 초안이 "이건 익숙하세요?"라고 물었고 사용자가 그렇다고 답한 경우가 이 경로다.
     * 후보를 만들었다가 바로 적용하는 것은 없는 승인 단계를 흉내 내는 것이라 하지 않는다 —
     * 사용자가 버튼을 누른 것 자체가 승인이다. 그래서 sourceType도 AI_SUGGESTION_APPROVED가
     * 아니라 USER_CONFIRMED다. 문장을 AI가 다듬었더라도 확인한 것은 사용자다.
     *
     * <p>★ 맥락을 만드는 코드는 이 클래스 밖에 두지 않는다. 두 곳에서 만들면 상태 전이 규칙
     * (SUPERSEDE·MARK_STALE)이 한쪽에만 적용되는 상태가 조용히 생긴다.
     */
    @Transactional
    public UserContext recordUserConfirmed(Long userId, String content) {
        userContextMapper.lockUser(userId); // 기억 쓰기의 같은 줄(22번 §7)
        UserContext created = UserContext.builder()
                .userId(userId)
                .content(content)
                .status(UserContextStatus.ACTIVE)
                .sourceType(ContextSourceType.USER_CONFIRMED)
                .confirmedAt(LocalDateTime.now())
                .build();
        userContextMapper.insert(created);
        log.info("사용자 확인 맥락 저장: userId={}, contextId={}", userId, created.getContextId());
        return created;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.jungwoo.project.memo.course.CourseMapper courseMapper;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.jungwoo.project.memo.learning.events.MemoryEventRecorder memoryEvents;

    /** 기억 변경 이력(22번 §7). 없으면(옛 단위 테스트) 이력 없이 적용한다. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private UserContextChangeMapper changeMapper;

    void setChangeMapper(UserContextChangeMapper changeMapper) {
        this.changeMapper = changeMapper;
    }

    /**
     * 사용자가 승인해 있던 기억이 바뀌었다 — 교체(SUPERSEDE)·보관(ARCHIVE)을 이력에 USER로 남긴다(되살릴 수 있게). 확인·확인 필요
     * 표시는 상태가 살아 있는 채라 이력에 넣지 않는다(판만 오른다).
     */
    private void recordChange(Long userId, AiContextChangeSuggestion suggestion, UserContext before, Long resultingContextId) {
        if (changeMapper == null || before == null) {
            return;
        }
        String action = switch (suggestion.getOperation()) {
            case SUPERSEDE -> com.jungwoo.project.memo.ai.domain.UserContextChange.REPLACED;
            case ARCHIVE -> com.jungwoo.project.memo.ai.domain.UserContextChange.ARCHIVED;
            default -> null;
        };
        if (action == null) {
            return;
        }
        boolean replaced = com.jungwoo.project.memo.ai.domain.UserContextChange.REPLACED.equals(action);
        UserContext old = userContextMapper.findByIdAndUserId(before.getContextId(), userId);
        UserContext next = replaced && resultingContextId != null
                ? userContextMapper.findByIdAndUserId(resultingContextId, userId) : null;
        changeMapper.insert(com.jungwoo.project.memo.ai.domain.UserContextChange.builder()
                .userId(userId).contextId(before.getContextId())
                .newContextId(next == null ? null : next.getContextId()).newCreated(next != null)
                .action(action).actor(com.jungwoo.project.memo.ai.domain.UserContextChange.ACTOR_USER)
                .prevStatus(before.getStatus() == UserContextStatus.STALE ? "STALE" : "ACTIVE")
                .prevScopeStart(before.getScopeStart()).prevScopeEnd(before.getScopeEnd())
                .newScopeStart(next == null ? before.getScopeStart() : next.getScopeStart())
                .newScopeEnd(next == null ? before.getScopeEnd() : next.getScopeEnd())
                .contextVersion(old == null ? null : old.getVersion())
                .newContextVersion(next == null ? null : next.getVersion())
                .reason("예전 승인 카드 적용").sourceMessageId(suggestion.getSourceMessageId())
                .build());
    }

    private Long courseOfTarget(AiContextChangeSuggestion suggestion, Long userId) {
        if (suggestion.getTargetContextId() == null) {
            return null;
        }
        UserContext target = userContextMapper.findByIdAndUserId(suggestion.getTargetContextId(), userId);
        return target == null ? null : target.getCourseId();
    }

    /** 연산별로 user_contexts를 실제로 바꾸고 결과 context_id를 반환한다. 안전하게 전이 못 하면 conflict. */
    private Long executeOperation(AiContextChangeSuggestion suggestion, Long userId, LocalDateTime now) {
        return switch (suggestion.getOperation()) {
            case ADD -> {
                UserContext created = UserContext.builder()
                        .userId(userId)
                        .content(suggestion.getProposedContent())
                        .status(UserContextStatus.ACTIVE)
                        .sourceType(ContextSourceType.AI_SUGGESTION_APPROVED)
                        .sourceMessageId(suggestion.getSourceMessageId())
                        .build();
                userContextMapper.insert(created);
                yield created.getContextId();
            }
            case SUPERSEDE -> {
                int updated = userContextMapper.updateStatusIfIn(
                        suggestion.getTargetContextId(), userId,
                        List.of(UserContextStatus.ACTIVE.name(), UserContextStatus.STALE.name()),
                        UserContextStatus.SUPERSEDED);
                if (updated == 0) {
                    throw new ConflictException(ErrorCode.CONTEXT_APPLY_CONFLICT);
                }
                UserContext created = UserContext.builder()
                        .userId(userId)
                        .content(suggestion.getProposedContent())
                        .status(UserContextStatus.ACTIVE)
                        .sourceType(ContextSourceType.AI_SUGGESTION_APPROVED)
                        .sourceMessageId(suggestion.getSourceMessageId())
                        .supersedesContextId(suggestion.getTargetContextId())
                        .build();
                userContextMapper.insert(created);
                yield created.getContextId();
            }
            case MARK_STALE -> {
                int updated = userContextMapper.updateStatusIfIn(
                        suggestion.getTargetContextId(), userId,
                        List.of(UserContextStatus.ACTIVE.name()), UserContextStatus.STALE);
                if (updated == 0) {
                    throw new ConflictException(ErrorCode.CONTEXT_APPLY_CONFLICT);
                }
                yield suggestion.getTargetContextId();
            }
            case ARCHIVE -> {
                int updated = userContextMapper.updateStatusIfIn(
                        suggestion.getTargetContextId(), userId,
                        List.of(UserContextStatus.ACTIVE.name(), UserContextStatus.STALE.name()),
                        UserContextStatus.ARCHIVED);
                if (updated == 0) {
                    throw new ConflictException(ErrorCode.CONTEXT_APPLY_CONFLICT);
                }
                yield suggestion.getTargetContextId();
            }
            case CONFIRM -> {
                int updated = userContextMapper.confirmIfStale(suggestion.getTargetContextId(), userId, now);
                if (updated == 0) {
                    throw new ConflictException(ErrorCode.CONTEXT_APPLY_CONFLICT);
                }
                yield suggestion.getTargetContextId();
            }
        };
    }

    /** PROPOSED 후보를 "저장하지 않기" 처리한다. 이미 DISMISSED면 그대로(idempotent), APPLIED면 conflict. */
    @Transactional
    public ContextSuggestionResponse dismiss(Long suggestionId, Long userId) {
        AiContextChangeSuggestion suggestion = suggestionMapper.findByIdAndUserIdForUpdate(suggestionId, userId);
        if (suggestion == null) {
            throw new NotFoundException(ErrorCode.CONTEXT_SUGGESTION_NOT_FOUND);
        }
        if (suggestion.getStatus() == ContextSuggestionStatus.APPLIED) {
            throw new ConflictException(ErrorCode.CONTEXT_SUGGESTION_ALREADY_RESOLVED);
        }
        if (suggestion.getStatus() == ContextSuggestionStatus.DISMISSED) {
            return toResponseWithTargetLookup(suggestion);
        }

        LocalDateTime now = LocalDateTime.now();
        int marked = suggestionMapper.markDismissed(suggestionId, userId, now);
        if (marked == 0) {
            log.warn("Context 변경 후보 거절 실패: 행 잠금 상태에서 예상치 못한 동시 갱신 (suggestionId={})", suggestionId);
            throw new ConflictException(ErrorCode.CONTEXT_SUGGESTION_ALREADY_RESOLVED);
        }

        AiContextChangeSuggestion dismissed = suggestionMapper.findByIdAndUserId(suggestionId, userId);
        return toResponseWithTargetLookup(dismissed);
    }

    // ===== 변환 =====

    private ContextSuggestionResponse toResponseWithTargetLookup(AiContextChangeSuggestion suggestion) {
        UserContext target = suggestion.getTargetContextId() != null
                ? userContextMapper.findByIdAndUserId(suggestion.getTargetContextId(), suggestion.getUserId())
                : null;
        return toResponse(suggestion, target);
    }

    private ContextSuggestionResponse toResponse(AiContextChangeSuggestion suggestion, UserContext target) {
        return ContextSuggestionResponse.builder()
                .suggestionId(suggestion.getSuggestionId())
                .conversationId(suggestion.getConversationId())
                .sourceMessageId(suggestion.getSourceMessageId())
                .operation(suggestion.getOperation())
                .targetContextId(suggestion.getTargetContextId())
                .targetContextContent(target != null ? target.getContent() : null)
                .targetContextStatus(target != null ? target.getStatus() : null)
                .proposedContent(suggestion.getProposedContent())
                .reason(suggestion.getReason())
                .status(suggestion.getStatus())
                .resultingContextId(suggestion.getResultingContextId())
                .createdAt(suggestion.getCreatedAt())
                .resolvedAt(suggestion.getResolvedAt())
                .build();
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }
}
