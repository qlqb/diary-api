package com.jungwoo.project.memo.ai;

import com.jungwoo.project.memo.ai.domain.AiConversation;
import com.jungwoo.project.memo.ai.domain.AiProposalTargetScope;
import com.jungwoo.project.memo.execution.ExecutionItemMapper;
import com.jungwoo.project.memo.execution.domain.ExecutionItem;
import com.jungwoo.project.memo.execution.domain.ExecutionPriority;
import com.jungwoo.project.memo.execution.domain.ExecutionStatus;
import com.jungwoo.project.memo.execution.domain.PlacementType;
import com.jungwoo.project.memo.plan.dto.StartSource;
import com.jungwoo.project.memo.plan.help.ExecutionWorkspaceService;
import com.jungwoo.project.memo.plan.help.ExecutionWorkspaceService.StudyFocus;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDate;
import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * [지금 같이 하는 항목] 블록의 계약. 화면이 보낸 항목 id는 믿지 않는다 — 요청한 사용자의 항목이고 대화의 프로젝트와 맞을 때만
 * 싣고, 아니면 오류 없이 블록이 없다.
 */
@ExtendWith(MockitoExtension.class)
class FocusExecutionItemContextTest {

    private static final Long USER_ID = 1L;
    private static final Long OTHER_USER_ID = 2L;
    private static final Long COURSE_ID = 10L;
    private static final Long ITEM_ID = 812L;
    private static final LocalDate TODAY = LocalDate.of(2026, 11, 29);
    private static final LocalDateTime NOW = TODAY.atTime(14, 20);

    @Mock
    private ExecutionItemMapper executionItemMapper;

    @Mock
    private ExecutionWorkspaceService executionWorkspaceService;

    @InjectMocks
    private FocusExecutionItemContext context;

    @Test
    void 정상이면_제목_할_일_완료_기준_자료_위치가_블록에_들어간다() {
        ExecutionItem item = item(COURSE_ID);
        when(executionItemMapper.findByIdAndUserId(ITEM_ID, USER_ID)).thenReturn(item);
        when(executionWorkspaceService.studyFocus(USER_ID, item)).thenReturn(new StudyFocus(
                "5문제 중 4문제 이상 풀이를 설명할 수 있음", "자료구조", "3장 스택",
                source("AVAILABLE", 41)));

        String block = context.block(courseConversation(COURSE_ID), USER_ID, ITEM_ID, NOW);

        assertThat(block).startsWith("[지금 같이 하는 항목] ");
        // 항목 줄은 다른 블록과 같은 모양이다(#번호·날짜·시각·제목·상태).
        assertThat(block).contains("- #812 2026-11-29 14:00~15:00 자료구조 · 스택 연습문제 풀이 [PLANNED, MUST, 60분]");
        // 설명의 "· 완료: …" 꼬리는 할 일에서 떼고, 완료 기준은 계획이 정한 값으로 한 번만 적는다.
        assertThat(block).contains("할 일: 연습문제 3.1~3.5를 풀고 틀린 문제에 표시\n");
        assertThat(block).contains("완료 기준: 5문제 중 4문제 이상 풀이를 설명할 수 있음\n");
        assertThat(block).doesNotContain("완료: 5문제 중 4문제");
        assertThat(block).contains("단원: 3장 스택\n");
        assertThat(block).contains(
                "시작 자료: 자료구조_3장.pdf · 3.2 스택의 구현 · p.41~48 · PDF 41쪽 · 자료의 할 일: 연습문제 3.1~3.5 풀이\n");
        // 과목 대화에서는 프로젝트 이름을 다시 적지 않는다.
        assertThat(block).doesNotContain("프로젝트:");
        assertThat(block.length()).isLessThanOrEqualTo(FocusExecutionItemContext.MAX_CHARS);
    }

    @Test
    void 다른_사용자의_항목이면_블록이_없다() {
        // 항목 812는 USER_ID의 것이다. 조회가 user_id로 걸러 다른 사용자에게는 없는 행이다.
        when(executionItemMapper.findByIdAndUserId(ITEM_ID, OTHER_USER_ID)).thenReturn(null);

        String block = context.block(courseConversation(COURSE_ID), OTHER_USER_ID, ITEM_ID, NOW);

        assertThat(block).isEmpty();
        verifyNoInteractions(executionWorkspaceService);
    }

    @Test
    void 대화의_과목과_항목의_과목이_다르면_블록이_없다() {
        when(executionItemMapper.findByIdAndUserId(ITEM_ID, USER_ID)).thenReturn(item(99L));

        String block = context.block(courseConversation(COURSE_ID), USER_ID, ITEM_ID, NOW);

        assertThat(block).isEmpty();
        verifyNoInteractions(executionWorkspaceService);
    }

    @Test
    void 과목_대화에_프로젝트_없는_항목이면_블록이_없다() {
        when(executionItemMapper.findByIdAndUserId(ITEM_ID, USER_ID)).thenReturn(item(null));

        assertThat(context.block(courseConversation(COURSE_ID), USER_ID, ITEM_ID, NOW)).isEmpty();
        verifyNoInteractions(executionWorkspaceService);
    }

    @Test
    void id가_없으면_블록이_없고_아무것도_조회하지_않는다() {
        String block = context.block(courseConversation(COURSE_ID), USER_ID, null, NOW);

        assertThat(block).isEmpty();
        verifyNoInteractions(executionItemMapper, executionWorkspaceService);
    }

