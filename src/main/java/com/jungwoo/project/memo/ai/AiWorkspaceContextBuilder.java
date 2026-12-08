package com.jungwoo.project.memo.ai;

import com.jungwoo.project.memo.ai.domain.AiConversation;
import com.jungwoo.project.memo.ai.domain.AiProposalTargetScope;
import com.jungwoo.project.memo.ai.dto.RequestedAction;
import com.jungwoo.project.memo.course.CourseService;
import com.jungwoo.project.memo.course.CourseNoteService;
import com.jungwoo.project.memo.course.domain.Course;
import com.jungwoo.project.memo.course.domain.CourseStatus;
import com.jungwoo.project.memo.course.dto.CourseNoteResponse;
import com.jungwoo.project.memo.execution.ExecutionItemMapper;
import com.jungwoo.project.memo.execution.domain.ExecutionItem;
import com.jungwoo.project.memo.execution.domain.ExecutionStatus;
import com.jungwoo.project.memo.execution.domain.PlacementType;
import com.jungwoo.project.memo.learning.TopicService;
import com.jungwoo.project.memo.learning.dto.TopicResponse;
import com.jungwoo.project.memo.material.CourseMaterialMapper;
import com.jungwoo.project.memo.material.MaterialLinkMapper;
import com.jungwoo.project.memo.material.domain.CourseMaterial;
import com.jungwoo.project.memo.material.domain.ExtractionStatus;
import com.jungwoo.project.memo.material.domain.MaterialLink;
import com.jungwoo.project.memo.material.domain.MaterialType;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.LocalDateTime;
import com.jungwoo.project.memo.course.dto.CourseResponse;
import com.jungwoo.project.memo.routine.RoutineService;
import com.jungwoo.project.memo.routine.dto.RoutineResponse;
import java.time.DayOfWeek;
import java.util.Set;
import com.jungwoo.project.memo.commitment.CommitmentService;
import com.jungwoo.project.memo.commitment.domain.Commitment;
import com.jungwoo.project.memo.routine.RoutineOccurrenceService;
import com.jungwoo.project.memo.routine.domain.RoutineOccurrence;
import com.jungwoo.project.memo.scheduling.domain.AvailabilityWindow;
import com.jungwoo.project.memo.scheduling.service.AvailabilityEstimateResult;
import com.jungwoo.project.memo.scheduling.service.AvailabilityEstimateService;
import java.time.Duration;
import java.util.ArrayList;
import com.jungwoo.project.memo.course.domain.CourseNoteCategory;
import java.time.format.DateTimeFormatter;
import java.time.format.TextStyle;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 지금 사용자가 보고 있는 화면의 실제 상태를 상담 프롬프트에 싣는다.
 *
 * 이게 없으면 AI는 "오늘 너무 피곤해, 줄여줘" 같은 말에 근거를 가질 수 없다 — 오늘 무엇이
 * 잡혀 있는지 모른 채 새 계획을 지어내게 된다. ContextSnapshotService가 다루는 "대화 기록 +
 * 장기 컨텍스트"와는 성격이 다른, 지금 이 순간의 데이터 스냅샷이다.
 *
 * 대화의 scope와 courseId에 따라 참고 범위가 달라진다:
 * - 프로젝트 대화(courseId 있음): 그 프로젝트의 자료·학습 상태·관련 실행 + 오늘 실행
 * - TODAY: 오늘 실행 + 다음 3일
 * - EXECUTION: 이번 주(7일) 일정
 * - MIXED: 오늘 실행 + 이번 주 일정 + 프로젝트 한 줄 요약
 *
 * 자료 원문은 별도 색인 없이 추출 텍스트 앞부분만 예산 안에서 그대로 싣는다 — "자료를 올리면
 * 곧바로 AI가 그 내용을 쓸 수 있다"는 것이 자료 분석(topic 구조 확정)보다 먼저다.
 *
 * 실행 항목은 항상 #executionItemId를 앞에 붙여 내려준다 — 모델이 기존 항목을 줄이거나
 * 옮기는 조정 후보(adjustments)를 만들 때 그 id를 그대로 참조해야 하기 때문이다.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class AiWorkspaceContextBuilder {

    private static final DateTimeFormatter DATE_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd");
    private static final DateTimeFormatter TIME_FMT = DateTimeFormatter.ofPattern("HH:mm");

    /** 프로젝트 요약/실행 스냅샷 등 "구조화된 상태" 블록 전체의 상한. */
    @Value("${ai.workspace.max-state-chars:3500}")
    private int maxStateChars = 3500;

    /** 자료 추출 원문 발췌 전체의 상한. 위 상한과 별도로 잡는다. */
    @Value("${ai.workspace.max-material-chars:3000}")
    private int maxMaterialChars = 3000;

    private final CourseService courseService;
    private final CourseNoteService courseNoteService;
    private final TopicService topicService;
    private final CourseMaterialMapper courseMaterialMapper;
    private final MaterialLinkMapper materialLinkMapper;
    private final ExecutionItemMapper executionItemMapper;
    private final RoutineService routineService;
    private final RoutineOccurrenceService routineOccurrenceService;
    private final CommitmentService commitmentService;
    private final AvailabilityEstimateService availabilityEstimateService;
    private final com.jungwoo.project.memo.plan.evidence.ExecutionEvidenceService executionEvidenceService;
    private final com.jungwoo.project.memo.plan.PlanVersionMapper planVersionMapper;
    private final com.jungwoo.project.memo.plan.PlanStrategyCodec planStrategyCodec;
    private final com.jungwoo.project.memo.ai.AiProposalMapper aiProposalMapper;

    /** 프로젝트의 확인된 상태(학습 기억·교재·실제 수업 정정). 단위 테스트처럼 없을 수 있다 — 없으면 블록이 없다. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.jungwoo.project.memo.ai.state.ProjectStateService projectStateService;

    static final int GLOBAL_STATE_COURSES = 3;
    static final int GLOBAL_STATE_LINES = 6;

    /**
     * [이 프로젝트에서 확인된 상태] — 화면 상태 블록의 3,500자 잘림과 따로 싣는 고정 블록(상한은 줄 수로 지킨다). 과목 대화는
     * 그 과목 전체, 계획을 다루는 전역 대화는 기억이 있는 최근 과목 몇 개만 짧게. 실제로 실은 기억 id를 함께 돌려준다 —
     * 장기 컨텍스트에서는 그 id만 뺀다.
     */
    public com.jungwoo.project.memo.ai.state.ProjectStateService.Rendered projectStateBlock(AiConversation conversation, Long userId, RequestedAction requestedAction) {
        if (projectStateService == null) {
            return com.jungwoo.project.memo.ai.state.ProjectStateService.Rendered.EMPTY;
        }
        String header = com.jungwoo.project.memo.ai.state.ProjectStateService.HEADER + "\n";
        if (conversation.getCourseId() != null) {
            com.jungwoo.project.memo.ai.state.ProjectStateService.State state = projectStateService.loadQuietly(userId, conversation.getCourseId());
            com.jungwoo.project.memo.ai.state.ProjectStateService.Rendered rendered = com.jungwoo.project.memo.ai.state.ProjectStateService.render(state, com.jungwoo.project.memo.ai.state.ProjectStateService.MAX_LINES, com.jungwoo.project.memo.ai.state.ProjectStateService.LineMarker.PLAIN);
            return rendered.text().isEmpty() ? com.jungwoo.project.memo.ai.state.ProjectStateService.Rendered.EMPTY
                    : new com.jungwoo.project.memo.ai.state.ProjectStateService.Rendered(header + rendered.text(), rendered.contextIds());
        }
        AiProposalTargetScope scope = conversation.getScope() != null ? conversation.getScope() : AiProposalTargetScope.TODAY;
        boolean planning = requestedAction == RequestedAction.CREATE_PROPOSAL || scope == AiProposalTargetScope.PLAN
                || scope == AiProposalTargetScope.PLANNING || scope == AiProposalTargetScope.MIXED
                || scope == AiProposalTargetScope.EXECUTION;
        if (!planning) {
            return com.jungwoo.project.memo.ai.state.ProjectStateService.Rendered.EMPTY;
        }
        // 기억이 있는 과목만, 가장 최근에 말한 과목부터 — 상한만큼만 읽는다(모든 과목의 상태를 읽고 버리지 않는다).
        List<com.jungwoo.project.memo.ai.state.ProjectStateService.State> states = new ArrayList<>();
        for (Long recentCourseId : projectStateService.recentFactCourseIds(userId, GLOBAL_STATE_COURSES)) {
            com.jungwoo.project.memo.ai.state.ProjectStateService.State state = projectStateService.loadQuietly(userId, recentCourseId);
            if (state != null && !state.facts().isEmpty()
                    && !"ARCHIVED".equals(String.valueOf(state.status()))) {
                states.add(state);
            }
        }
        StringBuilder sb = new StringBuilder();
        List<Long> ids = new ArrayList<>();
        for (com.jungwoo.project.memo.ai.state.ProjectStateService.State state : states.stream().limit(GLOBAL_STATE_COURSES).toList()) {
            com.jungwoo.project.memo.ai.state.ProjectStateService.Rendered rendered = com.jungwoo.project.memo.ai.state.ProjectStateService.render(state, GLOBAL_STATE_LINES, com.jungwoo.project.memo.ai.state.ProjectStateService.LineMarker.PLAIN);
            if (!rendered.text().isEmpty()) {
                sb.append("== ").append(state.courseTitle()).append(" (#").append(state.courseId()).append(")\n")
                        .append(rendered.text());
                ids.addAll(rendered.contextIds());
            }
        }
        return sb.isEmpty() ? com.jungwoo.project.memo.ai.state.ProjectStateService.Rendered.EMPTY : new com.jungwoo.project.memo.ai.state.ProjectStateService.Rendered(header + sb, ids);
    }

    /** 교재 조회 상태(읽기만). 없는 환경(단위 테스트)에서는 싣지 않는다. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.jungwoo.project.memo.course.textbook.web.TextbookLookupMapper textbookLookupMapper;

    /** (2026-12-08) 항목에 걸린 관계(설계 23번)를 항목 줄에 "관계: …"로 적는다. 없으면(단위 테스트) 적지 않는다. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.jungwoo.project.memo.relation.ScheduleRelationService scheduleRelationService;

    /**
     * 학습 항목의 기록 상태를 말로. "기록 없음"은 모른다는 뜻이지 안 배웠다는 뜻이 아니다(실제 수업 진도도 아니다).
     */
    static String progressLabel(com.jungwoo.project.memo.learning.domain.TopicProgressStatus status) {
        if (status == null) {
            return "기록 없음";
        }
        return switch (status) {
            case NOT_STARTED -> "기록 없음";
            case IN_PROGRESS -> "진행 중";
            case LEARNED -> "학습 완료 표시";
            default -> status.name();
        };
    }

    /** [실행 기록] 블록의 글자 상한. 화면 상태 상한과 따로 둔다 — 상태가 길다고 기록이 통째로 잘리지 않게. */
    @Value("${ai.workspace.max-history-chars:1800}")
    private int maxHistoryChars = 1800;

    /**
     * @param now 이 턴의 "지금"(사용자 시간대 기준). 스트리밍 도중 다시 계산하지 않도록
     *            호출부가 이미 확정한 값을 그대로 받는다. 날짜뿐 아니라 시각까지 받는 이유는
     *            "예정 시간이 이미 지난 항목"을 컨텍스트에 표시해야 하기 때문이다 — 이게 없으면
     *            AI는 오전 계획이 밀렸다는 사실을 사용자가 말해줘야만 알 수 있다.
     */
    @Transactional(readOnly = true)
    public String build(AiConversation conversation, Long userId, LocalDateTime now) {
        return build(conversation, userId, now, RequestedAction.AUTO);
    }

    /**
     * @param requestedAction 이 턴의 요청 모드. 상세 여부를 대화의 scope(진입 탭)만으로
     *                        정하지 않기 위해 받는다 — 아래 프로젝트 블록 주석 참고.
     */
    @Transactional(readOnly = true)
    public String build(AiConversation conversation, Long userId, LocalDateTime now,
                        RequestedAction requestedAction) {
        return build(conversation, userId, now, requestedAction, true);
    }

    /**
     * @param includeMaterialExcerpt 프로젝트 대화에 자료 앞부분 발췌를 실을지. 상담 근거 조회(ConsultEvidenceService)가 질문에
     *                               맞는 원문을 따로 싣는 턴은 false — 같은 자료를 두 방식으로 실어 예산을 나눠 쓰지 않는다
     */
    @Transactional(readOnly = true)
    public String build(AiConversation conversation, Long userId, LocalDateTime now,
                        RequestedAction requestedAction, boolean includeMaterialExcerpt) {
        LocalDate today = now.toLocalDate();
        StringBuilder sb = new StringBuilder();
        AiProposalTargetScope scope = conversation.getScope() != null
                ? conversation.getScope() : AiProposalTargetScope.TODAY;
        Long courseId = conversation.getCourseId();
        boolean creatingProposal = requestedAction == RequestedAction.CREATE_PROPOSAL;

        if (courseId != null) {
            // 우선 프로젝트 — 학습 항목까지 자세히.
            appendProjectBlock(sb, userId, courseId, today);
        } else {
            /*
             * 프로젝트가 정해지지 않은 대화에도 활성 프로젝트를 싣는다.
             *
             * 전에는 courseId가 없으면 프로젝트 정보를 통째로 건너뛰었다. 그래서 일정 탭에서
             * "내 프로젝트들 보고 일주일 계획 짜줘"라고 하면 모델이 받는 프로젝트 정보가
             * 0바이트였고, 과목 이름조차 모른 채 "다른 과목/활동 균형 잡기" 같은 일반론을
             * 내놓았다. 계획을 짜라면서 무엇을 계획할지는 안 알려준 셈이다.
             *
             * 상세(학습 항목·평가)는 두 경우에 싣는다. 여러 프로젝트에 걸친 대화(EXECUTION/
             * MIXED)이거나, 어느 탭에서 시작했든 사용자가 초안 생성 버튼을 눌렀을 때
             * (CREATE_PROPOSAL)다. 오늘 탭(TODAY)에서 "피곤해"라고 말할 때 모든 과목의
             * 항목을 실을 이유는 없지만, 같은 대화에서 "이번 주 계획 짜줘"로 생성을 누르면
             * 학습 항목 없이는 모델이 과목명으로 진도를 지어낸다 — 실제로 2주차에
             * "스택/큐/트리"가 나온 재현 대화가 TODAY였다. 계획 품질이 진입 탭에 따라
             * 달라지면 안 된다.
             */
            /*
             * 계획 탭(PLAN)의 전역 상담도 상세다(2026-09-18). "자료구조 3주차 따라잡는 계획 짜 줘"에 학습 항목이 없으면 모델이
             * "3주차에 무엇을 다루나요?"라고 되물어 사용자가 저장된 정보를 다시 설명하게 됐다(실호출 재현). 계획 상담이 학습 항목을
             * 모른 채 진행될 이유가 없다.
             */
            appendProjectsOverviewBlock(sb, userId,
                    creatingProposal
                            || scope == AiProposalTargetScope.EXECUTION
                            || scope == AiProposalTargetScope.MIXED
                            || scope == AiProposalTargetScope.PLAN
                            || scope == AiProposalTargetScope.PLANNING,
                    today);
        }

        // 오늘 상태는 프로젝트 대화에서도 함께 싣는다 — 프로젝트 안에서 "오늘 30분 하고 싶어"라고
        // 말했을 때 오늘 남은 시간을 모른 채 제안하면 안 되기 때문이다.
        if (scope != AiProposalTargetScope.EXECUTION) {
            appendTodayBlock(sb, userId, now);
        }
        if (scope == AiProposalTargetScope.EXECUTION || scope == AiProposalTargetScope.MIXED) {
            appendWeekBlock(sb, userId, today);
        }

        String state = truncate(sb.toString(), maxStateChars);

        /*
         * 계획 상태와 실행 기록은 상태 상한과 따로 싣는다. "지난주 자료구조 많이 못 했어"에 답하려면 상담도 계획 생성과
         * 같은 근거(실행 기록)를 봐야 한다 — 총계 한 줄이 아니라 항목별 경과다.
         */
        String plans = buildPlanStateBlock(userId, today);
        if (!plans.isEmpty()) {
            state = state + "\n" + plans;
        }
        String history = buildHistoryBlock(userId, courseId, today);
        if (!history.isEmpty()) {
            state = state + "\n" + history;
        }

        if (courseId != null && includeMaterialExcerpt) {
            String materials = buildMaterialExcerpt(userId, courseId);
            if (!materials.isEmpty()) {
                state = state + "\n" + materials;
            }
        }
        return state;
    }

    /**
     * [계획 상태] — 오늘을 덮는 확정 계획(목표·전략 요약)과 아직 적용하지 않은 계획 초안. 새 대화에서도 적용된 계획과
     * 열린 초안을 이어 볼 수 있어야 한다.
     */
    String buildPlanStateBlock(Long userId, LocalDate today) {
        try {
            StringBuilder sb = new StringBuilder();
            List<com.jungwoo.project.memo.plan.domain.PlanVersion> plans =
                    com.jungwoo.project.memo.plan.PlanVersionService.latestPerPlanKey(planVersionMapper.findCoveringDate(userId, today));
            for (com.jungwoo.project.memo.plan.domain.PlanVersion plan : plans.stream().limit(3).toList()) {
                sb.append("- 적용된 계획 \"").append(plan.getTitle()).append("\" ").append(plan.getStartDate()).append("~")
                        .append(plan.getEndDate());
                com.jungwoo.project.memo.plan.domain.PlanStrategy strategy = planStrategyCodec.fromJson(plan.getStrategyJson());
                if (strategy != null) {
                    if (strategy.goal() != null) {
                        sb.append(" · 목표: ").append(strategy.goal());
                    }
                    if (strategy.keptDecisions() != null && !strategy.keptDecisions().isEmpty()) {
                        sb.append(" · 유지한 결정: ").append(String.join("; ", strategy.keptDecisions().stream().limit(4).toList()));
                    }
                }
                sb.append('\n');
            }
            com.jungwoo.project.memo.ai.domain.AiProposal open = aiProposalMapper.findLatestOpenPlanProposal(userId);
            if (open != null) {
                sb.append("- 아직 적용하지 않은 계획 초안이 있다(").append(open.getPlanStartDate()).append("~")
                        .append(open.getPlanEndDate()).append(", 계획 화면에서 검토·확정 가능). 같은 기간을 또 만들자고 하기 전에 그것을 언급한다\n");
            }
            if (sb.length() == 0) {
                return "";
            }
            return "[계획 상태]\n" + sb + "\n";
        } catch (Exception e) {
            log.warn("계획 상태 블록 생략: userId={}, {}", userId, e.getClass().getSimpleName());
            return "";
        }
    }

    /**
     * [실행 기록] — 최근 2주의 항목별 경과. 관찰 사실만 싣고 원인을 붙이지 않는다. 프로젝트 대화면 그 프로젝트만,
     * 아니면 전체(상한 안에서 기록·이동·메모가 있는 항목 우선).
     */
    String buildHistoryBlock(Long userId, Long courseId, LocalDate today) {
        try {
            com.jungwoo.project.memo.plan.evidence.ExecutionEvidence evidence = executionEvidenceService.collect(userId,
                    today.minusDays(14), today, courseId == null ? List.of() : List.of(courseId));
            if (evidence.isEmpty()) {
                return "";
            }
            StringBuilder sb = new StringBuilder("[실행 기록] ").append(evidence.from()).append(" ~ ").append(evidence.to())
                    .append(" (관찰 사실이다. 원인은 사용자에게 확인한다. \"실제 시간 미기록\"은 0분이 아니다. ")
                    .append("\"설명·예제를 보고 수행함\"·\"혼자 수행함\"·\"막힌 단계\"는 그 활동 하나에 대한 사용자 진술이다 — ")
                    .append("과목 전체의 숙달·미숙달로 일반화하지 않고, 완료는 단원 이해의 확정이 아니다. 조정은 그 범위의 설명·보충·분량으로 제안한다)\n");
            Map<Long, String> titles = courseService.list(userId, CourseStatus.ACTIVE).stream()
                    .collect(Collectors.toMap(c -> c.getCourseId(), c -> c.getTitle(), (a, b) -> a));
            for (com.jungwoo.project.memo.plan.evidence.ExecutionEvidence.CourseSummary summary : evidence.byCourse().values()) {
                String title = summary.courseId() == null ? "프로젝트 없음"
                        : titles.getOrDefault(summary.courseId(), "프로젝트 #" + summary.courseId());
                sb.append("- ").append(title).append(": ")
                        .append(com.jungwoo.project.memo.plan.evidence.ExecutionEvidenceService.summaryLine(summary)).append('\n');
            }
            List<com.jungwoo.project.memo.plan.evidence.ExecutionEvidence.ItemHistory> items = new java.util.ArrayList<>(evidence.items());
            items.sort(java.util.Comparator.comparingInt((com.jungwoo.project.memo.plan.evidence.ExecutionEvidence.ItemHistory h) ->
                    (h.userNote() != null ? 4 : 0) + (h.recordCount() > 0 ? 3 : 0) + Math.min(3, h.movedCount())
                            + Math.min(2, h.reducedCount())).reversed());
            for (com.jungwoo.project.memo.plan.evidence.ExecutionEvidence.ItemHistory h : items) {
                String line = "- " + com.jungwoo.project.memo.plan.evidence.ExecutionEvidenceService.describe(h) + "\n";
                if (sb.length() + line.length() > maxHistoryChars) {
                    sb.append("- … (나머지는 상한 때문에 생략)\n");
                    break;
                }
                sb.append(line);
            }
            return sb.append('\n').toString();
        } catch (Exception e) {
            log.warn("실행 기록 블록 생략: userId={}, {}", userId, e.getClass().getSimpleName());
            return "";
        }
    }

    // ===== 프로젝트 =====

    /**
     * 한 프로젝트에 실을 학습 항목 줄 수 상한.
     *
     * <p>계획 경로(PlanDraftService)는 한 과목만 다루므로 30줄까지 쓴다. 여기는 활성
     * 프로젝트 전부가 한 예산(maxStateChars)을 나눠 쓴다 — 7과목이면 30줄씩 210줄이라
     * 예산을 혼자 다 먹고 뒤쪽 프로젝트는 이름조차 못 실린다.
     */
    private static final int MAX_TOPIC_LINES_PER_COURSE = 6;

    /** 평가·시험 줄 수 상한. 담당교수·연구실 같은 것은 계획에 영향을 주지 않아 싣지 않는다. */
    private static final int MAX_ASSESSMENT_LINES_PER_COURSE = 3;

    /**
     * 프로젝트 상세(학습 항목·평가)에 쓸 수 있는 길이. 나머지는 오늘·이번 주 블록 몫이다.
     *
     * <p>이 예산을 프로젝트 순서대로 소비하면 앞쪽 프로젝트가 6줄씩 다 쓰고 뒤쪽 프로젝트는
     * 이름만 남는다 — 실제로 활성 7개 중 마지막 자료구조가 그렇게 이름만 실렸고, 모델은
     * 컨텍스트에 없는 "스택/큐/트리"를 일반 지식으로 지어냈다(2주차 진도는 ADT·Big-O였다).
     * 그래서 두 단계로 나눈다: 1차로 모든 프로젝트에 현재 주차와 가장 가까운 항목 1개씩,
     * 2차로 남는 예산을 돌아가며 나눈다({@link #appendProjectsOverviewBlock}).
     */
    private int detailBudgetChars() {
        return Math.max(0, (int) (maxStateChars * 0.7));
    }

    /**
     * 활성 프로젝트 목록. 보관된 프로젝트는 싣지 않는다 — 계획 대상이 아니다.
     *
     * <p>자료 본문도 싣지 않는다. 그건 프로젝트가 하나로 정해진 대화에서만 의미가 있고,
     * 여기서 전부 넣으면 예산을 혼자 다 쓴다.
     *
     * <p><b>학습 항목을 싣는 이유.</b> 전에는 개수만 실었다("학습 항목 0/16 완료"). 그래서
     * 모델은 과목이 있다는 것만 알고 무엇을 할 차례인지는 몰랐고, "핵심 3개(배열·리스트·
     * 스택)" 같은 일반 자료구조 지식을 지어냈다 — 이 강의계획서의 2주차는 ADT·Big-O였다.
     * 계획 경로(PlanDraftService)는 c1be70c부터 이걸 싣고 있었고 대화 경로만 빠져 있었다.
     */
    private void appendProjectsOverviewBlock(StringBuilder sb, Long userId, boolean detailed,
                                             LocalDate today) {
        List<CourseResponse> courses;
        try {
            courses = courseService.list(userId, CourseStatus.ACTIVE);
        } catch (RuntimeException e) {
            log.warn("프로젝트 목록 컨텍스트 생략: userId={}", userId, e);
            return;
        }
        if (courses.isEmpty()) {
            sb.append("[프로젝트] 활성 프로젝트 없음\n\n");
            return;
        }

        sb.append("[프로젝트] 활성 ").append(courses.size()).append("개 (#뒤는 courseId)\n");
        if (!detailed) {
            for (CourseResponse course : courses) {
                appendCourseNameLine(sb, course);
            }
            sb.append('\n');
            return;
        }

        Map<Long, List<RoutineResponse>> routinesByCourse = classSchedulesByCourse(userId);
        List<CourseDetail> details = new ArrayList<>();
        for (CourseResponse course : courses) {
            List<RoutineResponse> routines = routinesByCourse.getOrDefault(course.getCourseId(), List.of());
            LocalDate semesterStart = semesterStartOf(routines);
            Integer currentWeek = weekNumberOf(semesterStart, today);
            details.add(new CourseDetail(
                    course,
                    courseHeadLine(course, routines, semesterStart, currentWeek),
                    courseTopicLines(userId, course.getCourseId(), currentWeek),
                    courseAssessmentLines(userId, course.getCourseId())));
        }

        /*
         * 1차: 모든 프로젝트에 이름·머리줄·가장 가까운 항목 1개. 예산과 무관하게 싣는다 —
         * 모델이 "무엇을 할 차례인지"를 프로젝트마다 하나는 알아야 지어내지 않는다.
         */
        int[] topicAlloc = new int[details.size()];
        int[] assessmentAlloc = new int[details.size()];
        int used = sb.length();
        for (int i = 0; i < details.size(); i++) {
            CourseDetail d = details.get(i);
            used += d.fixedCost();
            if (!d.topics().ordered().isEmpty()) {
                topicAlloc[i] = 1;
                used += d.topics().costOfHeader() + d.topics().costOf(0);
            }
            /*
             * 평가·시험 첫 줄도 1차에 싣는다. 예전에는 학습 항목이 남는 예산을 먼저 다 쓰고 평가는 그 뒤였다 — 과목이 많으면
             * "시험이 언제인가"가 통째로 빠져, 이미 저장된 시험 정보를 사용자에게 되물었다(2026-10-03).
             */
            if (!d.assessments().isEmpty()) {
                assessmentAlloc[i] = 1;
                used += "    평가:\n".length() + 6 + d.assessments().get(0).length() + 1;
            }
        }

        /*
         * 2차: 남은 예산을 돌아가며 나눈다. 한 바퀴에 프로젝트당 항목 1줄씩, 상한 6줄까지.
         * 그다음 평가 줄. 순서대로 채우면 앞쪽이 다 먹으므로 바퀴로 돈다.
         */
        int budget = detailBudgetChars();
        boolean added = true;
        while (added) {
            added = false;
            for (int i = 0; i < details.size(); i++) {
                TopicLines t = details.get(i).topics();
                int next = topicAlloc[i];
                if (next >= Math.min(t.ordered().size(), MAX_TOPIC_LINES_PER_COURSE)) {
                    continue;
                }
                int cost = t.costOf(next);
                if (used + cost > budget) {
                    continue;
                }
                topicAlloc[i] = next + 1;
                used += cost;
                added = true;
            }
        }
        added = true;
        while (added) {
            added = false;
            for (int i = 0; i < details.size(); i++) {
                List<String> a = details.get(i).assessments();
                int next = assessmentAlloc[i];
                if (next >= Math.min(a.size(), MAX_ASSESSMENT_LINES_PER_COURSE)) {
                    continue;
                }
                int cost = (next == 0 ? "    평가:\n".length() : 0) + 6 + a.get(next).length() + 1;
                if (used + cost > budget) {
                    continue;
                }
                assessmentAlloc[i] = next + 1;
                used += cost;
                added = true;
            }
        }

        for (int i = 0; i < details.size(); i++) {
            CourseDetail d = details.get(i);
            appendCourseNameLine(sb, d.course());
            if (d.headLine() != null) {
                sb.append("    ").append(d.headLine()).append('\n');
            }
            d.topics().render(sb, topicAlloc[i]);
            if (assessmentAlloc[i] > 0) {
                sb.append("    평가:\n");
                for (int k = 0; k < assessmentAlloc[i]; k++) {
                    sb.append("      ").append(d.assessments().get(k)).append('\n');
                }
            }
        }
        sb.append('\n');
    }

    private void appendCourseNameLine(StringBuilder sb, CourseResponse course) {
        sb.append("- #").append(course.getCourseId()).append(' ').append(course.getTitle());
        if (course.getGroupLabel() != null) {
            sb.append(" (").append(course.getGroupLabel()).append(')');
        }
        if (course.getTopicCount() > 0) {
            sb.append(" · 학습 항목 ").append(course.getTopicCount()).append("개");
            if (course.getLearnedTopicCount() > 0) {
                sb.append("(완료 ").append(course.getLearnedTopicCount()).append(')');
            }
        } else {
            sb.append(" · 학습 구조 아직 없음");
        }
        sb.append('\n');
    }

    /** 한 프로젝트의 상세 재료. 예산 배분이 끝난 뒤에 한 번에 렌더한다. */
    private record CourseDetail(CourseResponse course, String headLine, TopicLines topics,
                                List<String> assessments) {
        /** 이름 줄과 머리줄은 예산과 무관하게 항상 실린다. 그 길이. */
        int fixedCost() {
            int nameLine = 20 + course.getTitle().length()
                    + (course.getGroupLabel() != null ? course.getGroupLabel().length() + 3 : 0);
            return nameLine + (headLine != null ? headLine.length() + 5 : 0);
        }
    }

    /**
     * 한 프로젝트의 학습 항목 줄들.
     *
     * @param ordered   실을 후보를 "현재 주차와 가까운 순"으로 늘어놓은 것. 1차 배분은 이 첫
     *                  줄을 집는다. 주차를 모르면 트리 순서 그대로다.
     * @param treeIndex ordered의 각 줄이 트리에서 몇 번째였는지. 렌더는 트리 순서로 되돌린다 —
     *                  모델이 읽는 것은 강의 진도 순이어야 한다.
     * @param total     전체 항목 수. "(나머지 N개는 생략)"의 N을 정직하게 세기 위해서다.
     */
    private record TopicLines(List<String> ordered, List<Integer> treeIndex, int total, boolean nearby) {
        static TopicLines empty() {
            return new TopicLines(List.of(), List.of(), 0, false);
        }

        int costOfHeader() {
            return "    학습 항목(이번 주 전후):\n".length() + "      (나머지 99개는 생략)\n".length();
        }

        int costOf(int index) {
            return 6 + ordered.get(index).length() + 1;
        }

        void render(StringBuilder sb, int count) {
            if (count <= 0) {
                return;
            }
            sb.append("    학습 항목").append(nearby ? "(이번 주 전후)" : "(앞에서부터)").append(":\n");
            List<Integer> picked = new ArrayList<>();
            for (int i = 0; i < count; i++) {
                picked.add(i);
            }
            picked.sort(java.util.Comparator.comparingInt(treeIndex::get));
            for (int i : picked) {
                sb.append("      ").append(ordered.get(i)).append('\n');
            }
            int hidden = total - count;
            if (hidden > 0) {
                sb.append("      (나머지 ").append(hidden).append("개는 생략)\n");
            }
        }
    }

    /** 교재·수업 시간·개강일을 한 줄로. 개강일이 있어야 모델이 지금 몇 주차인지 계산할 수 있다. */
    private String courseHeadLine(CourseResponse course, List<RoutineResponse> routines,
                                  LocalDate semesterStart, Integer currentWeek) {
        List<String> parts = new ArrayList<>();
        String textbook = com.jungwoo.project.memo.course.textbook.TextbookFacts.identity(course.getTextbookTitle(),
                course.getTextbookIsbn(), course.getTextbookEdition(), course.getTextbookPublisher(), null,
                course.getTextbookInfoSource());
        if (textbook != null) {
            parts.add("교재 " + textbook);
        }
        for (RoutineResponse routine : routines) {
            parts.add("수업 " + renderWeekdays(routine.daysOfWeek()) + ' '
                    + routine.startTime().format(TIME_FMT) + '~' + routine.endTime().format(TIME_FMT));
        }
        if (semesterStart != null) {
            String weekPart = currentWeek != null ? " (오늘 " + currentWeek + "주차)" : "";
            parts.add("개강 " + semesterStart.format(DATE_FMT) + weekPart);
        }
        return parts.isEmpty() ? null : String.join(" · ", parts);
    }

    /**
     * 학습 항목 후보. 주차를 알면 이번 주 전후([지금-1, 지금+2])만, 모르면 앞에서부터.
     *
     * <p>source_locator에 "2주차"처럼 강의 진도 위치가 붙어 있다. 교재 목차가 아니라 강의
     * 진도라서 이 값이 곧 "언제 배우는가"다. 지금 주차 근처만 실으면 모델이 한참 뒤 주차를
     * 당겨오지 않는다 — 계획 경로에서 A/B로 확인된 것과 같은 이유다.
     *
     * <p>후보는 "현재 주차와 가까운 순"으로 정렬해 돌려준다(같은 거리면 지난 주보다 다음 주,
     * 그다음은 트리 순서). 1차 배분이 첫 줄 하나만 집어도 그것이 지금 할 차례인 항목이게
     * 하기 위해서다. 렌더할 때는 다시 트리 순서로 되돌린다.
     */
    private TopicLines courseTopicLines(Long userId, Long courseId, Integer currentWeek) {
        List<TopicResponse> tree;
        try {
            tree = topicService.getTopicTree(userId, courseId);
        } catch (RuntimeException e) {
            log.warn("학습 항목 컨텍스트 생략: userId={}, courseId={}", userId, courseId, e);
            return TopicLines.empty();
        }
        if (tree == null || tree.isEmpty()) {
            return TopicLines.empty();
        }

        List<String> all = new ArrayList<>();
        List<Integer> nearbyIndex = new ArrayList<>();
        List<Integer> nearbyWeek = new ArrayList<>();
        collectTopicLines(tree, currentWeek, all, nearbyIndex, nearbyWeek);

        if (nearbyIndex.isEmpty()) {
            List<Integer> index = new ArrayList<>();
            for (int i = 0; i < all.size(); i++) {
                index.add(i);
            }
            return new TopicLines(all, index, all.size(), false);
        }

        List<Integer> order = new ArrayList<>();
        for (int i = 0; i < nearbyIndex.size(); i++) {
            order.add(i);
        }
        final int week = currentWeek;
        order.sort(java.util.Comparator
                .comparingInt((Integer i) -> Math.abs(nearbyWeek.get(i) - week))
                .thenComparingInt(i -> nearbyWeek.get(i) >= week ? 0 : 1)
                .thenComparingInt(nearbyIndex::get));
        List<String> ordered = new ArrayList<>();
        List<Integer> treeIndex = new ArrayList<>();
        for (int i : order) {
            ordered.add(all.get(nearbyIndex.get(i)));
            treeIndex.add(nearbyIndex.get(i));
        }
        return new TopicLines(ordered, treeIndex, all.size(), true);
    }

    /** 트리를 줄 목록으로 펼치면서, 주차를 아는 경우 이번 주 전후의 위치와 주차를 따로 모은다. */
    private void collectTopicLines(List<TopicResponse> nodes, Integer currentWeek,
                                   List<String> all, List<Integer> nearbyIndex, List<Integer> nearbyWeek) {
        for (TopicResponse node : nodes) {
            StringBuilder line = new StringBuilder("- ").append(node.getTitle());
            String locator = node.getSourceLocator();
            if (locator != null && !locator.isBlank()) {
                line.append(" (").append(locator).append(')');
            }
            all.add(line.toString());

            Integer week = weekInLocator(locator);
            if (currentWeek != null && week != null
                    && week >= currentWeek - 1 && week <= currentWeek + 2) {
                nearbyIndex.add(all.size() - 1);
                nearbyWeek.add(week);
            }
            if (node.getChildren() != null) {
                collectTopicLines(node.getChildren(), currentWeek, all, nearbyIndex, nearbyWeek);
            }
        }
    }

    /** 평가·시험만. 담당교수·연구실·수업도구는 계획에 영향을 주지 않는다. */
    private List<String> courseAssessmentLines(Long userId, Long courseId) {
        List<CourseNoteResponse> notes;
        try {
            notes = courseNoteService.getByCourse(userId, courseId);
        } catch (RuntimeException e) {
            log.warn("과목 정보 컨텍스트 생략: userId={}, courseId={}", userId, courseId, e);
            return List.of();
        }
        return notes.stream()
                .filter(note -> CourseNoteCategory.ASSESSMENT.name().equals(String.valueOf(note.getCategory())))
                .map(note -> "- " + note.getLabel() + ": " + note.getDetail())
                .distinct()
                .limit(MAX_ASSESSMENT_LINES_PER_COURSE)
                .toList();
    }

    /** 개강일. course_notes에는 없고 그 과목 수업(루틴)의 effective_from이 유일한 근거다. */
    private LocalDate semesterStartOf(List<RoutineResponse> routines) {
        return routines.stream()
                .map(RoutineResponse::effectiveFrom)
                .filter(java.util.Objects::nonNull)
                .min(LocalDate::compareTo)
                .orElse(null);
    }

    /** 개강일이 속한 주를 1주차로 센다. */
    private Integer weekNumberOf(LocalDate semesterStart, LocalDate today) {
        if (semesterStart == null || today == null || today.isBefore(semesterStart)) {
            return null;
        }
        LocalDate startMonday = semesterStart.minusDays((semesterStart.getDayOfWeek().getValue() + 6L) % 7);
        return (int) (java.time.temporal.ChronoUnit.WEEKS.between(startMonday, today) + 1);
    }

    /** 계획 쪽과 같은 읽기를 쓴다 — "1~3주차"는 1주차부터다(예전 정규식은 3을 읽었다). */
    private Integer weekInLocator(String locator) {
        return com.jungwoo.project.memo.plan.TopicLocators.weekOf(locator);
    }

    /** 아직 끝나지 않은 반복 일정 중 프로젝트에 묶인 것만. 알바·운동은 프로젝트가 없다. */
    private Map<Long, List<RoutineResponse>> classSchedulesByCourse(Long userId) {
        try {
            return routineService.list(userId).stream()
                    .filter(r -> r.courseId() != null && !r.ended())
                    .collect(Collectors.groupingBy(RoutineResponse::courseId));
        } catch (RuntimeException e) {
            log.warn("수업 일정 컨텍스트 생략: userId={}", userId, e);
            return Map.of();
        }
    }

    private String renderWeekdays(Set<DayOfWeek> days) {
        if (days == null || days.isEmpty()) {
            return "";
        }
        return days.stream().sorted()
                .map(d -> d.getDisplayName(TextStyle.SHORT, Locale.KOREAN))
                .collect(Collectors.joining("·"));
    }

    private void appendProjectBlock(StringBuilder sb, Long userId, Long courseId, LocalDate today) {
        Course course;
        try {
            course = courseService.getOwned(userId, courseId);
        } catch (RuntimeException e) {
            // 대화에 연결된 프로젝트가 사라진 경우 — 대화 자체는 계속할 수 있어야 한다.
            log.warn("프로젝트 컨텍스트 생략: userId={}, courseId={}", userId, courseId);
            return;
        }

        sb.append("[프로젝트] ").append(course.getTitle());
        if (course.getGroupLabel() != null) {
            sb.append(" (분류: ").append(course.getGroupLabel()).append(")");
        }
        String textbook = com.jungwoo.project.memo.course.textbook.TextbookFacts.identity(course.getTextbookTitle(),
                course.getTextbookIsbn(), course.getTextbookEdition(), course.getTextbookPublisher(),
                course.getTextbookAuthor(), course.getTextbookInfoSource());
        if (textbook != null) {
            sb.append(" · 교재: ").append(textbook);
        }
        sb.append('\n');
        appendTextbookState(sb, course);

        List<CourseMaterial> materials = courseMaterialMapper.findByCourseIdAndUserId(courseId, userId);
        if (materials.isEmpty()) {
            sb.append("올린 자료: 없음 (자료가 없어도 정상이다. 자료가 없다는 이유로 상담을 미루지 마라)\n");
        } else {
            // 자료 성격은 자료가 아니라 이 프로젝트의 링크가 갖는다 — 같은 파일이라도
            // 프로젝트마다 다른 성격일 수 있다.
            Map<Long, MaterialType> typeByMaterialId = materialLinkMapper.findByCourseIdAndUserId(courseId, userId)
                    .stream()
                    .collect(Collectors.toMap(MaterialLink::getMaterialId, MaterialLink::getMaterialType,
                            (a, b) -> a));
            sb.append("올린 자료 ").append(materials.size()).append("개: ");
            sb.append(materials.stream()
                    .map(m -> m.getOriginalFilename() + "(" + typeByMaterialId.get(m.getMaterialId()) + ")")
                    .collect(Collectors.joining(", ")));
            sb.append('\n');
        }

        List<TopicResponse> tree = topicService.getTopicTree(userId, courseId);
        if (tree.isEmpty()) {
            sb.append("학습 구조: 아직 없음 (자료 구조 분석을 아직 적용하지 않음)\n");
        } else {
            sb.append("학습 구조와 진행 상태 (#뒤는 topicId):\n");
            for (TopicResponse root : tree) {
                appendTopicNode(sb, root, 0);
            }
        }

        List<CourseNoteResponse> notes = courseNoteService.getByCourse(userId, courseId);
        if (!notes.isEmpty()) {
            sb.append("확정된 과목/평가 정보:\n");
            for (CourseNoteResponse note : notes) {
                sb.append("- ").append(note.getLabel()).append(": ").append(note.getDetail()).append('\n');
            }
        }

        List<ExecutionItem> related = executionItemMapper.findByUserIdAndCourseId(
                userId, courseId, today.minusDays(7), today.plusDays(14));
        if (related.isEmpty()) {
            sb.append("이 프로젝트로 잡힌 실행 항목: 없음\n");
        } else {
            sb.append("이 프로젝트로 잡힌 실행 항목:\n");
            Map<Long, String> relations = relationNotes(scheduleRelationService, userId, related, LocalDateTime.now());
            for (ExecutionItem item : related) {
                sb.append(renderExecutionLine(item, null, null, relations.get(item.getExecutionItemId())));
            }
        }
        sb.append('\n');
    }

    /**
     * 교재가 정해졌는지·찾는 중인지. 정해진 교재는 다시 묻지 않게, 정해지지 않았으면 강의계획서의 교재가 후보일 뿐임을 알린다.
     * 상담은 교재 칸을 직접 바꾸지 않는다 — 사용자가 "실제로는 다른 책"이라고 하면 교재 구역에서 바꾸도록 안내한다.
     */
    private void appendTextbookState(StringBuilder sb, Course course) {
        boolean decided = course.getTextbookInfoSource() != null
                && (course.getTextbookTitle() != null || course.getTextbookIsbn() != null);
        if (decided) {
            sb.append("교재 확인: 지금 쓰는 교재가 정해져 있다(다시 묻지 않는다). 사용자가 실제로는 다른 책이라고 하면 프로젝트 화면의 ")
                    .append("교재 구역 [실제 교재가 달라요]에서 바꿀 수 있다고 안내한다(대화로 교재를 바꾸지 않는다)\n");
            return;
        }
        if (textbookLookupMapper == null) {
            return;
        }
        com.jungwoo.project.memo.course.textbook.web.TextbookLookup lookup =
                textbookLookupMapper.findLatestByCourse(course.getCourseId(), course.getUserId());
        if (lookup == null || "SUPERSEDED".equals(lookup.getStatus()) || "CANCELLED".equals(lookup.getStatus())
                || lookup.getQueryJson() == null) {
            return;
        }
        String title = null;
        try {
            title = new com.fasterxml.jackson.databind.ObjectMapper().readTree(lookup.getQueryJson()).path("title").asText(null);
        } catch (Exception ignored) {
            // 읽지 못하면 싣지 않는다
        }
        if (title == null) {
            return;
        }
        String state = switch (lookup.getStatus()) {
            case "QUEUED", "RUNNING" -> "웹에서 목차를 찾는 중";
            case "FOUND" -> "책·목차를 찾음(사용자가 아직 지금 교재로 정하지 않음)";
            case "NEEDS_CHOICE" -> "같은 제목의 판이 여럿이라 사용자 확인 필요";
            case "BOOK_NO_TOC" -> "책은 찾았지만 목차 없음";
            default -> "목차를 아직 확보하지 못함";
        };
        sb.append("교재 후보: 강의계획서에 적힌 「").append(title.replace('\n', ' '))
                .append("」 — 아직 지금 교재로 정하지 않은 후보다(").append(state)
                .append("). 이 교재를 기준으로 범위를 단정하지 않는다\n");
    }

    private void appendTopicNode(StringBuilder sb, TopicResponse node, int depth) {
        sb.append("  ".repeat(depth)).append("- #").append(node.getTopicId()).append(' ')
                .append(node.getTitle()).append(" [").append(progressLabel(node.getProgressStatus())).append("]");
        if (com.jungwoo.project.memo.learning.TocTopics.isToc(node.getSourceLocator())) {
            sb.append(" (").append(node.getSourceLocator())
                    .append(com.jungwoo.project.memo.learning.TocTopics.suffix(node.getSourceTocSeq())).append(")");
        }
        sb.append("\n");
        if (node.getChildren() != null) {
            for (TopicResponse child : node.getChildren()) {
                appendTopicNode(sb, child, depth + 1);
            }
        }
    }

    // ===== 실행 상태 =====

    private void appendTodayBlock(StringBuilder sb, Long userId, LocalDateTime now) {
        LocalDate today = now.toLocalDate();
        List<ExecutionItem> items = executionItemMapper.findByUserIdAndDate(userId, today);
        Map<Long, String> projectTitles = projectTitlesOf(userId, items);

        sb.append("[오늘 실행 상태] ").append(today.format(DATE_FMT)).append(' ')
                .append(today.getDayOfWeek().getDisplayName(TextStyle.SHORT, Locale.KOREAN))
                .append(" 현재 시각 ").append(now.format(TIME_FMT)).append('\n');
        if (items.isEmpty()) {
            sb.append("오늘 잡힌 항목이 없다.\n");
        } else {
            long overdueCount = items.stream().filter(item -> isOverdue(item, now)).count();
            Map<Long, String> relations = relationNotes(scheduleRelationService, userId, items, now);
            for (ExecutionItem item : items) {
                sb.append(renderExecutionLine(item, projectTitles, now, relations.get(item.getExecutionItemId())));
            }
            if (overdueCount > 0) {
                sb.append("예정 시간이 이미 지났는데 아직 결론이 나지 않은 항목이 ").append(overdueCount)
                        .append("개 있다(위 줄의 '예정 시간 지남' 표시). 이건 실패가 아니라 조정할 거리다.\n");
            }
        }
        appendFixedRealityLines(sb, userId, today, today);
        sb.append('\n');
        appendAvailabilityBlock(sb, userId, today, today);
    }

    /**
     * 예정 시간이 이미 지났는데 아직 PLANNED로 남아 있는 항목인지.
     *
     * 시각이 정해진(TIME_FIXED) 항목만 대상이다 — 시각을 정하지 않은 항목은 "오후가 됐다"는
     * 이유만으로 밀린 것이 아니다. DONE/HOLD/CANCELLED/PARTIAL은 이미 사용자가 결론을 낸
     * 상태이므로 대상이 아니다.
     */
    static boolean isOverdue(ExecutionItem item, LocalDateTime now) {
        return item.getStatus() == ExecutionStatus.PLANNED
                && item.getPlacementType() == PlacementType.TIME_FIXED
                && item.getScheduledEndAt() != null
                && !item.getScheduledEndAt().isAfter(now);
    }

    private void appendWeekBlock(StringBuilder sb, Long userId, LocalDate today) {
        LocalDate monday = today.minusDays((today.getDayOfWeek().getValue() + 6L) % 7);
        LocalDate sunday = monday.plusDays(6);
        List<ExecutionItem> items = executionItemMapper.findByUserIdAndDateRange(userId, monday, sunday);
        Map<Long, String> projectTitles = projectTitlesOf(userId, items);

        sb.append("[이번 주 일정] ").append(monday.format(DATE_FMT)).append(" ~ ").append(sunday.format(DATE_FMT)).append('\n');
        if (items.isEmpty()) {
            sb.append("이번 주에 잡힌 실행 항목이 없다.\n");
        } else {
            Map<Long, String> relations = relationNotes(scheduleRelationService, userId, items, LocalDateTime.now());
            for (ExecutionItem item : items) {
                sb.append(renderExecutionLine(item, projectTitles, null, relations.get(item.getExecutionItemId())));
            }
        }
        appendFixedRealityLines(sb, userId, monday, sunday);
        sb.append('\n');
        appendAvailabilityBlock(sb, userId, today, sunday);
    }

    /**
     * 그 기간에 이미 시간이 차 있는 현실 일정. 수업(반복)과 약속(일회성)을 한 줄씩 낸다.
     *
     * <p>이게 없으면 앱이 아는 것을 모델이 되묻는다 — 실제로 "고정으로 빼야 할 일정(알바·수업
     * ·약속)이 있나요"라고 물었다. 셋 다 앱에 이미 있는 값이고, 물으면 안 되는 것들이다
     * (docs/product-thesis.md 현실층 갱신 원칙 ①).
     *
     * <p><b>#executionItemId를 붙이지 않는다.</b> 실행 조각 줄만 그 접두사를 갖는다 — 모델이
     * 조정 후보(adjustments)에서 참조하는 것이 그 id이고, 수업·약속은 조정 대상이 아니다.
     * 대신 "(수업)" "(약속)"으로 종류를 밝혀 바꿀 수 없는 것임을 알린다.
     */
    private void appendFixedRealityLines(StringBuilder sb, Long userId, LocalDate from, LocalDate to) {
        List<String> lines = new ArrayList<>();

        try {
            for (RoutineOccurrence occurrence : routineOccurrenceService.expand(userId, from, to)) {
                lines.add(String.format("- [이미 등록됨 · 반복 일정] %s %s~%s %s%s%n",
                        occurrence.startAt().toLocalDate().format(DATE_FMT),
                        occurrence.startAt().format(TIME_FMT),
                        occurrence.endAt().format(TIME_FMT),
                        occurrence.title(),
                        occurrence.location() != null ? " @" + occurrence.location() : ""));
            }
        } catch (RuntimeException e) {
            log.warn("수업 일정 컨텍스트 생략: userId={}", userId, e);
        }

        try {
            for (Commitment commitment : commitmentService.findOverlapping(userId, from, to)) {
                lines.add(String.format("- [이미 등록됨 · 약속] %s %s~%s %s%s%n",
                        commitment.getStartAt().toLocalDate().format(DATE_FMT),
                        commitment.getStartAt().format(TIME_FMT),
                        commitment.getEndAt().format(TIME_FMT),
                        commitment.getTitle(),
                        commitment.getLocationText() != null ? " @" + commitment.getLocationText() : ""));
            }
        } catch (RuntimeException e) {
            log.warn("약속 컨텍스트 생략: userId={}", userId, e);
        }

        if (lines.isEmpty()) {
            return;
        }
        /*
         * "이미 등록됨"을 줄마다 붙이고 머리말로도 말한다.
         *
         * 이 줄들을 넣자마자 모델이 그것을 "등록해야 할 일정"으로 읽고 수업·알바를
         * scheduleSuggestions 후보로 다시 냈다(적용하면 routines/one_off_commitments에
         * 중복이 생긴다). 되묻지 말라고만 했지 다시 내지 말라고는 안 한 탓이다.
         *
         * 종류를 "(수업)"이 아니라 "반복 일정"으로 적는 것도 의도다 — 저장소 이름과 맞춰야
         * 모델이 "이건 routines에 이미 있는 것"으로 읽는다.
         */
        sb.append("아래는 이미 앱에 등록된 일정이다(반복 일정=routines, 약속=one_off_commitments). "
                + "새로 만들 대상이 아니며, 후보로 다시 내지 않는다. 계획은 이 시간을 피해서 잡는다.\n");
        lines.stream().sorted().forEach(sb::append);
    }

    /**
     * 남는 시간 추정. 배치가 쓰는 것과 같은 계산을 그대로 읽어 온다.
     *
     * <p>이게 없으면 모델이 "언제 시간 있어요?"를 물을 수밖에 없다. 배치 단계
     * (SchedulePreviewService)는 이미 이 값을 쓰는데, 정작 계획을 만드는 모델은 못 보고
     * 있었다 — 같은 사실을 두 단계가 다르게 알고 있던 셈이다.
     *
     * <p>추정값이라고 명시한다. 기본 추론 창(평일 저녁·주말 낮)에서 수업·약속·이미 잡힌
     * 일정을 뺀 값이고, 사용자가 확정한 사실이 아니다.
     */
    private void appendAvailabilityBlock(StringBuilder sb, Long userId, LocalDate from, LocalDate to) {
        AvailabilityEstimateResult result;
        try {
            result = availabilityEstimateService.estimate(userId, from, to, List.of(), List.of());
        } catch (RuntimeException e) {
            log.warn("가용시간 컨텍스트 생략: userId={}", userId, e);
            return;
        }
        // 컨텍스트 조립이 대화를 깨뜨리지 않는다 — 이 블록이 없어도 상담은 계속돼야 한다.
        if (result == null || result.windows() == null) {
            return;
        }

        sb.append("[남는 시간(추정)] ").append(from.format(DATE_FMT)).append(" ~ ").append(to.format(DATE_FMT))
                .append("\n지난 시간과 위 고정 일정을 뺀 값이다. 사용자가 확정한 값이 아니라 추정이므로 "
                        + "\"확정했어요\"처럼 말하지 않는다.\n");
        if (result.windows().isEmpty()) {
            sb.append("남는 시간이 없다고 추정된다. 이럴 때는 무엇을 줄일지 물어보는 편이 낫다.\n\n");
            return;
        }

        long totalMinutes = 0;
        for (AvailabilityWindow window : result.windows()) {
            long minutes = Duration.between(window.startAt(), window.endAt()).toMinutes();
            totalMinutes += minutes;
            sb.append("- ").append(window.startAt().toLocalDate().format(DATE_FMT)).append(' ')
                    .append(window.startAt().toLocalDate().getDayOfWeek()
                            .getDisplayName(TextStyle.SHORT, Locale.KOREAN)).append(' ')
                    .append(window.startAt().format(TIME_FMT)).append('~')
                    .append(endLabel(window))
                    .append(" (").append(minutes).append("분)\n");
        }
        sb.append("합계 약 ").append(totalMinutes).append("분.\n\n");
    }

    /** 자정에 끝나는 창은 "00:00"이 아니라 "24:00"으로 적는다 — "21:00~00:00"은 하루 시작으로 읽힌다. */
    private static String endLabel(AvailabilityWindow window) {
        LocalDateTime end = window.endAt();
        return end.toLocalTime().equals(java.time.LocalTime.MIDNIGHT)
                && end.toLocalDate().isAfter(window.startAt().toLocalDate())
                ? "24:00" : end.format(TIME_FMT);
    }

    /**
     * 실행 항목 한 줄. 모델이 조정 후보에서 참조할 수 있도록 항상 #executionItemId로 시작한다.
     * 이미 DONE/CANCELLED인 항목도 그대로 보여준다 — "오늘 뭘 했는지"가 남은 오늘을 조정하는
     * 판단 근거이기 때문이다(대신 상태를 명시한다).
     */
    /** static인 이유: [지금 같이 하는 항목] 블록(FocusExecutionItemContext)도 같은 줄 모양으로 항목을 적는다. */
    static String renderExecutionLine(ExecutionItem item, Map<Long, String> projectTitles, LocalDateTime now) {
        return renderExecutionLine(item, projectTitles, now, null);
    }

    /**
     * @param relationNote (2026-12-08) 이 항목에 걸린 관계("자료구조 시험(12/8 화 14:00) 전"). 계획 AI가 건 연결이라 상담이 옮길 때
     *                     참고한다. 없으면 null
     */
    static String renderExecutionLine(ExecutionItem item, Map<Long, String> projectTitles, LocalDateTime now,
                                      String relationNote) {
        StringBuilder line = new StringBuilder();
        line.append("- #").append(item.getExecutionItemId()).append(' ');
        if (item.getScheduledDate() != null) {
            line.append(item.getScheduledDate().format(DATE_FMT)).append(' ');
        }
        if (item.getPlacementType() == PlacementType.TIME_FIXED
                && item.getScheduledStartAt() != null && item.getScheduledEndAt() != null) {
            line.append(item.getScheduledStartAt().format(TIME_FMT)).append('~')
                    .append(item.getScheduledEndAt().format(TIME_FMT)).append(' ');
        } else if (item.getPlacementType() == PlacementType.UNSCHEDULED) {
            line.append("(날짜 미정) ");
        } else {
            line.append("(시각 미정) ");
        }
        line.append(item.getTitle());
        line.append(" [").append(item.getStatus()).append(", ").append(item.getPriority());
        if (item.getExpectedMinutes() != null) {
            line.append(", ").append(item.getExpectedMinutes()).append("분");
        }
        if (now != null && isOverdue(item, now)) {
            line.append(", 예정 시간 지남");
        }
        String projectTitle = projectTitles != null && item.getCourseId() != null
                ? projectTitles.get(item.getCourseId()) : null;
        if (projectTitle != null) {
            line.append(", 프로젝트: ").append(projectTitle);
        }
        if (relationNote != null && !relationNote.isBlank()) {
            line.append(", 관계: ").append(relationNote);
        }
        line.append("]\n");
        return line.toString();
    }

    /**
     * (2026-12-08) 항목별 관계 메모. 관계를 못 읽어도 상담은 가야 하므로 실패하면 메모 없이 간다. static인 이유: 같이 공부·고른 일정
     * 블록도 같은 메모를 붙인다.
     */
    static Map<Long, String> relationNotes(com.jungwoo.project.memo.relation.ScheduleRelationService service,
                                           Long userId, List<ExecutionItem> items, LocalDateTime now) {
        if (service == null || items == null || items.isEmpty()) {
            return Map.of();
        }
        try {
            return service.notesForItems(userId, items.stream().map(ExecutionItem::getExecutionItemId)
                    .filter(java.util.Objects::nonNull).toList(), now);
        } catch (RuntimeException e) {
            log.warn("상담 맥락: 항목 관계를 읽지 못해 관계 없이 싣는다. userId={}, {}", userId, e.getClass().getSimpleName());
            return Map.of();
        }
    }

    private Map<Long, String> projectTitlesOf(Long userId, List<ExecutionItem> items) {
        boolean anyCourse = items.stream().anyMatch(i -> i.getCourseId() != null);
        if (!anyCourse) {
            return Map.of();
        }
        return courseService.list(userId, CourseStatus.ACTIVE).stream()
                .collect(Collectors.toMap(c -> c.getCourseId(), c -> c.getTitle(), (a, b) -> a));
    }

    // ===== 자료 원문 =====

    /**
     * 추출에 성공한 자료의 원문 앞부분을 예산 안에서 붙인다. 자료가 여러 개면 균등하게 나눠
     * 담아 한 파일이 예산을 독점하지 않게 한다. 색인/임베딩은 만들지 않는다 — 지금 필요한 것은
     * "AI가 이 자료를 쓸 수 있다"이지 검색 품질 최적화가 아니다.
     */
    private String buildMaterialExcerpt(Long userId, Long courseId) {
        List<CourseMaterial> materials = courseMaterialMapper.findByCourseIdAndUserId(courseId, userId).stream()
                .filter(m -> m.getExtractionStatus() == ExtractionStatus.SUCCESS)
                .filter(m -> m.getExtractedText() != null && !m.getExtractedText().isBlank())
                .toList();
        if (materials.isEmpty()) {
            return "";
        }

        int perMaterial = Math.max(300, maxMaterialChars / materials.size());
        StringBuilder sb = new StringBuilder("[프로젝트 자료 원문 발췌] (앞부분만 잘라서 싣는다. "
                + "여기 없는 내용을 자료에 있었다고 단정하지 마라)\n");
        for (CourseMaterial material : materials) {
            String text = material.getExtractedText().replaceAll("\\s+", " ").trim();
            sb.append("--- ").append(material.getOriginalFilename()).append(" ---\n");
            sb.append(text, 0, Math.min(perMaterial, text.length()));
            if (text.length() > perMaterial) {
                sb.append(" ...(이하 생략)");
            }
            sb.append('\n');
        }
        return truncate(sb.toString(), maxMaterialChars + 200);
    }

    /** 상한을 넘으면 뒤를 자른다. 잘린 사실을 모델이 알 수 있게 표시를 남긴다. */
    private String truncate(String text, int maxChars) {
        if (text.length() <= maxChars) {
            return text;
        }
        return text.substring(0, Math.max(0, maxChars - 20)) + "\n...(이하 생략)...\n";
    }

    /** 이 대화가 어떤 실행 상태를 참고했는지 화면에 표시하기 위한 라벨. */
    public String scopeLabel(AiConversation conversation, String projectTitle) {
        if (conversation.getCourseId() != null) {
            return projectTitle != null ? "프로젝트 · " + projectTitle : "프로젝트";
        }
        return switch (conversation.getScope() == null ? AiProposalTargetScope.TODAY : conversation.getScope()) {
            case EXECUTION -> "이번 주 일정";
            case MIXED -> "전체";
            default -> "오늘";
        };
    }

    /** 완료·취소가 아닌, 지금도 그 자리를 차지하고 있는 항목인지. */
    static boolean isLive(ExecutionItem item) {
        return item.getStatus() != ExecutionStatus.DONE && item.getStatus() != ExecutionStatus.CANCELLED;
    }
}
