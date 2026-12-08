package com.jungwoo.project.memo.ai;

import com.jungwoo.project.memo.ai.domain.AiConversation;
import com.jungwoo.project.memo.execution.ExecutionItemMapper;
import com.jungwoo.project.memo.execution.domain.ExecutionItem;
import com.jungwoo.project.memo.plan.dto.StartSource;
import com.jungwoo.project.memo.plan.generation.PlanResultNormalizer;
import com.jungwoo.project.memo.plan.help.ExecutionWorkspaceService;
import com.jungwoo.project.memo.plan.help.ExecutionWorkspaceService.StudyFocus;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * [지금 같이 하는 항목] — "같이 공부" 작업 공간에서 사용자가 지금 하고 있는 실행 항목 하나를 상담 프롬프트에 싣는다.
 *
 * <p>과목 대화의 턴에는 그 과목의 실행 항목 목록·단원·기억·자료 목록이 이미 실리지만, 그중 <b>지금 어느 항목을 하는 중인지</b>는
 * 화면만 안다. 화면이 턴 요청에 실어 보낸 항목 id(AiMessageRequest.focusExecutionItemId)로 그 항목의 할 일·완료 기준·시작 자료
 * 위치를 한 블록으로 더한다. 이게 없으면 "이 문제 모르겠어"의 "이"가 무엇인지 모델이 되물어야 한다.
 *
 * <p>모델을 부르지 않고 아무것도 쓰지 않는다. 실행 항목 작업 공간과 같은 조회({@link ExecutionWorkspaceService#studyFocus})를
 * 쓴다 — 화면이 보여 주는 완료 기준·시작 자료와 같은 값이다.
 *
 * <p>쓸 수 없는 id는 오류가 아니다. 남의 항목·지운 항목·대화의 프로젝트와 다른 항목이면 블록 없이 진행한다 — 이 블록이 없어도
 * 상담은 계속돼야 한다.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class FocusExecutionItemContext {

    static final String HEADER = "[지금 같이 하는 항목]";

    /** 블록 전체(머리말 포함)의 글자 상한. 넘으면 뒤를 자른다. */
    static final int MAX_CHARS = 600;

    private static final int MAX_ACTION = 120;
    private static final int MAX_DONE = 100;
    private static final int MAX_TOPIC = 30;
    private static final int MAX_FILENAME = 36;
    private static final int MAX_SECTION_TITLE = 36;
    private static final int MAX_LOCATOR = 24;
    private static final int MAX_SOURCE_TASK = 60;

    private final ExecutionItemMapper executionItemMapper;
    private final ExecutionWorkspaceService executionWorkspaceService;

    /** (2026-12-08) 항목에 걸린 관계를 항목 줄에 적는다(설계 23번). 없으면(단위 테스트) 적지 않는다. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.jungwoo.project.memo.relation.ScheduleRelationService scheduleRelationService;

    /**
     * @param focusExecutionItemId 화면이 보낸 항목 id. 없으면 빈 문자열
     * @param now                  이 턴의 "지금"(사용자 시간대). 예정 시간이 지난 항목인지 표시하는 데만 쓴다. null이면 표시하지 않는다
     * @return 블록 문자열(줄바꿈으로 끝난다). 실을 수 없으면 빈 문자열
     */
    public String block(AiConversation conversation, Long userId, Long focusExecutionItemId, LocalDateTime now) {
        if (focusExecutionItemId == null) {
            return "";
        }
        try {
            // 소유 확인은 조회 조건(user_id)이 한다. 남의 항목과 지운 항목은 여기서 없는 것으로 나온다.
            ExecutionItem item = executionItemMapper.findByIdAndUserId(focusExecutionItemId, userId);
            if (item == null) {
                log.debug("같이 하는 항목 블록 생략: 사용자의 항목이 아니거나 없다. userId={}, executionItemId={}",
                        userId, focusExecutionItemId);
                return "";
            }
            Long conversationCourseId = conversation.getCourseId();
            if (conversationCourseId != null && !conversationCourseId.equals(item.getCourseId())) {
                // 과목 대화에 다른 과목(또는 프로젝트 없는) 항목을 섞지 않는다 — 그 대화의 나머지 컨텍스트는 전부 그 과목 것이다.
                log.debug("같이 하는 항목 블록 생략: 대화의 프로젝트와 다르다. conversationCourseId={}, itemCourseId={}",
                        conversationCourseId, item.getCourseId());
                return "";
            }
            StudyFocus focus = null;
            try {
                focus = executionWorkspaceService.studyFocus(userId, item);
            } catch (RuntimeException e) {
                // 완료 기준·자료 위치를 못 읽어도 어느 항목인지는 알릴 수 있다.
                log.warn("같이 하는 항목의 완료 기준·시작 자료 조회 실패 — 항목 줄만 싣는다. executionItemId={}, {}",
                        focusExecutionItemId, e.getClass().getSimpleName());
            }
            String relationNote = AiWorkspaceContextBuilder.relationNotes(scheduleRelationService, userId,
                    List.of(item), now).get(item.getExecutionItemId());
            return render(item, focus, conversationCourseId == null, now, relationNote);
        } catch (RuntimeException e) {
            log.warn("같이 하는 항목 블록 생략: userId={}, executionItemId={}, {}", userId, focusExecutionItemId,
                    e.getClass().getSimpleName());
            return "";
        }
    }

    /**
     * @param showProject 프로젝트에 묶이지 않은 대화면 항목 줄에 프로젝트 이름을 붙인다(과목 대화에서는 이미 아는 값이다)
     */
    static String render(ExecutionItem item, StudyFocus focus, boolean showProject, LocalDateTime now) {
        return render(item, focus, showProject, now, null);
    }

    /** @param relationNote (2026-12-08) 이 항목에 걸린 관계 한 줄. 없으면 null */
    static String render(ExecutionItem item, StudyFocus focus, boolean showProject, LocalDateTime now,
                         String relationNote) {
        StringBuilder sb = new StringBuilder(HEADER)
                .append(" 사용자가 지금 이 항목을 하면서 묻고 있다. 질문에 \"이 문제\"·\"여기\" 같은 말이 있으면 이 항목의 자료 위치를 먼저 떠올린다. ")
                .append("항목의 범위·시간을 바꾸자는 말이 없으면 계획 변경을 제안하지 않는다.\n");

        // 항목 줄은 다른 블록과 같은 모양이다 — 같은 #번호가 [프로젝트]·[오늘 실행 상태]의 목록에도 있다.
        Map<Long, String> projectTitles = showProject && focus != null && focus.courseTitle() != null
                && item.getCourseId() != null ? Map.of(item.getCourseId(), focus.courseTitle()) : null;
        sb.append(AiWorkspaceContextBuilder.renderExecutionLine(item, projectTitles, now, relationNote));

        // 저장된 설명은 "행동 · 완료: 기준"이다. 할 일과 완료 기준을 나눠 적는다(화면의 표시와 같다).
        String[] split = PlanResultNormalizer.splitDoneCriteria(item.getDescription(), null);
        String action = oneLine(split[0]);
        String done = oneLine(focus != null && focus.doneCriteria() != null ? focus.doneCriteria() : split[1]);
        if (action != null && action.startsWith("완료:")) {
            // 행동 없이 완료 기준만 저장된 설명("완료: …")
            done = done != null ? done : oneLine(action.substring(3));
            action = null;
        }
        if (action != null && !Objects.equals(action, done)) {
            sb.append("할 일: ").append(cut(action, MAX_ACTION)).append('\n');
        }
        if (done != null) {
            sb.append("완료 기준: ").append(cut(done, MAX_DONE)).append('\n');
        }
        if (focus != null) {
            String topic = oneLine(focus.topicTitle());
            if (topic != null) {
                sb.append("단원: ").append(cut(topic, MAX_TOPIC)).append('\n');
            }
            sb.append("시작 자료: ").append(startSourceLine(focus.startSource())).append('\n');
        }
        return truncate(sb.toString());
    }

    /** 시작 자료 한 줄. 파일·구간·위치가 먼저고 자료의 할 일이 뒤다 — 상한에 걸리면 뒤가 잘린다. */
    private static String startSourceLine(StartSource source) {
        if (source == null) {
            return "계획이 인용한 자료 구간 없음";
        }
        List<String> parts = new ArrayList<>();
        add(parts, cut(oneLine(source.filename()), MAX_FILENAME));
        add(parts, cut(oneLine(source.sectionTitle()), MAX_SECTION_TITLE));
        add(parts, cut(oneLine(source.locator()), MAX_LOCATOR));
        if (source.page() != null) {
            parts.add("PDF " + source.page() + "쪽");
        }
        String task = cut(oneLine(source.task()), MAX_SOURCE_TASK);
        if (task != null) {
            parts.add("자료의 할 일: " + task);
        }
        String line = parts.isEmpty() ? "위치 정보 없음" : String.join(" · ", parts);
        // 지워졌거나 바뀐 자료의 위치를 지금도 맞는 것처럼 말하지 않게 상태를 밝힌다.
        if ("DELETED".equals(source.state())) {
            return line + " (이 자료는 지워졌다)";
        }
        if ("CHANGED".equals(source.state())) {
            return line + " (계획을 만든 뒤 파일이 바뀌었다 — 위치가 달라졌을 수 있다)";
        }
        return line;
    }

    private static void add(List<String> parts, String value) {
        if (value != null) {
            parts.add(value);
        }
    }

    /** 줄바꿈·연속 공백을 한 칸으로. 비면 null — 한 값이 블록의 줄 구조를 깨지 않게 한다. */
    private static String oneLine(String value) {
        if (value == null) {
            return null;
        }
        String text = value.replaceAll("\\s+", " ").trim();
        return text.isEmpty() ? null : text;
    }

    private static String cut(String value, int max) {
        return value == null || value.length() <= max ? value : value.substring(0, max - 1) + "…";
    }

    /** 상한을 넘으면 뒤를 자르고 잘린 사실을 남긴다. */
    private static String truncate(String block) {
        if (block.length() <= MAX_CHARS) {
            return block;
        }
        String tail = "…(이하 생략)\n";
        return block.substring(0, MAX_CHARS - tail.length()) + tail;
    }
}
