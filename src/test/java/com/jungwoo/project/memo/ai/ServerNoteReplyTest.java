package com.jungwoo.project.memo.ai;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * (2026-11-28) 제안 턴에서 모델 답을 버리고 서버 문구로 바꾸던 것을 걷어냈다(대화 2182). 모델 답이 앞, 서버 사실이 뒤다.
 */
class ServerNoteReplyTest {

    @Test
    void 모델_답을_남기고_서버_문구를_뒤에_붙인다() {
        assertThat(AiConversationService.withServerNote("오늘 밤 1시까지 역순으로 잡아 볼게요.",
                "확인 없이 넣은 값이 있어요: 강도."))
                .isEqualTo("오늘 밤 1시까지 역순으로 잡아 볼게요.\n\n확인 없이 넣은 값이 있어요: 강도.");
    }

    @Test
    void 모델_답이_비면_서버_문구만_서버_문구가_비면_모델_답만() {
        assertThat(AiConversationService.withServerNote("  ", "후보 2건을 만들었어요.")).isEqualTo("후보 2건을 만들었어요.");
        assertThat(AiConversationService.withServerNote("좋아요, 만들어 볼게요.", "")).isEqualTo("좋아요, 만들어 볼게요.");
    }
}
