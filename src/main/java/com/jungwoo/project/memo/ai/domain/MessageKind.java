package com.jungwoo.project.memo.ai.domain;

/**
 * USER 메시지에 사용자가 직접 쓴 글이 있는가(ai_messages.message_kind).
 *
 * <p>버튼만 눌러 서버가 자리표시 문구를 넣은 메시지는 대화 기록에는 남지만 "사용자가 말한 것"이 아니다. 내용을 문자열로
 * 비교해 거르지 않도록 저장하는 순간에 구분해 둔다. 이 열이 생기기 전의 행과 ASSISTANT 메시지는 null(미분류)이다 —
 * 판정은 {@link com.jungwoo.project.memo.ai.ConversationMessages}가 한다.
 */
public enum MessageKind {
    /** 사용자가 글을 입력했다(버튼과 함께 보낸 글도 포함). */
    USER_TEXT,
    /** 버튼·가져오기 같은 동작만 있었고 내용은 서버가 적은 자리표시 문구다. */
    ACTION_ONLY
}
