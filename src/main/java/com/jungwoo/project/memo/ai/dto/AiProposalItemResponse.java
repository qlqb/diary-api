package com.jungwoo.project.memo.ai.dto;

import com.jungwoo.project.memo.ai.domain.AiProposalItemStatus;
import com.jungwoo.project.memo.ai.domain.ProposalOperation;
import com.jungwoo.project.memo.execution.domain.PlacementType;
import com.jungwoo.project.memo.plan.domain.ActionType;
import com.jungwoo.project.memo.plan.domain.DoneCriteriaSource;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * 제안 카드 하나. edited_payload가 있으면 그 값을, 없으면 original_payload 값을 담는다.
 *
 * operation이 CREATE가 아니면 이 카드는 기존 실행 조각을 바꾸자는 제안이다 —
 * 화면은 targetExecutionItemId가 가리키는 실제 항목 위에 before/after를 겹쳐 보여준다.
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class AiProposalItemResponse {

    private Long proposalItemId;
    private AiProposalItemStatus status;
    private String title;
    private String description;
    private Integer expectedMinutes;
    private String priority;
    private LocalDate targetDate;
    private PlacementType placementType;
    /**
     * 이 항목이 속한 프로젝트. 기간 계획처럼 한 제안에 여러 프로젝트가 섞이는 경로에서
     * 초안 검토 화면이 프로젝트별로 묶는 데 쓴다. 이 값이 없으면 그룹핑이 전부 한 덩어리가
     * 된다. 계획 경로가 아닌 제안은 null이다.
     */
    private Long courseId;
    private LocalDateTime scheduledStartAt;
    private LocalDateTime scheduledEndAt;
    /**
     * 근거 있는 마감 시각. (2026-12-08) 관계(relations) 중 가장 이른 "전" 경계를 화면 호환용으로 옮긴 값이다 — 확정은 이 값을
     * execution_items.deadline_at에 옮기지 않고 관계를 저장한다(예전 초안만 수업·과제 출처일 때 그냥 시각 관계로 옮긴다).
     */
    private LocalDateTime deadlineAt;
    /**
     * 날짜 단위 마감 힌트(모델이 낸 값). 확정은 deadlineAt이 없을 때만 이 값을 쓰고,
     * 그때 다음날 00:00으로 바꿔 deadline_at에 넣는다 — 미리보기가 쓰던 변환과 같은
     * 규칙이다("9/9까지"는 9/9 안에 끝내면 된다는 뜻이므로 경계는 9/10 00:00이다).
     */
    private LocalDate deadlineDate;

    /** 마감의 출처(CLASS / ASSIGNMENT / AI_PROPOSED / USER, 2026-12-08부터 SCHEDULE / TIME). 확인된 사실과 AI 제안을 화면이 구분한다. */
    private String deadlineSource;
    /**
     * (2026-12-08) 이 항목과 다른 일정의 앞뒤 관계(설계 23번). 서버가 저장한 제안 payload에서만 온다. 확정(PlanConfirmService)이
     * 이 값으로 schedule_relations를 쓰고, 초안 화면은 "자료구조 시험(12/8 화 14:00) 전"으로 보여 준다. null이면 예전 초안이다.
     */
    private java.util.List<com.jungwoo.project.memo.relation.PlanRelation> relations;
    /**
     * 계획 경로가 채우는 학습 정보. 다른 제안 경로에서는 전부 null이다.
     *
     * <p>doneCriteria와 sourceLocator는 description에도 합쳐져 있지만 화면이 그 문자열을
     * 다시 쪼개게 두지 않으려고 따로 싣는다. topicId는 화면이 이 조각을
     * strategy.topics[]의 취급과 이어 붙이는 열쇠다.
     */
    private Long topicId;
    private ActionType actionType;
    private String doneCriteria;
    private DoneCriteriaSource doneCriteriaSource;
    private String sourceLocator;

    private Boolean modified;
    private Long createdItemId;

    /** CREATE / REDUCE / MOVE / DROP. */
    private ProposalOperation operation;
    /** 조정 대상 실행 조각. CREATE면 null. */
    private Long targetExecutionItemId;
    private String beforeTitle;
    private Integer beforeExpectedMinutes;
    private LocalDate beforeScheduledDate;
    /** 왜 이렇게 바꾸자는지. 조정 카드에서만 채운다. */
    private String reason;

    /**
     * (기간 계획의 새 항목) 왜 지금 이것을 하는지 — 모델이 쓴 한 문장. 판단이지 확인된 사실이 아니다.
     * "꼭" 항목은 이 이유가 함께 보여야 한다. 서버가 가진 근거(evidence_json)에서 읽어 붙이며 클라이언트가 덮어쓸 수 없다.
     */
    private String selectionReason;

    /** 항목의 출처 유형(서버 검증 뒤): SOURCE_TASK / AI_PRACTICE / USER_REQUEST. 없으면 null. */
    private String origin;

    /** (2026-10-05) 학습 목표 한 줄과 그 근거(서버 판정): TOC_AI / MATERIAL_AI / USER. 없으면 null. */
    private String learningGoal;
    private String learningGoalBasis;

    /**
     * (기간 계획의 새 항목) 시작 자료와 위치 — 이 항목이 인용한 첫 자료 구간. 모델이 새로 쓴 값이 아니라 인용 근거를
     * 지금의 자료와 대조한 것이다. 인용한 구간이 없으면 null.
     */
    private com.jungwoo.project.memo.plan.dto.StartSource startSource;
}
