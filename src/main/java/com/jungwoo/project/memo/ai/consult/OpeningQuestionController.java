package com.jungwoo.project.memo.ai.consult;

import com.jungwoo.project.memo.common.security.UserPrincipal;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/** 계획 상담 첫머리 질문. 읽기만 하고 AI를 부르지 않는다. */
@RestController
@RequiredArgsConstructor
public class OpeningQuestionController {

    private final OpeningQuestionService openingQuestionService;

    @GetMapping("/api/ai/consult/opening-questions")
    public List<OpeningQuestion> openingQuestions(@AuthenticationPrincipal UserPrincipal principal) {
        return openingQuestionService.questions(principal.getUserId());
    }
}
