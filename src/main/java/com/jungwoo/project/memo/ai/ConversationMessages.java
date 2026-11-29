package com.jungwoo.project.memo.ai;

import com.jungwoo.project.memo.ai.domain.AiMessage;
import com.jungwoo.project.memo.ai.domain.MessageKind;
import com.jungwoo.project.memo.ai.domain.MessageRole;
import com.jungwoo.project.memo.ai.domain.MessageStatus;

import java.util.Objects;
import java.util.Set;

/**
 * 상담 메시지 중 무엇이 "대화 내용"인가를 한 곳에서 정한다.
 *
 * <p>계획 생성기에 넘기는 사용자 발언 목록과 상담 기록은 같은 기준을 써야 한다. 기준이 갈리면 한쪽에는 버튼 자리표시
 * 문구나 전송에 실패한 메시지가 섞이고, 그만큼 실제 발언이 밀려난다(2026-11-18: 최근 발언 8칸 중 5칸이 그런 줄이라
 * "JSTL부터 역순으로"가 빠진 채 초안이 만들어졌다).
 *
 * <ul>
 *   <li>내용으로 치는 것은 끝까지 처리된(COMPLETED) 메시지와, 지금 처리 중인 이번 요청 메시지뿐이다. 실패한 메시지(FAILED)와
 *       다른 요청이 아직 처리 중인 메시지(PROCESSING)는 화면에서도 전달되지 않은 말이다.</li>
 *   <li>사용자 발언은 사용자가 직접 쓴 글만이다. 버튼만 누른 메시지(ACTION_ONLY)는 아니다.</li>
 *   <li>종류를 저장하기 전의 행(kind=null)은 서버가 쓰던 자리표시 문구와 정확히 같을 때만 버튼 메시지로 본다. 이 문자열 비교는
 *       옛 행에만 쓴다 — 새 행은 저장할 때 정해진 종류를 따른다.</li>
 * </ul>
 */
public final class ConversationMessages {

    /** OFFER(CREATE_PROPOSAL) 버튼만 눌렀을 때 서버가 적는 내용. */
    public static final String CREATE_PROPOSAL_PLACEHOLDER = "(계획 초안 생성 요청)";
    /** OFFER(CREATE_PERIOD_PLAN) 버튼만 눌렀을 때 서버가 적는 내용. */
    public static final String CREATE_PERIOD_PLAN_PLACEHOLDER = "(기간 계획 초안 생성 요청)";
    /** 근무표·시간표 이미지에서 일정을 가져온 턴에 서버가 적는 내용. */
    public static final String SCHEDULE_IMPORT_PLACEHOLDER = "근무표 이미지에서 일정을 가져왔습니다.";

    private static final Set<String> LEGACY_PLACEHOLDERS = Set.of(
            CREATE_PROPOSAL_PLACEHOLDER, CREATE_PERIOD_PLAN_PLACEHOLDER, SCHEDULE_IMPORT_PLACEHOLDER);

    /** 종류가 없는 옛 행을 버튼 메시지로 보는 자리표시 문구(조회 쪽이 같은 기준으로 세도록 내어 준다). */
    public static Set<String> legacyPlaceholders() {
        return LEGACY_PLACEHOLDERS;
    }

    private ConversationMessages() {
    }

    /**
     * 대화 기록에 실을 메시지인가(발화자 무관).
     *
     * @param currentRequestMessageId 지금 처리 중인 이번 요청 메시지. 없으면 null
     */
    public static boolean delivered(AiMessage message, Long currentRequestMessageId) {
        if (message == null || message.getContent() == null || message.getContent().isBlank()) {
            return false;
        }
        if (message.getStatus() == MessageStatus.COMPLETED) {
            return true;
        }
        return message.getStatus() == MessageStatus.PROCESSING && currentRequestMessageId != null
                && Objects.equals(message.getMessageId(), currentRequestMessageId);
    }

    /** 버튼·가져오기처럼 사용자가 글을 쓰지 않은 USER 메시지인가. */
    public static boolean actionOnly(AiMessage message) {
        if (message == null || message.getRole() != MessageRole.USER) {
            return false;
        }
        if (message.getMessageKind() != null) {
            return message.getMessageKind() == MessageKind.ACTION_ONLY;
        }
        return message.getContent() != null && LEGACY_PLACEHOLDERS.contains(message.getContent().strip());
    }

    /** 사용자가 직접 한 말인가 — 계획 생성기의 [사용자 지시]에 넣을 수 있는 발언. */
    public static boolean spokenByUser(AiMessage message, Long currentRequestMessageId) {
        return message != null && message.getRole() == MessageRole.USER
                && delivered(message, currentRequestMessageId) && !actionOnly(message);
    }

    /**
     * [상담 기록]에 실을 메시지인가. AI 답변은 전달된 것 전부, 사용자 메시지는 직접 한 말만 — 버튼 자리표시 문구는 대화가
     * 아니고 예산만 쓴다.
     */
    public static boolean inTranscript(AiMessage message, Long currentRequestMessageId) {
        if (message == null) {
            return false;
        }
        return message.getRole() == MessageRole.USER
                ? spokenByUser(message, currentRequestMessageId)
                : delivered(message, currentRequestMessageId);
    }
}
