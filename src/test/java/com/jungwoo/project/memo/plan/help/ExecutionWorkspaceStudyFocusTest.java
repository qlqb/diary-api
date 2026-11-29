package com.jungwoo.project.memo.plan.help;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.jungwoo.project.memo.ai.AiProposalMapper;
import com.jungwoo.project.memo.ai.domain.AiProposal;
import com.jungwoo.project.memo.ai.domain.AiProposalItem;
import com.jungwoo.project.memo.course.CourseMapper;
import com.jungwoo.project.memo.course.domain.Course;
import com.jungwoo.project.memo.execution.ExecutionItemMapper;
import com.jungwoo.project.memo.execution.ExecutionRecordMapper;
import com.jungwoo.project.memo.execution.domain.ExecutionItem;
import com.jungwoo.project.memo.learning.CourseTopicMapper;
import com.jungwoo.project.memo.learning.domain.CourseTopic;
import com.jungwoo.project.memo.plan.PlanItemDetailService;
import com.jungwoo.project.memo.plan.StartSourceResolver;
import com.jungwoo.project.memo.plan.dto.StartSource;
import com.jungwoo.project.memo.plan.help.ExecutionWorkspaceService.StudyFocus;
import com.jungwoo.project.memo.plan.provenance.PlanProvenanceCodec;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 상담 턴이 쓰는 가벼운 조회(studyFocus). 작업 공간 화면과 같은 값(완료 기준·단원·시작 자료)을 읽되, 턴마다 부르는 자리라
 * 단계 안내·시작 도움·기록은 건드리지 않는다 — 모델을 부를 수 있는 서비스에 닿지 않는다는 것을 고정한다.
 */
@ExtendWith(MockitoExtension.class)
class ExecutionWorkspaceStudyFocusTest {

    private static final Long USER_ID = 1L;
    private static final Long ITEM_ID = 812L;

    @Mock private ExecutionItemMapper executionItemMapper;
    @Mock private ExecutionRecordMapper executionRecordMapper;
    @Mock private PlanItemDetailService detailService;
    @Mock private StartHelpService startHelpService;
    @Mock private StartSourceResolver startSourceResolver;
    @Mock private AiProposalMapper aiProposalMapper;
    @Mock private PlanProvenanceCodec provenanceCodec;
    @Mock private CourseMapper courseMapper;
    @Mock private CourseTopicMapper topicMapper;

    private ExecutionWorkspaceService service;

    @BeforeEach
    void setUp() {
        service = new ExecutionWorkspaceService(executionItemMapper, executionRecordMapper, detailService, startHelpService,
                startSourceResolver, aiProposalMapper, provenanceCodec, courseMapper, topicMapper, new ObjectMapper());
    }

    @Test
    void 계획에서_온_항목이면_완료_기준과_시작_자료를_읽고_안내_도움_기록은_읽지_않는다() {
        ExecutionItem item = ExecutionItem.builder().executionItemId(ITEM_ID).userId(USER_ID).courseId(10L).topicId(77L)
                .title("스택 연습문제").build();
        AiProposalItem origin = AiProposalItem.builder().proposalItemId(300L).proposalId(40L).userId(USER_ID)
                .originalPayload("{\"title\":\"스택 연습문제\",\"doneCriteria\":\"원래 기준\"}")
                .editedPayload("{\"title\":\"스택 연습문제\",\"doneCriteria\":\"5문제 중 4문제 이상 설명 가능\"}")
                .evidenceJson("{\"refIds\":[\"s1\"]}").build();
        StartSource start = new StartSource(31L, 7L, "자료구조_3장.pdf", "application/pdf", "3.2 스택의 구현", "p.41~48",
                "연습문제 3.1~3.5 풀이", 41, "AVAILABLE");
        when(detailService.originOf(USER_ID, ITEM_ID)).thenReturn(origin);
        when(aiProposalMapper.findByIdAndUserId(40L, USER_ID)).thenReturn(AiProposal.builder().proposalId(40L).build());
        when(startSourceResolver.resolve(eq(USER_ID), any(), any())).thenReturn(start);
        when(courseMapper.findByIdAndUserId(10L, USER_ID)).thenReturn(Course.builder().courseId(10L).title("자료구조").build());
        when(topicMapper.findByIdAndUserId(77L, USER_ID)).thenReturn(CourseTopic.builder().topicId(77L).title("3장 스택").build());

        StudyFocus focus = service.studyFocus(USER_ID, item);

        // 사용자가 초안에서 고친 값(editedPayload)이 우선이다 — 작업 공간 화면과 같다.
        assertThat(focus.doneCriteria()).isEqualTo("5문제 중 4문제 이상 설명 가능");
        assertThat(focus.courseTitle()).isEqualTo("자료구조");
        assertThat(focus.topicTitle()).isEqualTo("3장 스택");
        assertThat(focus.startSource()).isSameAs(start);
        // 단계 안내(없으면 모델로 만들 수 있는 경로)·시작 도움·기록에는 닿지 않는다.
        verify(detailService, never()).forExecutionItem(any(), any(), anyBoolean());
        verifyNoInteractions(startHelpService, executionRecordMapper, executionItemMapper);
    }

    @Test
    void 직접_만든_항목이면_완료_기준과_시작_자료가_없다() {
        ExecutionItem item = ExecutionItem.builder().executionItemId(ITEM_ID).userId(USER_ID).title("단어 외우기").build();
        when(detailService.originOf(USER_ID, ITEM_ID)).thenReturn(null);

        StudyFocus focus = service.studyFocus(USER_ID, item);

        assertThat(focus.doneCriteria()).isNull();
        assertThat(focus.startSource()).isNull();
        assertThat(focus.courseTitle()).isNull();
        assertThat(focus.topicTitle()).isNull();
        verifyNoInteractions(startSourceResolver, aiProposalMapper, courseMapper, topicMapper, startHelpService,
                executionRecordMapper);
    }
}
