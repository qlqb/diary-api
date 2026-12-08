package com.jungwoo.project.memo.ai;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** 연달아 묻기만 하는 상담을 끊는 [질문 흐름] 블록. */
class QuestionStreakTest {

    @Test
    void 끝에서부터_이어진_질문_턴만_센다() {
        assertThat(AiConversationService.trailingQuestionStreak(List.of())).isZero();
        assertThat(AiConversationService.trailingQuestionStreak(List.of(true, true, false))).isZero();
        assertThat(AiConversationService.trailingQuestionStreak(List.of(true, false, true, true))).isEqualTo(2);
        assertThat(AiConversationService.trailingQuestionStreak(List.of(true, true, true))).isEqualTo(3);
    }

    @Test
    void 질문이_한_번뿐이면_블록을_붙이지_않는다() {
        assertThat(AiConversationService.questionStreakBlock(0)).isEmpty();
        assertThat(AiConversationService.questionStreakBlock(1)).isEmpty();
    }

    @Test
    void 두_턴_연속_물었으면_이번_턴은_묻지_않게_한다() {
        String block = AiConversationService.questionStreakBlock(2);
        assertThat(block).contains("[질문 흐름]").contains("직전 2턴").contains("question은 null");
    }
}