    @Test
    void 프로젝트에_묶이지_않은_대화면_내_항목을_싣고_프로젝트_이름을_붙인다() {
        ExecutionItem item = item(COURSE_ID);
        when(executionItemMapper.findByIdAndUserId(ITEM_ID, USER_ID)).thenReturn(item);
        when(executionWorkspaceService.studyFocus(USER_ID, item)).thenReturn(new StudyFocus(
                null, "자료구조", null, null));

        String block = context.block(courseConversation(null), USER_ID, ITEM_ID, NOW);

        assertThat(block).contains("[PLANNED, MUST, 60분, 프로젝트: 자료구조]");
        // 계획이 따로 정한 완료 기준이 없으면 설명의 "완료:" 뒤를 쓴다.
        assertThat(block).contains("완료 기준: 5개 중 4개 이상 풀이 가능\n");
        assertThat(block).contains("시작 자료: 계획이 인용한 자료 구간 없음\n");
        assertThat(block).doesNotContain("단원:");
    }

    @Test
    void 자료가_지워졌거나_바뀌었으면_그_사실을_적는다() {
        ExecutionItem item = item(COURSE_ID);
        when(executionItemMapper.findByIdAndUserId(ITEM_ID, USER_ID)).thenReturn(item);
        when(executionWorkspaceService.studyFocus(USER_ID, item))
                .thenReturn(new StudyFocus(null, "자료구조", null, source("DELETED", null)))
                .thenReturn(new StudyFocus(null, "자료구조", null, source("CHANGED", null)));

        String deleted = context.block(courseConversation(COURSE_ID), USER_ID, ITEM_ID, NOW);
        String changed = context.block(courseConversation(COURSE_ID), USER_ID, ITEM_ID, NOW);

        assertThat(deleted).contains("(이 자료는 지워졌다)").doesNotContain("PDF ");
        assertThat(changed).contains("(계획을 만든 뒤 파일이 바뀌었다 — 위치가 달라졌을 수 있다)").doesNotContain("PDF ");
    }

    @Test
    void 완료_기준과_자료를_읽지_못해도_예외_없이_항목_줄은_싣는다() {
        when(executionItemMapper.findByIdAndUserId(ITEM_ID, USER_ID)).thenReturn(item(COURSE_ID));
        when(executionWorkspaceService.studyFocus(any(), any())).thenThrow(new IllegalStateException("조회 실패"));

        String block = context.block(courseConversation(COURSE_ID), USER_ID, ITEM_ID, NOW);

        assertThat(block).contains("- #812 ").contains("할 일: 연습문제 3.1~3.5를 풀고 틀린 문제에 표시");
        assertThat(block).doesNotContain("시작 자료:");
    }

    @Test
    void 항목_조회가_실패하면_예외_없이_블록이_없다() {
        when(executionItemMapper.findByIdAndUserId(any(), any())).thenThrow(new IllegalStateException("DB"));

        assertThat(context.block(courseConversation(COURSE_ID), USER_ID, ITEM_ID, NOW)).isEmpty();
    }

    @Test
    void 긴_값은_잘라_블록_전체가_상한을_넘지_않는다() {
        ExecutionItem item = item(COURSE_ID);
        item.setDescription("가".repeat(900) + " · 완료: " + "나".repeat(400));
        when(executionItemMapper.findByIdAndUserId(ITEM_ID, USER_ID)).thenReturn(item);
        when(executionWorkspaceService.studyFocus(USER_ID, item)).thenReturn(new StudyFocus(
                "다".repeat(500), "자료구조", "라".repeat(200),
                new StartSource(31L, 7L, "마".repeat(200) + ".pdf", "application/pdf", "바".repeat(200),
                        "p.41~48", "사".repeat(500), 41, "AVAILABLE")));

        String block = context.block(courseConversation(COURSE_ID), USER_ID, ITEM_ID, NOW);

        assertThat(block.length()).isLessThanOrEqualTo(FocusExecutionItemContext.MAX_CHARS);
        assertThat(block).contains("- #812 ").contains("시작 자료: ").endsWith("\n");
    }

    // ===== 픽스처 =====

    private AiConversation courseConversation(Long courseId) {
        return AiConversation.builder().conversationId(5L).userId(USER_ID)
                .scope(courseId == null ? AiProposalTargetScope.TODAY : AiProposalTargetScope.PLAN)
                .courseId(courseId).build();
    }

    private ExecutionItem item(Long courseId) {
        return ExecutionItem.builder()
                .executionItemId(ITEM_ID).userId(USER_ID).courseId(courseId).topicId(77L)
                .title("자료구조 · 스택 연습문제 풀이")
                .description("연습문제 3.1~3.5를 풀고 틀린 문제에 표시 · 완료: 5개 중 4개 이상 풀이 가능")
                .placementType(PlacementType.TIME_FIXED)
                .scheduledDate(TODAY)
                .scheduledStartAt(TODAY.atTime(14, 0))
                .scheduledEndAt(TODAY.atTime(15, 0))
                .expectedMinutes(60)
                .status(ExecutionStatus.PLANNED)
                .priority(ExecutionPriority.MUST)
                .build();
    }

    private StartSource source(String state, Integer page) {
        return new StartSource(31L, 7L, "자료구조_3장.pdf", "application/pdf", "3.2 스택의 구현", "p.41~48",
                "연습문제 3.1~3.5 풀이", page, state);
    }
}
