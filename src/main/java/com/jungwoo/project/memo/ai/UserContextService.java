package com.jungwoo.project.memo.ai;

import com.jungwoo.project.memo.ai.domain.AiProposal;
import com.jungwoo.project.memo.ai.domain.ContextEvidenceType;
import com.jungwoo.project.memo.ai.domain.ContextSourceType;
import com.jungwoo.project.memo.ai.domain.FactKind;
import com.jungwoo.project.memo.ai.domain.UserContext;
import com.jungwoo.project.memo.ai.domain.UserContextChange;
import com.jungwoo.project.memo.ai.domain.UserContextStatus;
import com.jungwoo.project.memo.ai.dto.UserContextResponse;
import com.jungwoo.project.memo.common.exception.BadRequestException;
import com.jungwoo.project.memo.common.exception.ConflictException;
import com.jungwoo.project.memo.common.exception.ErrorCode;
import com.jungwoo.project.memo.common.exception.NotFoundException;
import com.jungwoo.project.memo.course.CourseMapper;
import com.jungwoo.project.memo.course.domain.Course;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;

/**
 * "AI가 이해한 내 상황" — 사용자 상황의 조회·수정·확인·철회와, 상담 턴의 자동 저장.
 *
 * <p>(2026-09-19) 예전에는 조회만 있었고 변경은 AI 후보를 하나씩 승인하는 길뿐이었다. 지금은:
 * <ul>
 *   <li>사용자가 직접 말한 것·자기평가는 상담 턴이 출처와 범위를 붙여 <b>바로 저장</b>한다(승인 팝업 없음). 대신 언제든
 *       고치고 지울 수 있다.</li>
 *   <li>AI의 추정은 {@link ContextEvidenceType#INFERRED}로 남는다 — 사용자가 "맞아요"로 확인하기 전에는 사실이 아니다.</li>
 *   <li>지운 것은 WITHDRAWN이다. 같은 내용은 다시 저장하지 않는다(대화 기록에서 다시 뽑히는 것을 막는다).</li>
 *   <li>고치면 옛 행은 SUPERSEDED로 남고 새 행이 생긴다. 사용자가 고친 것은 STATED다.</li>
 * </ul>
 *
 * <p>이 서비스는 실행 항목·일정을 바꾸지 않는다. 기억이 바뀌면 그 기억을 근거로 만든 <b>열린 초안</b>이 오래됐다는 사실만
 * 알려 준다(staleDraftIds). 이미 적용한 일정은 승인 없이 바뀌지 않는다.
 *
 * <p>(2026-12-07, 설계 22번) 기억의 수명:
 * <ul>
 *   <li>한 사용자의 기억 변경은 한 줄로 선다 — 기억을 바꾸는 트랜잭션은 처음에 사용자 행을 잠근다(사용자 → 과목 → 기억).</li>
 *   <li>상담의 새 기억은 {@code replaces}로 옛 기억을 바꿀 수 있다(범위가 다 덮고 더 늦은 사용자의 말일 때만). 문장 없이
 *       {@code replaces}만 있으면 거두기(보관)다.</li>
 *   <li>같은 말은 범위(기간)가 같을 때만 합친다. 범위가 다르면 새 기억이다.</li>
 *   <li>있던 기억이 바뀐 일(교체·보관·철회·기간)은 이력(user_context_changes)에 남는다 — 되돌릴 수 있다.</li>
 * </ul>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class UserContextService {

    static final int MAX_CONTENT_CHARS = 300;
    static final int WITHDRAWN_LOOKBACK = 40;

    private final UserContextMapper userContextMapper;
    private final CourseMapper courseMapper;
    private final AiProposalMapper aiProposalMapper;

    /** 변경 결과. staleDraftIds는 이 기억을 근거로 든 열린 계획 초안이다. */
    public record Change(UserContextResponse context, List<Long> staleDraftIds) {
    }

    /**
     * 상담 턴이 저장하려는 한 줄.
     *
     * @param quote 사용자가 실제로 한 말의 일부. STATED·SELF_REPORT는 이 말이 이번 사용자 발화 안에 있을 때만 인정한다
     */
    public record AutoSave(String text, ContextEvidenceType evidenceType, Long courseId, LocalDate scopeStart,
                           LocalDate scopeEnd, String quote, FactKind kind, Long topicId, String label, String help,
                           Long resolves, Long replaces) {

        /** replaces 없이(22번 이전 호출). */
        public AutoSave(String text, ContextEvidenceType evidenceType, Long courseId, LocalDate scopeStart,
                        LocalDate scopeEnd, String quote, FactKind kind, Long topicId, String label, String help,
                        Long resolves) {
            this(text, evidenceType, courseId, scopeStart, scopeEnd, quote, kind, topicId, label, help, resolves, null);
        }

        public AutoSave(String text, ContextEvidenceType evidenceType, Long courseId, LocalDate scopeStart,
                        LocalDate scopeEnd, String quote) {
            this(text, evidenceType, courseId, scopeStart, scopeEnd, quote, null, null, null, null, null, null);
        }
    }

    /**
     * 이번 턴에 있던 기억이 어떻게 됐나(상담 카드 한 줄, 22번 §12). 실제 결과로 만든다.
     *
     * @param kind     {@link #REPLACED}(옛 기억을 새 기억으로 교체) · {@link #KEPT_BOTH}(교체 조건이 안 맞아 둘 다 남김) ·
     *                 {@link #ARCHIVED}(거둠)
     * @param changeId 이력 번호(되돌리기). 둘 다 남김이면 null
     * @param quote    거둠의 근거가 된 사용자 말
     */
    public record TurnChange(String kind, Long changeId, Long oldContextId, String oldText, Long newContextId,
                             String newText, LocalDate newScopeStart, LocalDate newScopeEnd, String quote) {
        public static final String REPLACED = "REPLACED";
        public static final String KEPT_BOTH = "KEPT_BOTH";
        public static final String ARCHIVED = "ARCHIVED";
    }

    /** 상담 턴 저장 결과: 새로 저장(또는 근거를 올린) 기억과, 있던 기억이 바뀐 일. */
    public record TurnSave(List<UserContextResponse> saved, List<TurnChange> changes) {
    }

    /**
     * 사용자 수정. content 말고는 선택이다 — null이면 옛 값을 그대로 둔다.
     *
     * @param topicId 단원을 바꾼다. 0이면 단원 연결을 끊는다
     */
    public record Edit(String content, FactKind kind, Long topicId, String help, String label) {
    }

    /** ACTIVE/STALE만 반환한다(SUPERSEDED/ARCHIVED/WITHDRAWN은 이력일 뿐 현재 화면에 노출하지 않는다). */
    @Transactional(readOnly = true)
    public List<UserContextResponse> listActiveAndStale(Long userId) {
        Map<Long, String> titles = courseTitles(userId);
        return userContextMapper.findActiveAndStaleByUserId(userId, null).stream()
                .map(c -> toResponse(c, titles))
                .toList();
    }

    /** 고치기. 옛 행은 SUPERSEDED로 남기고 새 행을 만든다. 사용자가 고친 것은 사용자의 말이다(STATED). */
    @Transactional
    public Change edit(Long userId, Long contextId, String content) {
        return edit(userId, contextId, new Edit(content, null, null, null, null));
    }

    /**
     * 고치기(종류·단원·도움 수준까지). 고친 것은 지금 한 사용자의 말이라 같은 과목의 같은 현재 상태(진도·시험 범위)를 대체한다.
     */
    @Transactional(isolation = org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    public Change edit(Long userId, Long contextId, Edit edit) {
        String text = normalize(edit == null ? null : edit.content());
        if (text == null) {
            throw new BadRequestException(ErrorCode.INVALID_INPUT_VALUE);
        }
        userContextMapper.lockUser(userId);
        UserContext current = owned(userId, contextId);
        if (current.getCourseId() != null) {
            lockCourse(userId, current.getCourseId());
        }
        FactKind kind = edit.kind() != null ? edit.kind() : current.getFactKind();
        Long topicId = current.getTopicId();
        if (edit.topicId() != null) {
            topicId = edit.topicId() == 0L ? null : edit.topicId();
            if (topicId != null && (current.getCourseId() == null
                    || topicOf(userId, current.getCourseId(), topicId) == null)) {
                throw new BadRequestException(ErrorCode.INVALID_INPUT_VALUE);
            }
        }
        // "NONE"은 도움 수준을 지운다(생략은 그대로 둔다).
        String help = kind == FactKind.RESOLVED
                ? (edit.help() != null ? helpLevel(edit.help()) : current.getHelpLevel()) : null;
        String label = kind == FactKind.EXAM_SCOPE
                ? (edit.label() != null ? label(edit.label()) : current.getFactLabel()) : null;
        int rows = userContextMapper.updateStatusIfIn(contextId, userId, List.of("ACTIVE", "STALE"),
                UserContextStatus.SUPERSEDED);
        if (rows == 0) {
            throw new ConflictException(ErrorCode.CONTEXT_ALREADY_CHANGED);
        }
        LocalDateTime now = LocalDateTime.now();
        List<UserContext> replacedCurrents = new ArrayList<>();
        if (kind != null && kind.singleCurrent() && current.getCourseId() != null) {
            // 사용자가 지금 고친 진도·시험 범위가 현재 값이다. 다른 살아 있는 같은 상태는 대체한다.
            for (UserContext other : sameCurrent(userId, current.getCourseId(), kind, label)) {
                if (userContextMapper.supersede(other.getContextId(), userId) > 0) {
                    replacedCurrents.add(other);
                }
            }
        }
        UserContext next = UserContext.builder()
                .userId(userId).content(text).contentKey(contentKey(text)).status(UserContextStatus.ACTIVE)
                .sourceType(ContextSourceType.USER_EDITED).evidenceType(ContextEvidenceType.STATED)
                .factKind(kind).factLabel(label).helpLevel(help)
                .courseId(current.getCourseId()).topicId(topicId).sectionId(current.getSectionId())
                .scopeStart(current.getScopeStart()).scopeEnd(current.getScopeEnd())
                .sourceMessageId(current.getSourceMessageId()).supersedesContextId(contextId)
                .confirmedAt(now).saidAt(now).build();
        userContextMapper.insert(next);
        if (memoryEvents != null && current.getCourseId() != null) {
            // 연결이 생기기 전의 해결 기억이면 먼저 잇는다(지금은 고친 행이 아직 사슬의 끝이다)
            memoryEvents.restoreLinksOf(userId, current.getCourseId());
        }
        if (memoryEvents != null) {
            // 고친 행이 막힘을 닫은 해결이었으면(종류를 바꿨다 되돌린 경우 포함) 연결을 새 행으로. 연결이 없으면 아무 일도 없다.
            // 새 행이 해결이 아니면 해결 이벤트만 내려가고, 막힘은 STUCK을 유지한다.
            memoryEvents.resolverReplaced(userId, contextId, next.getContextId());
        }
        // 고친 것과 그 때문에 대체된 현재 값은 이력에 남는다(22번 §7 — 되살릴 수 있게).
        logReplaced(userId, current, next.getContextId(), true, UserContextChange.ACTOR_USER, null);
        for (UserContext other : replacedCurrents) {
            logReplaced(userId, other, next.getContextId(), true, UserContextChange.ACTOR_USER, null);
        }
        syncEvents(userId, current.getCourseId());
        UserContext saved = userContextMapper.findByIdAndUserId(next.getContextId(), userId);
        // 옛 id를 근거로 든 초안이 오래된 것이다.
        return new Change(toResponse(saved, courseTitles(userId)), draftsCiting(userId, contextId));
    }

    /** AI 추정을 "맞아요"로 확인한다. */
    @Transactional(isolation = org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    public Change confirm(Long userId, Long contextId) {
        userContextMapper.lockUser(userId);
        UserContext current = owned(userId, contextId);
        if (current.getCourseId() != null) {
            lockCourse(userId, current.getCourseId());
        }
        if (userContextMapper.confirmInferred(contextId, userId, LocalDateTime.now()) == 0) {
            throw new ConflictException(ErrorCode.CONTEXT_ALREADY_CHANGED);
        }
        FactKind kind = current.getFactKind();
        if (kind != null && kind.singleCurrent() && current.getCourseId() != null) {
            // 확인한 값이 현재 진도·시험 범위다.
            for (UserContext other : sameCurrent(userId, current.getCourseId(), kind, current.getFactLabel())) {
                if (!other.getContextId().equals(contextId)
                        && userContextMapper.supersede(other.getContextId(), userId) > 0) {
                    logReplaced(userId, other, contextId, false, UserContextChange.ACTOR_USER, null);
                }
            }
        }
        syncEvents(userId, current.getCourseId());
        return new Change(toResponse(userContextMapper.findByIdAndUserId(contextId, userId), courseTitles(userId)),
                draftsCiting(userId, contextId));
    }

    /**
     * 다시 기억하지 않기(철회). 행은 남는다 — 같은 내용이 다시 저장되는 것을 막는 근거다. 이력에 남아 되살릴 수 있다(막음도 풀린다).
     */
    @Transactional(isolation = org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    public Change withdraw(Long userId, Long contextId) {
        // 자동 저장과 같은 잠금 — 철회 검사와 저장 사이에 철회가 끼어 같은 내용이 다시 들어가지 않게.
        userContextMapper.lockUser(userId);
        UserContext current = owned(userId, contextId);
        if (current.getCourseId() != null) {
            lockCourse(userId, current.getCourseId());
        }
        if (userContextMapper.withdraw(contextId, userId, LocalDateTime.now()) == 0) {
            throw new ConflictException(ErrorCode.CONTEXT_ALREADY_CHANGED);
        }
        record(UserContextChange.builder()
                .userId(userId).contextId(contextId)
                .action(UserContextChange.WITHDRAWN).actor(UserContextChange.ACTOR_USER)
                .prevStatus(liveStatus(current))
                .prevScopeStart(current.getScopeStart()).prevScopeEnd(current.getScopeEnd())
                .newScopeStart(current.getScopeStart()).newScopeEnd(current.getScopeEnd())
                .contextVersion(versionOf(userId, contextId)).build());
        current.setStatus(UserContextStatus.WITHDRAWN);
        syncEvents(userId, current.getCourseId());
        return new Change(toResponse(current, courseTitles(userId)), draftsCiting(userId, contextId));
    }

    /**
     * 지우기(22번 §7): 이것만 보관한다(ARCHIVED). 같은 말을 다시 하면 다시 기억한다 — 기간 한정 말은 시험 때마다 되풀이되므로
     * 이쪽이 기본이다. 이력에 남아 되살릴 수 있다.
     */
    @Transactional(isolation = org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    public Change archive(Long userId, Long contextId) {
        userContextMapper.lockUser(userId);
        UserContext current = owned(userId, contextId);
        if (current.getCourseId() != null) {
            lockCourse(userId, current.getCourseId());
        }
        if (userContextMapper.updateStatusIfVersion(contextId, userId, UserContextStatus.ARCHIVED, null) == 0) {
            throw new ConflictException(ErrorCode.CONTEXT_ALREADY_CHANGED);
        }
        record(UserContextChange.builder()
                .userId(userId).contextId(contextId)
                .action(UserContextChange.ARCHIVED).actor(UserContextChange.ACTOR_USER)
                .prevStatus(liveStatus(current))
                .prevScopeStart(current.getScopeStart()).prevScopeEnd(current.getScopeEnd())
                .newScopeStart(current.getScopeStart()).newScopeEnd(current.getScopeEnd())
                .contextVersion(versionOf(userId, contextId)).build());
        syncEvents(userId, current.getCourseId());
        UserContext after = userContextMapper.findByIdAndUserId(contextId, userId);
        if (after == null) {
            current.setStatus(UserContextStatus.ARCHIVED);
            after = current;
        }
        return new Change(toResponse(after, courseTitles(userId)), draftsCiting(userId, contextId));
    }

    /**
     * 상담 턴의 자동 저장. 실패해도 턴은 실패하지 않는다(호출자가 잡는다).
     */
    @Transactional(isolation = org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    public List<UserContextResponse> autoSave(Long userId, Long sourceMessageId, String userMessage, List<AutoSave> ops,
                                              int maxPerTurn) {
        return autoSave(userId, sourceMessageId, userMessage, ops, maxPerTurn, null, null);
    }

    /**
     * 상담 턴의 자동 저장.
     *
     * <p>서버가 지키는 것:
     * <ol>
     *   <li>STATED·SELF_REPORT는 인용(quote)이 이번 사용자 발화 안에 있고, 문장 속 숫자도 전부 사용자 발화에 있어야 한다 —
     *       아니면 AI의 추정으로 낮춘다. AI의 말이 사용자 동의 없이 사용자 상태가 되지 않는다.</li>
     *   <li>단원 연결은 그 과목의 살아 있는 단원만. 사용자 말로 인정하려면 사용자가 그 단원을 실제로 가리켰어야 한다.</li>
     *   <li>사용자가 지운 것과 같은 내용(과목·단원·본문 키)은 이력 전체에서 막는다. 같은 것이 이미 있으면 새로 만들지 않고,
     *       AI 추정이던 것을 사용자가 직접 말했으면 근거만 올린다.</li>
     *   <li>진도·시험 범위는 과목(·시험 이름)당 하나. 확인된 사용자 발화(STATED)가 더 늦게 한 말일 때만 옛 값을 대체한다 —
     *       늦게 끝난 옛 턴이 사용자의 정정을 되돌리지 못한다. 추정은 확인된 값을 덮지 않는다.</li>
     *   <li>막힘은 해결이 그 막힘을 명시적으로 가리키고(resolves) 사용자가 말한 것일 때만 닫힌다.</li>
     *   <li>프로젝트는 사용자의 것만. 남의 과목 id가 붙은 것은 저장하지 않는다.</li>
     * </ol>
     *
     * @param saidAt          근거 발화 시각(사용자 메시지 created_at). null이면 지금
     * @param defaultCourseId 과목 대화의 과목. 과목을 적지 않은 과목 사실(진도·시험·막힘·해결)에 쓴다
     * @return 이번 턴에 새로 저장(또는 근거를 올린) 것
     */
    /*
     * READ COMMITTED: 과목 행을 잠근 뒤 읽는 기억이 잠금을 기다리는 사이 커밋된 다른 턴의 저장을 봐야 한다. 기본(REPEATABLE
     * READ)이면 잠금 전 첫 조회 때의 스냅숏을 계속 읽어, 동시에 저장한 두 진도가 서로를 못 보고 둘 다 남는다(DB 테스트로 재현).
     */
    @Transactional(isolation = org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    public List<UserContextResponse> autoSave(Long userId, Long sourceMessageId, String userMessage, List<AutoSave> ops,
                                              int maxPerTurn, LocalDateTime saidAt, Long defaultCourseId) {
        return autoSave(userId, sourceMessageId, userMessage, ops, maxPerTurn, saidAt, defaultCourseId, null);
    }

    /**
     * 사진 문맥: 사용자가 사진을 가리키며("이 문제 모르겠어") 말했고 그 사진이 단원 하나에 연결돼 있다. 서버가 정한 값이다(모델 아님).
     *
     * @param topicId 사진의 단원
     * @param photoId 그 사진(자료 id) — 사진 연결을 고치면 이 기억의 단원도 따라간다
     */
    public record PhotoRef(Long topicId, Long photoId, List<Long> allPhotoIds) {

        public PhotoRef(Long topicId, Long photoId) {
            this(topicId, photoId, photoId == null ? List.of() : List.of(photoId));
        }
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.jungwoo.project.memo.learning.TopicMaterialLinkMapper photoLinkMapper;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.jungwoo.project.memo.material.CourseMaterialMapper photoMaterialMapper;

    /**
     * 사진의 지금 단원(과목 잠금 아래에서 다시 읽는다). 사진 단원 변경도 같은 잠금을 쓰므로, 잠금 전에 본 단원이 그 사이 바뀌었으면
     * 바뀐 단원을 쓴다. 사진이 지워졌거나 연결이 없거나 여러 단원이면 null(단원을 채우지 않는다).
     */
    private Long currentPhotoTopic(Long userId, PhotoRef photo) {
        if (photo == null || photo.photoId() == null) {
            return null;
        }
        if (photoLinkMapper == null || photoMaterialMapper == null) {
            return photo.topicId();
        }
        // 그 발화가 가리킨 활성 사진 전부가 지금도 살아 있고, 모두 같은 단원 하나에 연결돼 있을 때만.
        List<Long> photos = photo.allPhotoIds() == null || photo.allPhotoIds().isEmpty()
                ? List.of(photo.photoId()) : photo.allPhotoIds();
        java.util.Set<Long> topics = new java.util.HashSet<>();
        for (Long id : photos) {
            if (photoMaterialMapper.findByIdAndUserId(id, userId) == null) {
                return null;
            }
            List<Long> own = photoLinkMapper.findActiveByMaterialId(id, userId).stream()
                    .map(com.jungwoo.project.memo.learning.domain.TopicMaterialLink::getTopicId).distinct().toList();
            if (own.size() != 1) {
                return null;
            }
            topics.add(own.get(0));
        }
        return topics.size() == 1 ? topics.iterator().next() : null;
    }

    /**
     * 위와 같되, 단원을 말하지 않은 막힘·해결이면 사진 문맥의 단원을 쓴다. 사용자가 다른 단원을 직접 말했으면 그쪽이 우선이다.
     */
    @Transactional(isolation = org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    public List<UserContextResponse> autoSave(Long userId, Long sourceMessageId, String userMessage, List<AutoSave> ops,
                                              int maxPerTurn, LocalDateTime saidAt, Long defaultCourseId, PhotoRef photo) {
        return saveTurn(userId, sourceMessageId, userMessage, ops, maxPerTurn, saidAt, defaultCourseId, photo, true).saved();
    }

    /**
     * 상담 턴의 기억 저장(22번 §5). 한 턴의 줄을 한 트랜잭션에서 적힌 순서대로 처리한다: 근거 확인(18번) → 결과 행(같은 말을 같은
     * 범위로 다시 했으면 그 행, 아니면 새 행) → {@code replaces}. 문장 없이 {@code replaces}만 있으면 거두기다.
     *
     * <p>교체는 대상이 살아 있는 그 사용자의 것이고, 이 줄이 사용자의 말이고, 자료 원문 턴이 아니고, 새 말의 범위(기간·과목)가 옛 기억을
     * 다 덮고, 새 말이 더 늦은 말일 때만 한다. 아니면 새 기억만 더한다(둘 다 남김). 있던 기억이 바뀐 일은 이력에 남는다.
     *
     * @param allowReplace 자료 원문을 실은 턴이면 false — 교체·거두기 없이 더하기만 한다(주입 방어. 상담 출력 거르기와 이중으로 막는다)
     */
    @Transactional(isolation = org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    public TurnSave saveTurn(Long userId, Long sourceMessageId, String userMessage, List<AutoSave> ops, int maxPerTurn,
                             LocalDateTime saidAt, Long defaultCourseId, PhotoRef photo, boolean allowReplace) {
        if (ops == null || ops.isEmpty()) {
            return new TurnSave(List.of(), List.of());
        }
        // 사용자 → 과목 → 기억 순으로 잠근다(22번 §7). 과목 없는 기억도 한 사용자 안에서 줄을 선다.
        userContextMapper.lockUser(userId);
        LocalDateTime said = saidAt == null ? LocalDateTime.now() : saidAt;
        Map<Long, String> titles = courseTitles(userId);
        List<AutoSave> picked = lastOfSingleCurrent(ops);
        // 과목 id 순서로 잠근다 — 두 대화가 동시에 저장해도 "과목당 하나"가 깨지지 않고 교착도 없다.
        TreeSet<Long> courses = new TreeSet<>();
        for (AutoSave op : picked) {
            Long c = courseOf(op, titles, defaultCourseId);
            if (c != null) {
                courses.add(c);
            }
            if (op.replaces() != null) {
                // 교체·거두기 대상이 과목 사실이면 그 과목도 잠근다(행의 과목은 바뀌지 않는다. 대상은 잠근 뒤 다시 읽는다).
                UserContext t = userContextMapper.findByIdAndUserId(op.replaces(), userId);
                if (t != null && t.getCourseId() != null) {
                    courses.add(t.getCourseId());
                }
            }
        }
        courses.forEach(c -> lockCourse(userId, c));
        Long photoTopic = currentPhotoTopic(userId, photo);

        // 예전 철회 행(본문 키 없음)은 그 사용자의 것 전부를 같은 정규화로 비교한다 — 최근 몇 건으로 자르지 않는다.
        List<UserContext> withdrawnLegacy = userContextMapper.findLegacyWithdrawnByUserId(userId);
        String saidKey = key(userMessage);
        List<UserContextResponse> saved = new ArrayList<>();
        List<TurnChange> changes = new ArrayList<>();
        // 이번 턴에 만들거나 바꾼 행. replaces가 가리켜도 무시한다 — 자기 교체·순환·한 대상을 두 줄이 가리키면 앞 줄이 이긴다.
        Set<Long> touched = new HashSet<>();
        // 이번 턴에 새로 만든 행. 같은 새 문장의 다음 줄이 그 행으로 다른 기억을 바꾸면(한 줄에 replaces는 하나뿐이다) 그 교체도
        // "이번 턴에 생긴 새 기억"의 교체로 적는다 — 되살리기가 한 묶음으로 함께 되돌린다(22번 §7).
        Set<Long> createdNow = new HashSet<>();
        for (AutoSave op : picked) {
            String text = normalize(op.text());
            if (text == null) {
                if (op.replaces() != null) {
                    TurnChange retracted = retract(userId, op, saidKey, said, sourceMessageId, allowReplace, touched);
                    if (retracted != null) {
                        changes.add(retracted);
                    }
                }
                continue;
            }
            if (saved.size() >= maxPerTurn) {
                continue;
            }
            if (op.courseId() != null && !titles.containsKey(op.courseId())) {
                log.info("상담 자동 저장: 사용자의 프로젝트가 아니라 저장하지 않는다. userId={}", userId);
                continue;
            }
            Long courseId = courseOf(op, titles, defaultCourseId);
            FactKind kind = op.kind();
            String k = contentKey(text);

            ContextEvidenceType type = op.evidenceType() == null ? ContextEvidenceType.INFERRED : op.evidenceType();
            if (type == ContextEvidenceType.OBSERVED) {
                type = ContextEvidenceType.INFERRED; // 관찰은 서버가 실행 기록에서만 만든다. 모델이 주장할 수 없다.
            }
            if (type != ContextEvidenceType.INFERRED) {
                String quote = key(op.quote());
                if (quote.length() < 2 || !saidKey.contains(quote) || !StudyFactRules.numbersBackedBy(text, userMessage)) {
                    type = ContextEvidenceType.INFERRED;
                }
            }
            if (type != ContextEvidenceType.INFERRED && !StudyFactRules.kindBackedBy(kind, op.quote())) {
                // 인용에 그 종류의 단서가 없다(예: "어려워"를 진도로 적음) — 사용자 말로 그 종류가 되지 않는다.
                type = ContextEvidenceType.INFERRED;
            }
            // 해결 대상(막힘)은 먼저 정한다 — 단원은 대상에서 승계하고, 숫자 대조는 대상 단원 제목까지 본다.
            UserContext target = null;
            com.jungwoo.project.memo.learning.domain.CourseTopic targetTopic = null;
            if (kind == FactKind.RESOLVED && op.resolves() != null && courseId != null) {
                target = userContextMapper.findActiveAndStaleByCourse(userId, courseId).stream()
                        .filter(e -> e.getContextId().equals(op.resolves()) && e.getFactKind() == FactKind.DIFFICULTY)
                        .findFirst().orElse(null);
                if (target != null && target.getTopicId() != null) {
                    targetTopic = topicOf(userId, courseId, target.getTopicId());
                }
            }
            if (type == ContextEvidenceType.INFERRED && targetTopic != null && op.evidenceType() != null
                    && op.evidenceType() != ContextEvidenceType.INFERRED && op.evidenceType() != ContextEvidenceType.OBSERVED) {
                // 대상 단원 번호를 문장에 보충했을 뿐이면 사용자 말로 다시 본다(인용은 여전히 발화 안에 있어야 한다).
                String quote = key(op.quote());
                if (quote.length() >= 2 && saidKey.contains(quote)
                        && StudyFactRules.numbersBackedBy(text, userMessage + " " + targetTopic.getTitle())) {
                    type = op.evidenceType();
                }
            }
            Long topicId = null;
            if (op.topicId() != null && courseId != null) {
                com.jungwoo.project.memo.learning.domain.CourseTopic topic = topicOf(userId, courseId, op.topicId());
                if (topic != null && (type == ContextEvidenceType.INFERRED
                        || StudyFactRules.mentionsTopic(userMessage, topic.getTitle(), topic.getSourceTocSeq()))) {
                    topicId = topic.getTopicId();
                }
            }
            // 시험 이름도 사용자가 실제로 쓴 말이어야 한다(모델이 지어낸 이름이 확인된 상태에 들어가지 않게).
            String rawLabel = kind == FactKind.EXAM_SCOPE ? label(op.label()) : null;
            String label = rawLabel != null && key(rawLabel).length() >= 2 && saidKey.contains(key(rawLabel)) ? rawLabel : null;
            boolean userSaid = type == ContextEvidenceType.STATED || type == ContextEvidenceType.SELF_REPORT;
            if (target != null) {
                if (!userSaid || !StudyFactRules.kindBackedBy(FactKind.RESOLVED, op.quote())
                        || (topicId != null && target.getTopicId() != null && !topicId.equals(target.getTopicId()))) {
                    target = null; // 사용자 말이 아니거나 다른 단원을 가리킨다 — 막힘을 닫지 않는다
                } else if (target.getTopicId() != null) {
                    topicId = target.getTopicId();
                }
            }
            String help = kind == FactKind.RESOLVED && userSaid ? helpLevel(op.help()) : null;
            Long topicPhotoId = null;
            if (target != null && Objects.equals(topicId, target.getTopicId())) {
                topicPhotoId = target.getTopicPhotoId(); // 막힘이 사진에서 단원을 얻었으면 해결도 같은 사진을 따른다
            }
            if (topicId == null && photoTopic != null && courseId != null
                    && (kind == FactKind.DIFFICULTY || kind == FactKind.RESOLVED)
                    && topicOf(userId, courseId, photoTopic) != null) {
                topicId = photoTopic;
                topicPhotoId = photo.photoId();
            }

            if (userContextMapper.countWithdrawnByKey(userId, courseId, topicId, k) > 0
                    || withdrawnLegacy.stream().anyMatch(w -> key(w.getContent()).equals(key(text)))) {
                log.info("상담 자동 저장: 사용자가 지운 내용과 같아 저장하지 않는다. userId={}", userId);
                continue;
            }
            LocalDate start = op.scopeStart();
            LocalDate end = op.scopeEnd();
            if (start != null && end != null && end.isBefore(start)) {
                start = null;
                end = null;
            }
            final LocalDate scopeStart = start;
            final LocalDate scopeEnd = end;
            List<UserContext> live = courseId == null
                    ? userContextMapper.findActiveAndStaleByUserId(userId, null).stream()
                            .filter(c -> c.getCourseId() == null).toList()
                    : userContextMapper.findActiveAndStaleByCourse(userId, courseId);
            final Long topic = topicId;
            // 같은 말은 범위(기간)가 같을 때만 합친다(22번 §6) — 범위가 다르면 새 기억이다. 여럿이면 가장 최근에 말한 것(목록 순).
            UserContext same = live.stream().filter(e -> key(e.getContent()).equals(key(text))
                    && (kind == null || e.getFactKind() == null || e.getFactKind() == kind)
                    && (kind != FactKind.EXAM_SCOPE || Objects.equals(key(e.getFactLabel()), key(label)))
                    && (topic == null || e.getTopicId() == null || topic.equals(e.getTopicId()))
                    && Objects.equals(e.getScopeStart(), scopeStart) && Objects.equals(e.getScopeEnd(), scopeEnd))
                    .findFirst().orElse(null);
            if (same != null) {
                boolean sameCreatedNow = createdNow.contains(same.getContextId());
                UserContextResponse promoted = restated(userId, same, sameCreatedNow, live, kind, label, type, text, op,
                        said, sourceMessageId, titles, touched, changes);
                if (promoted != null) {
                    saved.add(promoted);
                }
                // 같은 해결을 다시 말해도 새로 가리킨 막힘은 닫는다.
                if (target != null && !target.getContextId().equals(same.getContextId())
                        && userContextMapper.supersede(target.getContextId(), userId) > 0) {
                    touched.add(target.getContextId());
                    linkResolution(userId, target.getContextId(), same.getContextId());
                }
                FactKind sameKind = kind != null ? kind : same.getFactKind();
                ReplaceCheck check = checkReplace(userId, op.replaces(), same.getContextId(),
                        canReplace(type, sameKind, text, op.quote()), scopeStart, scopeEnd, courseId, said,
                        sourceMessageId, allowReplace, touched);
                if (check != null) {
                    changes.add(applyReplace(userId, check, same.getContextId(), same.getContent(), sameCreatedNow,
                            scopeStart, scopeEnd, sourceMessageId, touched));
                }
                touched.add(same.getContextId());
                continue;
            }

            Long supersedes = null;
            List<UserContext> replacedCurrents = new ArrayList<>();
            if (kind != null && kind.singleCurrent() && courseId != null) {
                List<UserContext> currents = live.stream().filter(e -> e.getFactKind() == kind
                        && Objects.equals(e.getFactLabel(), label)).toList();
                if (type != ContextEvidenceType.STATED) {
                    // 추정·자기평가는 확인된 진도·시험 범위를 덮지 않는다(그런 값이 있으면 저장도 하지 않는다).
                    if (currents.stream().anyMatch(e -> e.getEvidenceType() == ContextEvidenceType.STATED)) {
                        continue;
                    }
                } else if (!StudyFactRules.assertsCurrentState(text, op.quote())) {
                    // 인용이 그 주장을 직접 담지 않는다(숫자가 인용 밖·부정·질문·가정) — 확인 전 후보로만 남기고 대체하지 않는다.
                    type = ContextEvidenceType.INFERRED;
                    if (currents.stream().anyMatch(e -> e.getEvidenceType() == ContextEvidenceType.STATED)) {
                        continue;
                    }
                } else {
                    boolean newer = currents.stream().allMatch(e -> isLater(said, sourceMessageId, e));
                    if (!newer) {
                        log.info("상담 자동 저장: 더 늦게 확인된 {}가 있어 옛 턴의 값을 저장하지 않는다. userId={}", kind, userId);
                        continue;
                    }
                    for (UserContext e : currents) {
                        if (userContextMapper.supersede(e.getContextId(), userId) > 0) {
                            supersedes = e.getContextId();
                            replacedCurrents.add(e);
                            touched.add(e.getContextId());
                        }
                    }
                }
            }
            boolean closedTarget = false;
            if (target != null && userContextMapper.supersede(target.getContextId(), userId) > 0) {
                supersedes = target.getContextId();
                closedTarget = true;
                touched.add(target.getContextId());
            }
            // replaces는 저장 전에 본다 — 교체하면 새 행을 supersedes로도 잇는다. 막힘은 잇지 않는다(막힘을 가리키는 supersedes는
            // 해결의 뜻으로 읽힌다 — MemoryEventRecorder.restoreLinks). 이력이 관계를 남긴다.
            ReplaceCheck check = checkReplace(userId, op.replaces(), null, canReplace(type, kind, text, op.quote()),
                    scopeStart, scopeEnd, courseId, said, sourceMessageId, allowReplace, touched);
            if (supersedes == null && check != null && check.allowed()
                    && check.target().getFactKind() != FactKind.DIFFICULTY) {
                supersedes = check.target().getContextId();
            }

            UserContext row = UserContext.builder()
                    .userId(userId).content(text).contentKey(k).status(UserContextStatus.ACTIVE)
                    .sourceType(ContextSourceType.CONSULT_AUTO).evidenceType(type).courseId(courseId)
                    .factKind(kind).factLabel(label).helpLevel(help).topicId(topicId).topicPhotoId(topicPhotoId)
                    .scopeStart(scopeStart).scopeEnd(scopeEnd).sourceMessageId(sourceMessageId)
                    .supersedesContextId(supersedes)
                    .confirmedAt(type == ContextEvidenceType.INFERRED ? null : LocalDateTime.now())
                    .saidAt(said).build();
            userContextMapper.insert(row);
            createdNow.add(row.getContextId());
            if (closedTarget) {
                linkResolution(userId, target.getContextId(), row.getContextId());
            }
            // 진도·시험 범위의 현재 값 대체도 이력에 남긴다(22번 §5 끝 — 막힘을 닫는 해결은 학습 이벤트 연결이 따로 있어 넣지 않는다).
            for (UserContext e : replacedCurrents) {
                Long changeId = logReplaced(userId, e, row.getContextId(), true, UserContextChange.ACTOR_CONSULT,
                        sourceMessageId);
                changes.add(new TurnChange(TurnChange.REPLACED, changeId, e.getContextId(), e.getContent(),
                        row.getContextId(), text, scopeStart, scopeEnd, null));
            }
            if (check != null) {
                changes.add(applyReplace(userId, check, row.getContextId(), text, true, scopeStart, scopeEnd,
                        sourceMessageId, touched));
            }
            touched.add(row.getContextId());
            UserContextResponse response = toResponse(userContextMapper.findByIdAndUserId(row.getContextId(), userId), titles);
            if (response != null && topicId != null) {
                com.jungwoo.project.memo.learning.domain.CourseTopic t = topicOf(userId, courseId, topicId);
                response.setTopicTitle(t == null ? null : t.getTitle());
            }
            saved.add(response);
        }
        // 같은 턴의 다음 줄이 결과 행의 근거를 올리면 그 행의 판이 오른다(추정 → 확인). 앞 줄의 교체 이력은 그 전 판을 적었으므로
        // 턴이 끝난 뒤의 판으로 맞춘다 — 되살리기는 "이 턴 뒤로 바뀌지 않았나"를 이 판으로 본다(22번 §7).
        List<Long> replacedIds = changes.stream()
                .filter(c -> TurnChange.REPLACED.equals(c.kind()) && c.changeId() != null)
                .map(TurnChange::changeId).toList();
        if (changeMapper != null && !replacedIds.isEmpty()) {
            changeMapper.refreshNewVersions(userId, replacedIds);
        }
        courses.forEach(c -> syncEvents(userId, c));
        return new TurnSave(saved, changes);
    }

    /**
     * 이미 있는 같은 내용을 같은 범위로 다시 말했다(22번 §6). 새로 만들지 않되 대체 규칙은 같게 적용한다: 진도·시험 범위는 인용이 그
     * 주장을 담고 더 늦은 말일 때만 다른 현재 값을 대체하고, 추정이던 것은 근거를 올리고, 이미 확인된 것은 발화 시각을 새로 한다(그 뒤에
     * 늦게 끝난 옛 턴이 이 값을 덮지 못하게). 범위는 바꾸지 않는다 — 범위가 다르면 호출자가 새 기억을 만든다.
     *
     * <p>이 행을 먼저 고친 뒤 다른 현재 값을 대체한다 — 이력에 적는 이 행의 판이 턴이 끝난 뒤의 판과 같아야 되돌릴 수 있다.
     *
     * <p>근거를 올릴 때 발화 시각·메시지는 이번 사용자 말의 것이다 — 더 늦은 추정이 먼저 저장돼 있어도 그 시각을 쓰지 않는다.
     * 확인된 말의 시각은 "사용자가 언제 말했나"이고 교체의 최신성 비교가 그 시각을 본다. 추정의 시각을 쓰면, 그 사이에 사용자가
     * 실제로 한 다른 말보다 이 말이 늦은 것처럼 보인다(2026-12-07 Codex 2차 검토 — 1차의 "시각을 뒤로 돌리지 말라"를 되돌림).
     *
     * @param createdNow same이 이번 턴에 새로 만든 행인가 — 그 행으로 대체한 현재 값은 새 기억의 교체로 적는다(한 묶음)
     * @return 근거를 올렸으면 그 행(화면 알림용), 아니면 null
     */
    private UserContextResponse restated(Long userId, UserContext same, boolean createdNow, List<UserContext> live,
                                         FactKind kind, String label,
                                         ContextEvidenceType type, String text, AutoSave op, LocalDateTime said,
                                         Long sourceMessageId, Map<Long, String> titles, Set<Long> touched,
                                         List<TurnChange> changes) {
        boolean userSaid = type == ContextEvidenceType.STATED || type == ContextEvidenceType.SELF_REPORT;
        if (!userSaid) {
            return null;
        }
        FactKind k = kind != null ? kind : same.getFactKind();
        List<UserContext> others = List.of();
        if (k != null && k.singleCurrent()) {
            if (type != ContextEvidenceType.STATED || !StudyFactRules.assertsCurrentState(text, op.quote())) {
                return null;
            }
            others = live.stream().filter(e -> !e.getContextId().equals(same.getContextId())
                    && e.getFactKind() == k && Objects.equals(e.getFactLabel(), label)).toList();
            if (!others.stream().allMatch(e -> isLater(said, sourceMessageId, e))) {
                return null;
            }
        }
        UserContextResponse promoted = null;
        if (same.getEvidenceType() == ContextEvidenceType.INFERRED && type == ContextEvidenceType.STATED) {
            if (userContextMapper.promoteToStated(same.getContextId(), userId, said, sourceMessageId) == 0) {
                return null;
            }
            promoted = toResponse(userContextMapper.findByIdAndUserId(same.getContextId(), userId), titles);
        } else if (isLater(said, sourceMessageId, same)) {
            userContextMapper.touchSaid(same.getContextId(), userId, said, sourceMessageId);
        }
        for (UserContext e : others) {
            if (userContextMapper.supersede(e.getContextId(), userId) > 0) {
                touched.add(e.getContextId());
                Long changeId = logReplaced(userId, e, same.getContextId(), createdNow, UserContextChange.ACTOR_CONSULT,
                        sourceMessageId);
                changes.add(new TurnChange(TurnChange.REPLACED, changeId, e.getContextId(), e.getContent(),
                        same.getContextId(), same.getContent(), same.getScopeStart(), same.getScopeEnd(), null));
            }
        }
        return promoted;
    }

    /** replaces 검사 결과: 대상(살아 있는 그 사용자의 것)과, 교체 조건(22번 §5)을 다 만족하는지. */
    private record ReplaceCheck(UserContext target, boolean allowed) {
    }

    /**
     * replaces가 가리킨 기억을 본다(사용자·과목 잠금 아래에서 다시 읽는다). 대상이 없거나 남의 것이거나 살아 있지 않거나, 결과 행
     * 자신이거나 이번 턴에 이미 만들거나 바꾼 행이면 null — 카드에도 남기지 않는다.
     */
    private ReplaceCheck checkReplace(Long userId, Long replaces, Long resultId, boolean canReplace, LocalDate start,
                                      LocalDate end, Long courseId, LocalDateTime said, Long sourceMessageId,
                                      boolean allowReplace, Set<Long> touched) {
        if (replaces == null || replaces.equals(resultId) || touched.contains(replaces)) {
            return null;
        }
        UserContext target = userContextMapper.findByIdAndUserId(replaces, userId);
        if (target == null || !isLive(target)) {
            return null;
        }
        boolean allowed = allowReplace && canReplace && isLater(said, sourceMessageId, target)
                && covers(start, end, courseId, target.getScopeStart(), target.getScopeEnd(), target.getCourseId());
        if (!allowed) {
            log.info("상담 교체: 조건이 맞지 않아 둘 다 남긴다. userId={}, target={}", userId, replaces);
        }
        return new ReplaceCheck(target, allowed);
    }

    /** 교체하거나(조건 만족) 둘 다 남긴다. 카드 한 줄을 돌려준다. */
    private TurnChange applyReplace(Long userId, ReplaceCheck check, Long resultId, String resultText, boolean created,
                                    LocalDate start, LocalDate end, Long sourceMessageId, Set<Long> touched) {
        UserContext target = check.target();
        if (check.allowed() && userContextMapper.updateStatusIfVersion(target.getContextId(), userId,
                UserContextStatus.SUPERSEDED, target.getVersion()) > 0) {
            touched.add(target.getContextId());
            Long changeId = logReplaced(userId, target, resultId, created, UserContextChange.ACTOR_CONSULT,
                    sourceMessageId);
            return new TurnChange(TurnChange.REPLACED, changeId, target.getContextId(), target.getContent(), resultId,
                    resultText, start, end, null);
        }
        return new TurnChange(TurnChange.KEPT_BOTH, null, target.getContextId(), target.getContent(), resultId,
                resultText, start, end, null);
    }

    /**
     * 거두기(22번 §5): 새 문장 없이 replaces만 있다. 인용이 이번 사용자 말 안에 있고(두 글자 이상), 대상이 살아 있는 그 사용자의 것이고,
     * 자료 원문 턴이 아니고, 거두는 말이 그 기억보다 늦을 때만 보관(ARCHIVED)한다. 하나라도 어긋나면 아무것도 바꾸지 않는다 — 남길
     * 문장이 없다. 서버는 인용의 뜻까지 보지 못하므로 카드·이력에 인용을 함께 남기고 되돌릴 수 있게 한다.
     */
    private TurnChange retract(Long userId, AutoSave op, String saidKey, LocalDateTime said, Long sourceMessageId,
                               boolean allowReplace, Set<Long> touched) {
        String quote = op.quote() == null ? "" : op.quote().strip().replaceAll("\\s+", " ");
        String quoteKey = key(quote);
        if (!allowReplace || quoteKey.length() < 2 || !saidKey.contains(quoteKey) || touched.contains(op.replaces())) {
            log.info("상담 거두기: 조건이 맞지 않아 그대로 둔다. userId={}", userId);
            return null;
        }
        UserContext target = userContextMapper.findByIdAndUserId(op.replaces(), userId);
        if (target == null || !isLive(target) || !isLater(said, sourceMessageId, target)) {
            log.info("상담 거두기: 대상이 없거나 그 뒤에 다시 말한 기억이라 그대로 둔다. userId={}", userId);
            return null;
        }
        if (userContextMapper.updateStatusIfVersion(target.getContextId(), userId, UserContextStatus.ARCHIVED,
                target.getVersion()) == 0) {
            return null;
        }
        touched.add(target.getContextId());
        String shown = quote.length() > 120 ? quote.substring(0, 120) : quote;
        Long changeId = record(UserContextChange.builder()
                .userId(userId).contextId(target.getContextId())
                .action(UserContextChange.ARCHIVED).actor(UserContextChange.ACTOR_CONSULT)
                .prevStatus(liveStatus(target))
                .prevScopeStart(target.getScopeStart()).prevScopeEnd(target.getScopeEnd())
                .newScopeStart(target.getScopeStart()).newScopeEnd(target.getScopeEnd())
                .contextVersion(versionOf(userId, target.getContextId()))
                .reason("사용자 말: " + shown).sourceMessageId(sourceMessageId).build());
        return new TurnChange(TurnChange.ARCHIVED, changeId, target.getContextId(), target.getContent(), null, null,
                null, null, shown);
    }

    /**
     * 이 줄이 다른 기억을 바꿀 만한 사용자의 말인가(22번 §5 조건 2). AI 추정은 더하기만 한다. 진도·시험 범위는 그 주장을 직접 담은
     * 확인된 말만(18번의 현재 값 대체와 같은 기준).
     */
    static boolean canReplace(ContextEvidenceType type, FactKind kind, String text, String quote) {
        boolean userSaid = type == ContextEvidenceType.STATED || type == ContextEvidenceType.SELF_REPORT;
        if (!userSaid) {
            return false;
        }
        if (kind != null && kind.singleCurrent()) {
            return type == ContextEvidenceType.STATED && StudyFactRules.assertsCurrentState(text, quote);
        }
        return true;
    }

    /**
     * 새 말의 범위가 옛 기억의 범위를 다 덮나(22번 §5 조건 4). 기간: 기간 없는 새 말은 무엇이든 덮고, 기간 있는 새 말은 옛 기간을 포함할
     * 때만 덮는다(기간 없는 옛 말은 덮지 못한다). 한쪽 끝만 있는 기간은 다른 쪽이 열린 것이다. 과목: 모든 과목에 대한 새 말은 무엇이든
     * 덮고, 한 과목의 새 말은 같은 과목의 옛 말만 덮는다.
     */
    static boolean covers(LocalDate newStart, LocalDate newEnd, Long newCourse,
                          LocalDate oldStart, LocalDate oldEnd, Long oldCourse) {
        boolean startOk = newStart == null || (oldStart != null && !newStart.isAfter(oldStart));
        boolean endOk = newEnd == null || (oldEnd != null && !newEnd.isBefore(oldEnd));
        boolean courseOk = newCourse == null || Objects.equals(newCourse, oldCourse);
        return startOk && endOk && courseOk;
    }

    static boolean isLive(UserContext c) {
        return c.getStatus() == UserContextStatus.ACTIVE || c.getStatus() == UserContextStatus.STALE;
    }

    /**
     * c와 같은 기억이 살아 있나 — 상담 저장이 "같은 말"로 합치는 기준과 같다(같은 과목 범위·문장·종류·시험 이름·단원·기간, 22번 §6).
     * 되살리기와 백그라운드 정리의 기간 붙임이 이 검사로 겹침을 막는다. exclude(되살릴 행, 함께 보관할 새 행)는 세지 않는다.
     *
     * @param start 검사할 기간(되살리기는 되살린 뒤의 기간, 정리는 붙일 기간)
     */
    static boolean hasSameLive(UserContextMapper mapper, Long userId, UserContext c, LocalDate start, LocalDate end,
                               java.util.Collection<Long> exclude) {
        List<UserContext> live = c.getCourseId() == null
                ? mapper.findActiveAndStaleByUserId(userId, null).stream().filter(e -> e.getCourseId() == null).toList()
                : mapper.findActiveAndStaleByCourse(userId, c.getCourseId());
        String k = key(c.getContent());
        FactKind kind = c.getFactKind();
        Long topic = c.getTopicId();
        return live.stream().anyMatch(e -> !exclude.contains(e.getContextId()) && key(e.getContent()).equals(k)
                && (kind == null || e.getFactKind() == null || e.getFactKind() == kind)
                && (kind != FactKind.EXAM_SCOPE || Objects.equals(key(e.getFactLabel()), key(c.getFactLabel())))
                && (topic == null || e.getTopicId() == null || topic.equals(e.getTopicId()))
                && Objects.equals(e.getScopeStart(), start) && Objects.equals(e.getScopeEnd(), end));
    }

    /** 이력의 이전 상태(살아 있던 행만 바뀐다). */
    static String liveStatus(UserContext c) {
        return c.getStatus() == UserContextStatus.STALE ? "STALE" : "ACTIVE";
    }

    private Integer versionOf(Long userId, Long contextId) {
        if (contextId == null) {
            return null;
        }
        UserContext row = userContextMapper.findByIdAndUserId(contextId, userId);
        return row == null ? null : row.getVersion();
    }

    /** 교체를 이력에 남긴다(22번 §7). old는 바뀌기 전에 읽은 행, 판은 바꾼 직후의 것을 다시 읽는다. */
    private Long logReplaced(Long userId, UserContext old, Long newId, boolean created, String actor,
                             Long sourceMessageId) {
        UserContext next = newId == null ? null : userContextMapper.findByIdAndUserId(newId, userId);
        return record(UserContextChange.builder()
                .userId(userId).contextId(old.getContextId()).newContextId(newId).newCreated(created)
                .action(UserContextChange.REPLACED).actor(actor)
                .prevStatus(liveStatus(old))
                .prevScopeStart(old.getScopeStart()).prevScopeEnd(old.getScopeEnd())
                .newScopeStart(next == null ? null : next.getScopeStart())
                .newScopeEnd(next == null ? null : next.getScopeEnd())
                .contextVersion(versionOf(userId, old.getContextId()))
                .newContextVersion(next == null ? null : next.getVersion())
                .sourceMessageId(sourceMessageId).build());
    }

    private Long record(UserContextChange change) {
        if (changeMapper == null) {
            return null;
        }
        if (change.getReason() != null && change.getReason().length() > 300) {
            change.setReason(change.getReason().substring(0, 300));
        }
        changeMapper.insert(change);
        return change.getChangeId();
    }

    /** 진도·시험 범위는 한 턴에 여러 개가 와도 (과목·종류·시험 이름)마다 마지막 것만 — 한 말 안의 최종 상태다. */
    private static List<AutoSave> lastOfSingleCurrent(List<AutoSave> ops) {
        List<AutoSave> out = new ArrayList<>();
        for (int i = 0; i < ops.size(); i++) {
            AutoSave op = ops.get(i);
            if (op == null) {
                continue;
            }
            // 거두기(문장 없음)는 현재 값이 아니다 — 다른 줄을 가리지도, 가려지지도 않는다.
            if (op.kind() != null && op.kind().singleCurrent() && normalize(op.text()) != null) {
                boolean laterSame = false;
                for (int j = i + 1; j < ops.size(); j++) {
                    AutoSave later = ops.get(j);
                    if (later != null && normalize(later.text()) != null && later.kind() == op.kind()
                            && Objects.equals(later.courseId(), op.courseId())
                            && Objects.equals(label(later.label()), label(op.label()))) {
                        laterSame = true;
                        break;
                    }
                }
                if (laterSame) {
                    continue;
                }
            }
            out.add(op);
        }
        return out;
    }

    private static Long courseOf(AutoSave op, Map<Long, String> titles, Long defaultCourseId) {
        if (op.courseId() != null) {
            return titles.containsKey(op.courseId()) ? op.courseId() : null;
        }
        boolean courseFact = op.kind() == FactKind.PROGRESS || op.kind() == FactKind.EXAM_SCOPE
                || op.kind() == FactKind.DIFFICULTY || op.kind() == FactKind.RESOLVED;
        return courseFact && defaultCourseId != null && titles.containsKey(defaultCourseId) ? defaultCourseId : null;
    }

    private List<UserContext> sameCurrent(Long userId, Long courseId, FactKind kind, String label) {
        return userContextMapper.findActiveAndStaleByCourse(userId, courseId).stream()
                .filter(e -> e.getFactKind() == kind && Objects.equals(e.getFactLabel(), label)).toList();
    }

    /**
     * 새 메시지 사실이 기존 행보다 늦게 한 말인가. 시각은 초 단위라 같을 수 있다 — 메시지끼리는 메시지 번호가 큰 쪽이 늦고,
     * 사용자 수정(USER_EDITED)과 같은 초면 수정이 이긴다(명시적 정정).
     */
    static boolean isLater(LocalDateTime said, Long messageId, UserContext existing) {
        LocalDateTime other = saidAtOf(existing);
        if (said.isAfter(other)) {
            return true;
        }
        if (said.isEqual(other) && existing.getSourceType() != ContextSourceType.USER_EDITED) {
            return messageId != null && existing.getSourceMessageId() != null
                    && messageId > existing.getSourceMessageId();
        }
        return false;
    }

    /** 말한 시각(없으면 갱신·생성 시각). 백그라운드 정리의 교체 검사도 같은 기준을 쓴다. */
    static LocalDateTime saidAtOf(UserContext c) {
        if (c.getSaidAt() != null) {
            return c.getSaidAt();
        }
        return c.getUpdatedAt() != null ? c.getUpdatedAt() : c.getCreatedAt() != null ? c.getCreatedAt() : LocalDateTime.MIN;
    }

    private void lockCourse(Long userId, Long courseId) {
        courseMapper.findByIdAndUserIdForUpdate(courseId, userId);
    }

    /** 학습 이벤트(설계 20번). 기억을 바꾼 트랜잭션 끝에서 그 과목의 기억 이벤트를 다시 맞춘다(과목 잠금 아래). */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.jungwoo.project.memo.learning.events.MemoryEventRecorder memoryEvents;

    void setMemoryEvents(com.jungwoo.project.memo.learning.events.MemoryEventRecorder memoryEvents) {
        this.memoryEvents = memoryEvents;
    }

    /** 기억 변경 이력(22번 §7). 없으면(옛 단위 테스트) 이력 없이 바꾼다. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private UserContextChangeMapper changeMapper;

    void setChangeMapper(UserContextChangeMapper changeMapper) {
        this.changeMapper = changeMapper;
    }

    private void syncEvents(Long userId, Long courseId) {
        if (memoryEvents != null && courseId != null) {
            memoryEvents.syncCourse(userId, courseId);
        }
    }

    private void linkResolution(Long userId, Long difficultyId, Long resolverId) {
        if (memoryEvents != null && difficultyId != null && resolverId != null) {
            memoryEvents.linkResolution(userId, difficultyId, resolverId);
        }
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.jungwoo.project.memo.learning.CourseTopicMapper topicMapper;

    void setTopicMapper(com.jungwoo.project.memo.learning.CourseTopicMapper topicMapper) {
        this.topicMapper = topicMapper;
    }

    /** 그 과목의 살아 있는 단원. 아니면 null. */
    private com.jungwoo.project.memo.learning.domain.CourseTopic topicOf(Long userId, Long courseId, Long topicId) {
        if (topicMapper == null || topicId == null) {
            return null;
        }
        com.jungwoo.project.memo.learning.domain.CourseTopic topic = topicMapper.findByIdAndUserId(topicId, userId);
        if (topic == null || !courseId.equals(topic.getCourseId())
                || topic.getStatus() != com.jungwoo.project.memo.learning.domain.TopicStatus.ACTIVE) {
            return null;
        }
        return topic;
    }

    /** 정규화 본문의 SHA-256(16진수 64자). 길이와 무관하게 잘리지 않는 키다. */
    static String contentKey(String text) {
        try {
            byte[] hash = java.security.MessageDigest.getInstance("SHA-256")
                    .digest(key(text).getBytes(java.nio.charset.StandardCharsets.UTF_8));
            return java.util.HexFormat.of().formatHex(hash);
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String label(String raw) {
        String v = normalize(raw);
        return v == null ? null : v.length() > 40 ? v.substring(0, 40) : v;
    }

    private static String helpLevel(String raw) {
        if (raw == null) {
            return null;
        }
        String v = raw.strip().toUpperCase(Locale.ROOT);
        return "SOLO".equals(v) || "GUIDED".equals(v) ? v : null; // "NONE" 등은 지움
    }

    /** 점검 활동의 자기평가 하나. 같은 대상의 예전 자기평가는 대체한다(이력은 남는다). */
    public record SelfCheck(String label, Long topicId, Long sectionId, String level, String note) {
    }

    @Transactional(isolation = org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    public int saveSelfChecks(Long userId, Long courseId, List<SelfCheck> items) {
        // 사용자 → 과목 순으로 잠근다(트랜잭션의 첫 읽기, 22번 §7) — 같은 과목의 점검이 동시에 와도 뒤 요청이 앞 요청의 새 점검을 보고
        // 대체한다.
        userContextMapper.lockUser(userId);
        if (courseId == null || courseMapper.findByIdAndUserIdForUpdate(courseId, userId) == null
                || !courseTitles(userId).containsKey(courseId)) {
            throw new NotFoundException(ErrorCode.COURSE_NOT_FOUND);
        }
        List<UserContext> previous = userContextMapper.findActiveSelfChecks(userId, courseId);
        int saved = 0;
        for (SelfCheck item : items == null ? List.<SelfCheck>of() : items) {
            String label = normalize(item.label());
            String level = item.level() == null ? null : item.level().trim().toUpperCase(Locale.ROOT);
            if (label == null || level == null || !List.of("KNOW", "UNSURE", "NEW").contains(level)) {
                continue;
            }
            for (UserContext old : previous) {
                boolean sameTarget = item.topicId() != null ? Objects.equals(old.getTopicId(), item.topicId())
                        : item.sectionId() != null ? Objects.equals(old.getSectionId(), item.sectionId())
                        : key(old.getContent()).startsWith(key(label));
                if (sameTarget) {
                    userContextMapper.updateStatusIfIn(old.getContextId(), userId, List.of("ACTIVE", "STALE"),
                            UserContextStatus.SUPERSEDED);
                }
            }
            String words = switch (level) {
                case "KNOW" -> "안다고 답함";
                case "UNSURE" -> "애매하다고 답함";
                default -> "처음 본다고 답함";
            };
            String note = normalize(item.note());
            String content = label + " — " + words + (note == null ? "" : " (" + note + ")");
            userContextMapper.insert(UserContext.builder()
                    .userId(userId).content(cut(content)).contentKey(contentKey(cut(content))).status(UserContextStatus.ACTIVE)
                    .sourceType(ContextSourceType.SELF_CHECK).evidenceType(ContextEvidenceType.SELF_REPORT)
                    .courseId(courseId).topicId(item.topicId()).sectionId(item.sectionId()).selfLevel(level)
                    .confirmedAt(LocalDateTime.now()).build());
            saved++;
        }
        syncEvents(userId, courseId);
        return saved;
    }

    /** 최근에 사용자가 지운 내용. 상담 프롬프트가 "다시 저장하지 않는다"로 싣는다. */
    @Transactional(readOnly = true)
    public List<String> recentlyWithdrawn(Long userId, int limit) {
        return userContextMapper.findWithdrawnByUserId(userId, limit).stream().map(UserContext::getContent).toList();
    }

    // ===== 내부 =====

    private UserContext owned(Long userId, Long contextId) {
        UserContext context = userContextMapper.findByIdAndUserId(contextId, userId);
        if (context == null) {
            throw new NotFoundException(ErrorCode.CONTEXT_NOT_FOUND);
        }
        return context;
    }

    /** 이 기억을 근거(USER_CONTEXT 출처)로 든 열린 계획 초안. 적용된 계획은 대상이 아니다. */
    private List<Long> draftsCiting(Long userId, Long contextId) {
        List<Long> out = new ArrayList<>();
        try {
            for (AiProposal proposal : aiProposalMapper.findOpenPlanDraftsByUserId(userId)) {
                String json = proposal.getPlanProvenanceJson();
                if (json != null && json.matches("(?s).*\"sourceType\"\\s*:\\s*\"USER_CONTEXT\"\\s*,\\s*\"sourceId\"\\s*:\\s*"
                        + contextId + "\\b.*")) {
                    out.add(proposal.getProposalId());
                }
            }
        } catch (Exception e) {
            log.warn("기억 변경의 영향 초안을 찾지 못했다: contextId={}, {}", contextId, e.getClass().getSimpleName());
        }
        return out;
    }

    private Map<Long, String> courseTitles(Long userId) {
        return courseTitles(courseMapper, userId);
    }

    /** 사용자의 과목 이름(진행 중·보관). 기억 변경 이력 화면도 쓴다. */
    static Map<Long, String> courseTitles(CourseMapper courseMapper, Long userId) {
        Map<Long, String> titles = new HashMap<>();
        List<Course> all = new ArrayList<>(courseMapper.findByUserIdAndStatus(userId, "ACTIVE"));
        all.addAll(courseMapper.findByUserIdAndStatus(userId, "ARCHIVED"));
        for (Course course : all) {
            titles.put(course.getCourseId(), course.getTitle());
        }
        return titles;
    }

    static UserContextResponse toResponse(UserContext context, Map<Long, String> titles) {
        return UserContextResponse.builder()
                .contextId(context.getContextId())
                .content(context.getContent())
                .status(context.getStatus())
                .sourceType(context.getSourceType())
                .evidenceType(context.getEvidenceType() == null ? ContextEvidenceType.STATED : context.getEvidenceType())
                .courseId(context.getCourseId())
                .courseTitle(context.getCourseId() == null ? null : titles.get(context.getCourseId()))
                .topicId(context.getTopicId())
                .scopeStart(context.getScopeStart())
                .scopeEnd(context.getScopeEnd())
                .selfLevel(context.getSelfLevel())
                .factKind(context.getFactKind())
                .factLabel(context.getFactLabel())
                .helpLevel(context.getHelpLevel())
                .saidAt(context.getSaidAt())
                .sourceMessageId(context.getSourceMessageId())
                .supersedesContextId(context.getSupersedesContextId())
                .confirmedAt(context.getConfirmedAt())
                .createdAt(context.getCreatedAt())
                .updatedAt(context.getUpdatedAt())
                .build();
    }

    private static String normalize(String raw) {
        if (raw == null) {
            return null;
        }
        String flat = raw.strip().replaceAll("\\s+", " ");
        return flat.isEmpty() ? null : cut(flat);
    }

    private static String cut(String s) {
        return s.length() > MAX_CONTENT_CHARS ? s.substring(0, MAX_CONTENT_CHARS) : s;
    }

    /** 비교용: 공백·문장부호를 빼고 소문자로. */
    public static String key(String s) {
        return s == null ? "" : s.toLowerCase(Locale.ROOT).replaceAll("[\\s\\p{Punct}·…“”‘’]+", "");
    }
}
