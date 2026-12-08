package com.jungwoo.project.memo.ai;

import com.jungwoo.project.memo.ai.domain.AiConversation;
import com.jungwoo.project.memo.ai.domain.AiMessage;
import com.jungwoo.project.memo.ai.domain.AiResponseType;
import com.jungwoo.project.memo.ai.domain.ConversationStatus;
import com.jungwoo.project.memo.ai.domain.MessageRole;
import com.jungwoo.project.memo.ai.domain.MessageStatus;
import com.jungwoo.project.memo.ai.draft.DraftFacts;
import com.jungwoo.project.memo.ai.draft.DraftPromotionService;
import com.jungwoo.project.memo.ai.draft.DraftTurnResolver;
import com.jungwoo.project.memo.ai.dto.AiMessageRequest;
import com.jungwoo.project.memo.ai.dto.AiProposalResponse;
import com.jungwoo.project.memo.ai.dto.ContextChangeSuggestion;
import com.jungwoo.project.memo.ai.dto.ContextSuggestionResponse;
import com.jungwoo.project.memo.ai.dto.ScheduleSuggestion;
import com.jungwoo.project.memo.ai.dto.ScheduleSuggestionResponse;
import com.jungwoo.project.memo.ai.dto.PeriodPlanRequest;
import com.jungwoo.project.memo.ai.dto.ProposalAdjustment;
import com.jungwoo.project.memo.ai.dto.ProposalItem;
import com.jungwoo.project.memo.ai.dto.RequestedAction;
import com.jungwoo.project.memo.plan.PeriodPlanDraftGenerator;
import com.jungwoo.project.memo.plan.PlanDraftService;
import com.jungwoo.project.memo.plan.dto.PlanDraftResponse;
import com.jungwoo.project.memo.ai.dto.UnavailableWindowSpec;
import com.jungwoo.project.memo.common.exception.BadRequestException;
import com.jungwoo.project.memo.common.exception.ConflictException;
import com.jungwoo.project.memo.common.exception.ErrorCode;
import com.jungwoo.project.memo.common.exception.NotFoundException;
import com.jungwoo.project.memo.common.exception.ServiceUnavailableException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

