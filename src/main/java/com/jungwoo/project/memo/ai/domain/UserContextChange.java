package com.jungwoo.project.memo.ai.domain;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * 이미 있던 기억 하나의 상태·기간이 바뀐 일(user_context_changes). 행은 지우지 않는다 — 되돌리면 undone_at만 찍힌다.
 *
 * <p>(2026-12-07, 설계 22번 §7) 기억의 저장·교체·보관은 승인 없이 한다. 대신 사용자가 모르는 사이 <b>있던 기억이 바뀐 일</b>을
 * 여기 남겨 보고 되돌릴 수 있게 한다. 새로 더한 기억은 남기지 않는다(카드·기억 화면에서 바로 고치고 지운다). 사용자가 화면에서 한
 * 고치기·지우기도 같은 곳에 남는다(실수로 지운 것을 되살릴 수 있게).
 *
 * <p>되돌릴 수 있는 것은 그 기억의 마지막 변경뿐이다: 이 변경 뒤에 같은 기억을 건드린 이력이 없고, 기억의 지금 판(version)이
 * {@link #contextVersion}·{@link #newContextVersion}과 같을 때.
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class UserContextChange {

    /** 옛 기억이 새 기억으로 교체됨(새 기억 = newContextId). */
    public static final String REPLACED = "REPLACED";
    /** 정리가 기간 없는 기억에 기간을 붙임(같은 행. 이전 기간 = prevScope*, 붙인 기간 = newScope*). */
    public static final String SCOPED = "SCOPED";
    /** 보관(거두기·정리·사용자 지우기). 같은 말을 다시 하면 다시 저장된다. */
    public static final String ARCHIVED = "ARCHIVED";
    /** 사용자가 "다시 기억하지 않기"를 골랐다(같은 내용 저장을 막는다). */
    public static final String WITHDRAWN = "WITHDRAWN";

    public static final String ACTOR_CONSULT = "CONSULT";
    public static final String ACTOR_CLEANUP = "CLEANUP";
    public static final String ACTOR_USER = "USER";

    private Long changeId;
    private Long userId;
    /** 상태·기간이 바뀐 기억(교체면 옛 기억). */
    private Long contextId;
    /** 교체한 새 기억(REPLACED). 그 밖에는 null. */
    private Long newContextId;
    /** 새 기억이 이 변경으로 생겼나. 이미 있던 기억(다시 말함)이면 false — 되돌릴 때 새 기억을 보관하지 않는다. */
    private boolean newCreated;
    private String action;
    private String actor;
    /** 바뀌기 전 상태(ACTIVE·STALE). 되돌리면 이 상태로 돌아간다. */
    private String prevStatus;
    private LocalDate prevScopeStart;
    private LocalDate prevScopeEnd;
    private LocalDate newScopeStart;
    private LocalDate newScopeEnd;
    /** 바꾼 직후 contextId 행의 판. */
    private Integer contextVersion;
    /** 바꾼 직후 newContextId 행의 판. */
    private Integer newContextVersion;
    /** 바꾼 이유 한 문장(정리는 AI가 쓴 것, 거두기는 사용자 인용). */
    private String reason;
    /** 원인이 된 사용자 메시지(상담 턴). */
    private Long sourceMessageId;
    /** 백그라운드 정리 실행(memory_cleanup_runs.run_id). */
    private Long runId;
    private LocalDateTime undoneAt;
    private LocalDateTime createdAt;
}