/**
 * AI 상담 한 턴의 생명주기(잠금 획득/해제, 상태 전이, 메시지·Proposal 저장)를 책임진다.
 *
 * AiConversationService는 스트림 구독(네트워크 I/O)을 포함하므로 그 메서드에 @Transactional을
 * 걸지 않는다 — 실제 DB 쓰기는 전부 이 빈의 짧은 트랜잭션 메서드에 모은다
 * (AiProposalPersistenceService와 같은 이유: 자기호출 문제 없이 트랜잭션 경계를 보장한다).
 *
 * prepareTurn()이 짧은 트랜잭션 안에서 대화방의 진행 권한을 원자적으로 획득한다
 * (SELECT ... FOR UPDATE로 같은 대화방에 대한 동시 요청을 직렬화한 뒤, 이미 다른 요청이
 * 진행 중이면 OpenAI를 부르기 전에 예외를 던진다). 이 예외는 아직 SSE 스트림을 시작하기
 * 전이므로 컨트롤러까지 그대로 전파돼 실제 HTTP 409/503으로 응답한다.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AiTurnLifecycleService {

    private static final String CREATE_PROPOSAL_PLACEHOLDER_CONTENT = ConversationMessages.CREATE_PROPOSAL_PLACEHOLDER;
    private static final String CREATE_PERIOD_PLAN_PLACEHOLDER_CONTENT = ConversationMessages.CREATE_PERIOD_PLAN_PLACEHOLDER;

    private final AiMessageMapper aiMessageMapper;
    private final AiConversationMapper aiConversationMapper;
    private final AiProposalService aiProposalService;
    private final PlanDraftService planDraftService;
    private final AiConsultationClient aiConsultationClient;
    private final AiUsageLimitService aiUsageLimitService;
    private final ContextChangeSuggestionService contextChangeSuggestionService;
    private final ScheduleSuggestionService scheduleSuggestionService;
    private final DraftPromotionService draftPromotionService;
    private final com.jungwoo.project.memo.ai.brief.PlanBriefService planBriefService;
    private final com.jungwoo.project.memo.material.CourseMaterialMapper courseMaterialMapper;
    private final com.jungwoo.project.memo.ai.photo.AiMessagePhotoMapper messagePhotoMapper;

    // 기본값을 필드 이니셜라이저에도 둔다 — 순수 단위 테스트(@InjectMocks)는 Spring 컨텍스트
    // 없이 @Value를 처리하지 않으므로, 이게 없으면 테스트에서 0초가 돼 stale 판정이 어긋난다.
    @Value("${ai.consultation.turn-timeout-seconds:${ai.request.timeout-seconds:90}}")
    private int requestTimeoutSeconds = 90;

    /** 요청 타임아웃을 넘기고도 이만큼 더 지나야 "오래된 요청"으로 보고 잠금을 회수한다. */
    @Value("${ai.conversation.stale-lock-buffer-seconds:30}")
    private int staleLockBufferSeconds = 30;

    @Transactional
    public PreparedTurn prepareTurn(Long conversationId, Long userId, AiMessageRequest request) {
        AiConversation conversation = aiConversationMapper.findByIdAndUserIdForUpdate(conversationId, userId);
        if (conversation == null) {
            throw new NotFoundException(ErrorCode.ENTITY_NOT_FOUND);
        }
        // 사용자가 지운 대화는 없는 것으로 취급한다 — 다른 탭에 열려 있던 화면이 뒤늦게
        // 메시지를 보내 지운 대화를 되살리지 못하게 한다.
        if (conversation.getStatus() == ConversationStatus.ARCHIVED) {
            throw new NotFoundException(ErrorCode.ENTITY_NOT_FOUND);
        }

        // stale 잠금 회수를 idempotencyKey 판정보다 먼저 반영한다. 이전에는 idempotencyKey
        // 확인이 더 앞에 있어서, 서버 강제 종료 등으로 남은 요청이 이미 stale이어도 같은 키로
        // 재요청하면 stale 회수 전에 PROCESSING을 보고 계속 BUSY가 됐다(사실상 무한 BUSY).
        // 여기서 먼저 회수하면 그 메시지는 FAILED로 바뀌어 있으므로, 아래 idempotencyKey
        // 조회가 최신 상태(FAILED)를 그대로 읽어 기존 FAILED 정책(AI_GENERATION_FAILED,
        // 자동 재호출 없음)으로 정상 처리된다. 아직 stale이 아닌 정상 PROCESSING 요청은
        // 이 호출이 아무것도 바꾸지 않으므로 기존처럼 BUSY로 남는다.
        reclaimStaleLockIfAny(conversation, userId);

        String idempotencyKey = request.getIdempotencyKey();
        if (idempotencyKey != null && !idempotencyKey.isBlank()) {
            AiMessage existing = aiMessageMapper.findByUserIdAndIdempotencyKey(userId, idempotencyKey);
            if (existing != null) {
                return handleExistingIdempotentMessage(conversation, existing);
            }
        }

        boolean createProposal = request.getRequestedAction() == RequestedAction.CREATE_PROPOSAL;
        boolean createProposalWithoutText = createProposal
                && (request.getMessage() == null || request.getMessage().isBlank());
        if (createProposalWithoutText && request.getSourceMessageId() == null) {
            throw new BadRequestException(ErrorCode.INVALID_INPUT_VALUE);
        }
        /*
         * 계획 초안 버튼은 OFFER 카드가 보여준 기간을 그대로 들고 와야 한다. 이 두 날짜가
         * 이번 계획의 확정 기간이고, 모델은 CREATE_PROPOSAL 단계에서 기간을 다시 판단하지
         * 않는다 — 없으면 만들 범위 자체를 모르는 요청이므로 잠그기 전에 400으로 막는다.
         *
         * 기간이 전부 지났는지는 여기서 보지 않는다. "오늘"이 언제인지는 사용자 시간대에
         * 달려 있고 그 계산은 턴 실행부(AiConversationService)에 있다.
         */
        if (createProposal) {
            if (request.getPeriodStartDate() == null || request.getPeriodEndDate() == null) {
                throw new BadRequestException(ErrorCode.INVALID_INPUT_VALUE);
            }
            // 기간형 계획과 같은 상한(1~31일)을 쓴다 — 한 번에 잡는 계획의 길이를 상담만
            // 다르게 두지 않는다.
            PeriodPlanDraftGenerator.validatePeriod(request.getPeriodStartDate(), request.getPeriodEndDate());
        } else if (request.getPeriodStartDate() != null || request.getPeriodEndDate() != null) {
            // AUTO/CREATE_PERIOD_PLAN이 기간을 실어 보내면 조용히 무시하지 않는다. 무시하면
            // 클라이언트는 자기가 보낸 기간이 반영된 줄 알고, 어느 단계가 기간을 정하는지가
            // 흐려진다(기간 계획은 periodPlan 쪽에 담는다).
            throw new BadRequestException(ErrorCode.INVALID_INPUT_VALUE);
        }
        // 기간 계획 버튼은 기간·강도를 들고 와야 한다. 잠그기 전에 거른다 — 여기서 걸리면
        // 아직 OpenAI도 안 불렀고 PROCESSING 행도 없다.
        boolean createPeriodPlan = request.getRequestedAction() == RequestedAction.CREATE_PERIOD_PLAN;
        if (createPeriodPlan) {
            PeriodPlanRequest plan = request.getPeriodPlan();
            if (plan == null || plan.getIntensity() == null) {
                throw new BadRequestException(ErrorCode.INVALID_INPUT_VALUE);
            }
            PeriodPlanDraftGenerator.validatePeriod(plan.getPeriodStartDate(), plan.getPeriodEndDate());
        }

        // AI 미설정·사용량 한도 초과는 진행 중 표시를 만들기 전에 걸러낸다 — 실패할 요청 때문에
        // 대화방을 잠그거나 고아 PROCESSING 행을 남기지 않는다.
        if (!aiConsultationClient.isConfigured()) {
            throw new ServiceUnavailableException(ErrorCode.AI_NOT_CONFIGURED);
        }
        aiUsageLimitService.checkLimit(userId);

        if (conversation.getActiveRequestMessageId() != null) {
            // 이미 다른 요청이 진행 중이고 아직 오래되지 않았다(위에서 이미 stale 회수를
            // 시도했다) — OpenAI를 부르지 않고 막는다.
            throw new ConflictException(ErrorCode.AI_CONVERSATION_BUSY);
        }

        java.util.List<Long> photoIds = verifiedPhotoIds(conversation, userId, request);

        // 버튼만 눌렀으면 서버가 자리표시 문구를 적는다. 그 사실을 내용이 아니라 종류로 남긴다 — 이 메시지는 "사용자가 한 말"이
        // 아니라서 계획 생성기의 사용자 발언 목록과 상담 기록에 싣지 않는다(ConversationMessages).
        boolean periodPlanWithoutText = createPeriodPlan
                && (request.getMessage() == null || request.getMessage().isBlank());
        String content = periodPlanWithoutText
                ? CREATE_PERIOD_PLAN_PLACEHOLDER_CONTENT
                : createProposalWithoutText ? CREATE_PROPOSAL_PLACEHOLDER_CONTENT : request.getMessage();
        com.jungwoo.project.memo.ai.domain.MessageKind kind = periodPlanWithoutText || createProposalWithoutText
                ? com.jungwoo.project.memo.ai.domain.MessageKind.ACTION_ONLY
                : com.jungwoo.project.memo.ai.domain.MessageKind.USER_TEXT;

        AiMessage requestMessage = AiMessage.builder()
                .conversationId(conversationId)
                .userId(userId)
                .role(MessageRole.USER)
                .content(content)
                .idempotencyKey(idempotencyKey)
                .status(MessageStatus.PROCESSING)
                .messageKind(kind)
                .build();
        aiMessageMapper.insert(requestMessage);
        // 첨부는 사용자 메시지와 같은 트랜잭션에 남긴다(기록 복원·이어지는 턴의 근거·"그때 보던 사진").
        for (Long photoId : photoIds) {
            messagePhotoMapper.insert(requestMessage.getMessageId(), photoId, userId, conversationId);
        }
        aiConversationMapper.acquireActiveRequest(conversationId, userId, requestMessage.getMessageId());

        return PreparedTurn.proceed(conversation, requestMessage);
    }

    /** 이 대화에 올린 살아 있는 상담 사진만(중복 제거, 최대 4장). 아니면 400. */
    private java.util.List<Long> verifiedPhotoIds(AiConversation conversation, Long userId, AiMessageRequest request) {
        if (!request.hasPhotos()) {
            return java.util.List.of();
        }
        java.util.List<Long> ids = request.getPhotoIds().stream().distinct().toList();
        java.util.Set<Long> mine = courseMaterialMapper.findPhotosByConversation(userId, conversation.getConversationId())
                .stream().map(com.jungwoo.project.memo.material.domain.CourseMaterial::getMaterialId)
                .collect(java.util.stream.Collectors.toSet());
        if (ids.size() > 4 || !mine.containsAll(ids)) {
            throw new BadRequestException(ErrorCode.PHOTO_IDS_INVALID);
        }
        return ids;
    }

    private PreparedTurn handleExistingIdempotentMessage(AiConversation conversation, AiMessage existing) {
        return switch (existing.getStatus()) {
            case COMPLETED -> PreparedTurn.replay(conversation, existing);
            // 처리 중인 동일 키 재전송: 새 OpenAI 호출 없이 "진행 중"을 일관되게 알린다.
            case PROCESSING -> throw new ConflictException(ErrorCode.AI_CONVERSATION_BUSY);
            // 이전 시도가 실패한 키로는 자동 재호출하지 않는다 — 사용자가 새 키로 다시 시도해야 한다.
            case FAILED -> throw new ServiceUnavailableException(ErrorCode.AI_GENERATION_FAILED);
        };
    }

    /**
     * 서버 비정상 종료 등으로 오래된 PROCESSING이 남아있을 수 있다. 설정된 타임아웃(+여유
     * 버퍼)을 넘긴 요청만 명시적으로 FAILED 처리하고 잠금을 회수한다 — 아직 살아있을 가능성이
     * 있는 요청을 임의로 탈취하지 않는다.
     */
    private void reclaimStaleLockIfAny(AiConversation conversation, Long userId) {
        Long activeMessageId = conversation.getActiveRequestMessageId();
        if (activeMessageId == null) {
            return;
        }
        LocalDateTime startedAt = conversation.getActiveRequestStartedAt();
        int staleThresholdSeconds = requestTimeoutSeconds + staleLockBufferSeconds;
        boolean stale = startedAt == null || startedAt.isBefore(LocalDateTime.now().minusSeconds(staleThresholdSeconds));
        if (!stale) {
            return;
        }

        log.warn("오래된 진행 중 요청 회수: conversationId={}, staleMessageId={}",
                conversation.getConversationId(), activeMessageId);
        aiMessageMapper.updateStatusIfCurrent(activeMessageId, userId, MessageStatus.PROCESSING, MessageStatus.FAILED);
        aiConversationMapper.releaseActiveRequest(conversation.getConversationId(), userId, activeMessageId);
        conversation.setActiveRequestMessageId(null);
        conversation.setActiveRequestStartedAt(null);
    }

    /**
     * PROCESSING -> COMPLETED 선점(가드된 UPDATE) + ASSISTANT 메시지 + (PROPOSAL이면) Proposal
     * 저장 + (있으면) Context 변경 후보 저장 + 진행 표시 해제, 전부 한 트랜잭션.
     *
     * 이 requestMessageId가 아직 PROCESSING일 때만 "성공 완료 권한"을 가장 먼저 확보한다 —
     * SSE 연결 종료가 이 스트림 완료 콜백보다 먼저 처리돼 abortTurn()이 이미 FAILED로
     * 바꿔놨다면, 여기서 막고 ASSISTANT/Proposal/Context 무엇도 저장하지 않는다("늦게 도착한
     * 성공 결과가 이미 실패 처리된 요청 위에 덮어써지는" 상태를 막는다). 선점에 성공한 뒤
     * 나머지 저장 중 하나라도 실패하면(@Transactional) 이 선점(COMPLETED 전이)까지 포함해
     * 트랜잭션 전체가 롤백된다 — 바깥의 기존 실패 처리(completeTurnFailure)가 다시 정리한다.
     *
     * contextChangesIfAny는 responseType과 무관한 sidecar다 — CHAT/OFFER/PROPOSAL 어디에도
     * 붙을 수 있다. ContextChangeSuggestionService.createFromSuggestions가 계약 위반을 찾으면
     * 예외를 던지고, 이 트랜잭션 전체(선점·ASSISTANT 메시지·Proposal 포함)가 함께 롤백된다 —
     * "AI 응답 실패인데 후보만 저장되는" 또는 그 반대 상태가 생기지 않는다.
     */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.jungwoo.project.memo.learning.events.PhotoTurnEventRecorder photoTurnEvents;

    @Transactional
    public TurnCompletionResult completeTurnSuccess(
            Long conversationId, Long userId, Long requestMessageId,
            String replyContent, AiResponseType responseType,
            List<ProposalItem> proposalItemsIfProposal, List<ProposalAdjustment> adjustmentsIfProposal,
            LocalDate targetDateIfProposal,
            List<UnavailableWindowSpec> unavailableWindowsIfProposal,
            List<ContextChangeSuggestion> contextChangesIfAny,
            List<ScheduleSuggestion> scheduleSuggestionsIfAny
    ) {
        return completeTurnSuccess(conversationId, userId, requestMessageId, replyContent, responseType,
                proposalItemsIfProposal, adjustmentsIfProposal, targetDateIfProposal, unavailableWindowsIfProposal,
                contextChangesIfAny, scheduleSuggestionsIfAny, null);
    }

    /**
     * draft 턴용 오버로드. draftCommitOrNull이 있으면 위 선점(PROCESSING → COMPLETED) <b>뒤에</b>, 같은
     * 트랜잭션 안에서 DraftPromotionService가 draft를 저장·승격한다 — 선점이 곧 대화 잠금 소유권
     * 재확인이라, 잠금을 잃은 늦은 결과는 draft를 한 글자도 바꾸지 못한다. 승격으로 생긴 일정 후보는
     * 모델이 낸 후보와 같은 목록(scheduleSuggestions)으로 합쳐 내려간다.
     */
    @Transactional
    public TurnCompletionResult completeTurnSuccess(
            Long conversationId, Long userId, Long requestMessageId,
            String replyContent, AiResponseType responseType,
            List<ProposalItem> proposalItemsIfProposal, List<ProposalAdjustment> adjustmentsIfProposal,
            LocalDate targetDateIfProposal,
            List<UnavailableWindowSpec> unavailableWindowsIfProposal,
            List<ContextChangeSuggestion> contextChangesIfAny,
            List<ScheduleSuggestion> scheduleSuggestionsIfAny,
            DraftTurnCommit draftCommitOrNull
    ) {
        return completeTurnSuccess(conversationId, userId, requestMessageId, replyContent, responseType,
                proposalItemsIfProposal, adjustmentsIfProposal, targetDateIfProposal, unavailableWindowsIfProposal,
                contextChangesIfAny, scheduleSuggestionsIfAny, draftCommitOrNull, null);
    }

    /**
     * 도구 단계 결과(변경 묶음·시간 조건)를 함께 저장한다. 작업 공간은 여기서만 DB에 들어간다 — 턴이 실패·취소되면(선점 실패 포함)
     * 함께 롤백돼 묶음도 합의도 남지 않는다.
     *
     * @param toolCommit 도구 단계가 없었으면 null
     */
    public record ToolTurnCommit(List<com.jungwoo.project.memo.ai.change.ChangeBundleService.Staged> staged,
                                 com.jungwoo.project.memo.ai.brief.StudyTimeCondition condition, String sentence) {
    }

    @Transactional
    public TurnCompletionResult completeTurnSuccess(
            Long conversationId, Long userId, Long requestMessageId,
            String replyContent, AiResponseType responseType,
            List<ProposalItem> proposalItemsIfProposal, List<ProposalAdjustment> adjustmentsIfProposal,
            LocalDate targetDateIfProposal,
            List<UnavailableWindowSpec> unavailableWindowsIfProposal,
            List<ContextChangeSuggestion> contextChangesIfAny,
            List<ScheduleSuggestion> scheduleSuggestionsIfAny,
            DraftTurnCommit draftCommitOrNull,
            ToolTurnCommit toolCommit
    ) {
        int claimed = aiMessageMapper.updateStatusIfCurrent(
                requestMessageId, userId, MessageStatus.PROCESSING, MessageStatus.COMPLETED);
        if (claimed != 1) {
            log.warn("AI 턴 성공 처리 중단: requestMessageId={}가 더 이상 PROCESSING이 아님 "
                            + "(연결 종료 등으로 먼저 종료됐을 수 있음) — 늦은 성공 결과를 저장하지 않는다",
                    requestMessageId);
            throw new ServiceUnavailableException(ErrorCode.AI_GENERATION_FAILED);
        }
        if (photoTurnEvents != null) {
            // 학습 이벤트(설계 20번): 사진을 붙여 같이 공부한 턴이 성공으로 끝났다 — 같은 트랜잭션.
            photoTurnEvents.turnCompleted(userId, requestMessageId);
        }

        AiMessage assistantMessage = AiMessage.builder()
                .conversationId(conversationId)
                .userId(userId)
                .role(MessageRole.ASSISTANT)
                .content(replyContent)
                .responseType(responseType)
                .replyToMessageId(requestMessageId)
                .status(MessageStatus.COMPLETED)
                .build();
        aiMessageMapper.insert(assistantMessage);

        AiProposalResponse proposalResponse = null;
        if (responseType == AiResponseType.PROPOSAL) {
            proposalResponse = aiProposalService.createFromItems(
                    userId, conversationId, assistantMessage.getMessageId(), proposalItemsIfProposal,
                    adjustmentsIfProposal, targetDateIfProposal, unavailableWindowsIfProposal);
        }

        List<ContextSuggestionResponse> contextSuggestions = contextChangeSuggestionService.createFromSuggestions(
                userId, conversationId, assistantMessage.getMessageId(), contextChangesIfAny);

        /*
         * 일정 후보도 같은 트랜잭션 안이다. 여기서 계약 위반이 나오면 ASSISTANT 메시지와
         * Proposal까지 함께 롤백된다 — "AI 응답은 남았는데 후보만 사라진" 상태를 만들지 않는다.
         * 이 시점에는 one_off_commitments/routines를 전혀 건드리지 않는다. 원본은 사용자가
         * 카드에서 적용했을 때만 만들어진다.
         */
        List<ScheduleSuggestionResponse> scheduleSuggestions = new java.util.ArrayList<>(
                scheduleSuggestionService.createFromSuggestions(
                        userId, conversationId, assistantMessage.getMessageId(), scheduleSuggestionsIfAny));

        // draft 저장·승격은 선점 뒤·같은 트랜잭션. 여기서 예외가 나면 ASSISTANT 메시지·후보까지 함께 롤백된다.
        if (draftCommitOrNull != null && draftCommitOrNull.outcome() != null) {
            DraftPromotionService.PromotionResult promoted = draftPromotionService.applyTurn(
                    userId, conversationId, assistantMessage.getMessageId(),
                    draftCommitOrNull.outcome(), draftCommitOrNull.facts());
            scheduleSuggestions.addAll(promoted.scheduleSuggestions());
        }
        /*
         * 계획 합의(발화자·동의 상태가 붙은 목표·우선순위·제외·시간 제약·어려움)도 같은 트랜잭션이다. 사용자 발화는
         * requestMessageId, AI 제안은 방금 저장한 ASSISTANT 메시지 id를 출처로 남긴다.
         */
        if (draftCommitOrNull != null && draftCommitOrNull.hasBriefOps()) {
            planBriefService.applyTurn(userId, conversationId, requestMessageId, assistantMessage.getMessageId(),
                    draftCommitOrNull.briefOps(), draftCommitOrNull.briefPeriod(),
                    briefUtterances(conversationId, userId, requestMessageId));
        }

        com.jungwoo.project.memo.ai.change.ChangeBundleView bundle = null;
        if (toolCommit != null) {
            if (toolCommit.staged() != null && !toolCommit.staged().isEmpty() && changeBundleService != null) {
                bundle = changeBundleService.create(userId, conversationId, assistantMessage.getMessageId(), toolCommit.staged());
            }
            if (toolCommit.condition() != null) {
                planBriefService.recordTimeCondition(userId, conversationId, requestMessageId, assistantMessage.getMessageId(),
                        toolCommit.condition(), toolCommit.sentence());
            }
        }

        aiConversationMapper.releaseActiveRequest(conversationId, userId, requestMessageId);
        aiConversationMapper.touchUpdatedAt(conversationId, userId);

        return new TurnCompletionResult(
                assistantMessage, proposalResponse, contextSuggestions, scheduleSuggestions, bundle);
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.jungwoo.project.memo.ai.change.ChangeBundleService changeBundleService;

    /**
     * 기간 계획 턴의 마무리. 모델 호출(PlanDraftService.generate)은 이 트랜잭션 밖에서 이미
     * 끝났고, 여기서는 선점 → ASSISTANT 메시지 → 제안·계획 메타데이터 저장(PlanDraftService
     * .persist, 계획 화면과 같은 저장) → 잠금 해제를 한 트랜잭션에 묶는다. 하나라도 실패하면
     * 메시지도 제안도 남지 않는다.
     */
    @Transactional
    public PeriodPlanCompletion completePeriodPlanTurn(
            Long conversationId, Long userId, Long requestMessageId, String replyContent,
            PeriodPlanDraftGenerator.Generated generated
    ) {
        int claimed = aiMessageMapper.updateStatusIfCurrent(
                requestMessageId, userId, MessageStatus.PROCESSING, MessageStatus.COMPLETED);
        if (claimed != 1) {
            log.warn("기간 계획 턴 성공 처리 중단: requestMessageId={}가 더 이상 PROCESSING이 아님", requestMessageId);
            throw new ServiceUnavailableException(ErrorCode.AI_GENERATION_FAILED);
        }
        if (photoTurnEvents != null) {
            // 학습 이벤트(설계 20번): 사진을 붙여 같이 공부한 턴이 성공으로 끝났다 — 같은 트랜잭션.
            photoTurnEvents.turnCompleted(userId, requestMessageId);
        }

        AiMessage assistantMessage = AiMessage.builder()
                .conversationId(conversationId)
                .userId(userId)
                .role(MessageRole.ASSISTANT)
                .content(replyContent)
                .responseType(AiResponseType.PROPOSAL)
                .replyToMessageId(requestMessageId)
                .status(MessageStatus.COMPLETED)
                .build();
        aiMessageMapper.insert(assistantMessage);

        PlanDraftResponse draft = planDraftService.persist(userId, generated, conversationId,
                assistantMessage.getMessageId());

        aiConversationMapper.releaseActiveRequest(conversationId, userId, requestMessageId);
        aiConversationMapper.touchUpdatedAt(conversationId, userId);

        return new PeriodPlanCompletion(assistantMessage, draft);
    }

    /**
     * 오류·타임아웃·연결 종료 시 호출한다. requestMessageId가 여전히 PROCESSING일 때만
     * FAILED로 바꾸고 잠금을 회수한다(가드된 전이) — 완료 처리와 경합해도 한쪽만 반영된다.
     */
    @Transactional
    public void completeTurnFailure(Long conversationId, Long userId, Long requestMessageId) {
        if (requestMessageId == null) {
            return;
        }
        aiMessageMapper.updateStatusIfCurrent(requestMessageId, userId, MessageStatus.PROCESSING, MessageStatus.FAILED);
        aiConversationMapper.releaseActiveRequest(conversationId, userId, requestMessageId);
    }

    /** 합의 근거 확인에 쓰는 최근 사용자 발언 수. 이번 요청과 그 앞 몇 턴("앞에서 말했듯이")까지 본다. */
    static final int BRIEF_BASIS_RECENT_MESSAGES = 12;

    /**
     * 합의 항목의 근거를 확인할 사용자 발언(최신이 앞). 서버가 이 대화·이 사용자의 메시지를 직접 읽는다 — 모델이 낸 메시지 id나
     * 본문은 믿지 않는다. 이번 요청 메시지는 아직 PROCESSING이어도 포함하고, 그보다 뒤의 메시지는 넣지 않는다.
     */
    private List<com.jungwoo.project.memo.ai.brief.PlanBriefService.UserUtterance> briefUtterances(Long conversationId, Long userId, Long requestMessageId) {
        List<AiMessage> recent = aiMessageMapper.findRecentByConversationIdAndUserId(
                conversationId, userId, BRIEF_BASIS_RECENT_MESSAGES * 2, null);
        List<com.jungwoo.project.memo.ai.brief.PlanBriefService.UserUtterance> out = new java.util.ArrayList<>();
        for (int i = recent.size() - 1; i >= 0 && out.size() < BRIEF_BASIS_RECENT_MESSAGES; i--) {
            AiMessage m = recent.get(i);
            if (m.getRole() == MessageRole.USER && m.getMessageId() != null && requestMessageId != null
                    && m.getMessageId() <= requestMessageId && m.getContent() != null) {
                out.add(new com.jungwoo.project.memo.ai.brief.PlanBriefService.UserUtterance(m.getMessageId(), m.getContent()));
            }
        }
        return out;
    }

    /**
     * @param conversation        소유권이 확인된 대화방
     * @param requestMessageId    이번 턴을 대표하는 USER 메시지(신규 또는 idempotency 재생 대상)
     * @param replay              true면 새로 스트리밍하지 않고 저장된 결과를 재생한다
     * @param replayUserMessage   replay=true일 때만 값을 가진다
     */
    public record PreparedTurn(AiConversation conversation, Long requestMessageId, boolean replay, AiMessage replayUserMessage) {
        static PreparedTurn proceed(AiConversation conversation, AiMessage requestMessage) {
            return new PreparedTurn(conversation, requestMessage.getMessageId(), false, null);
        }

        static PreparedTurn replay(AiConversation conversation, AiMessage existingUserMessage) {
            return new PreparedTurn(conversation, existingUserMessage.getMessageId(), true, existingUserMessage);
        }
    }

    /**
     * 이번 턴이 마무리 트랜잭션 안에서 저장할 부가 결과: draft 판정(outcome·facts)과 계획 합의 변경(briefOps).
     * 둘 다 null일 수 있다 — outcome이 없으면 draft를 건드리지 않고, briefOps가 비어 있으면 합의를 건드리지 않는다.
     */
    public record DraftTurnCommit(DraftTurnResolver.Outcome outcome, DraftFacts facts,
                                  List<com.jungwoo.project.memo.ai.brief.PlanBriefOp> briefOps,
                                  com.jungwoo.project.memo.ai.brief.PlanBriefService.TurnPeriod briefPeriod) {
        public DraftTurnCommit(DraftTurnResolver.Outcome outcome, DraftFacts facts) {
            this(outcome, facts, null, null);
        }

        public DraftTurnCommit(DraftTurnResolver.Outcome outcome, DraftFacts facts,
                               List<com.jungwoo.project.memo.ai.brief.PlanBriefOp> briefOps) {
            this(outcome, facts, briefOps, null);
        }

        public static DraftTurnCommit briefOnly(List<com.jungwoo.project.memo.ai.brief.PlanBriefOp> briefOps) {
            return new DraftTurnCommit(null, null, briefOps, null);
        }

        public boolean hasBriefOps() {
            return briefOps != null && !briefOps.isEmpty();
        }
    }

    public record TurnCompletionResult(
            AiMessage assistantMessage,
            AiProposalResponse proposalResponseOrNull,
            List<ContextSuggestionResponse> contextSuggestions,
            List<ScheduleSuggestionResponse> scheduleSuggestions,
            /** 이번 턴이 만든 변경 묶음(적용 전). 없으면 null */
            com.jungwoo.project.memo.ai.change.ChangeBundleView changeBundle
    ) {
        public TurnCompletionResult(AiMessage assistantMessage, AiProposalResponse proposalResponseOrNull,
                                    List<ContextSuggestionResponse> contextSuggestions,
                                    List<ScheduleSuggestionResponse> scheduleSuggestions) {
            this(assistantMessage, proposalResponseOrNull, contextSuggestions, scheduleSuggestions, null);
        }
    }

    /** 기간 계획 턴의 결과. draft는 계획 화면의 /api/plans/draft 응답과 같은 모양이다. */
    public record PeriodPlanCompletion(AiMessage assistantMessage, PlanDraftResponse periodPlanDraft) {
    }
}
