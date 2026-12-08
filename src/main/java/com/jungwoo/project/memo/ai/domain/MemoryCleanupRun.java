package com.jungwoo.project.memo.ai.domain;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * 백그라운드 기억 정리 실행 하나(memory_cleanup_runs, 설계 22번 §11). 사용자당 열린(RUNNING) 실행은 하나다(고유 키).
 *
 * <p>시작할 때 임대(lease_owner·lease_until)와 토큰을 받고, 결과를 반영할 때 토큰이 같고 RUNNING이고 임대 기한이 DB 시각으로
 * 지나지 않았을 때만 반영한다. 임대가 지난 실행은 다음 확인에서 FAILED(LEASE_EXPIRED)로 닫히고 토큰이 오른다 — 늦게 돌아온
 * 작업자의 결과는 버려진다.
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class MemoryCleanupRun {

    public static final String RUNNING = "RUNNING";
    public static final String DONE = "DONE";
    public static final String FAILED = "FAILED";

    private Long runId;
    private Long userId;
    private String status;
    private String leaseOwner;
    private LocalDateTime leaseUntil;
    private Long leaseToken;
    private int candidateCount;
    private int referenceCount;
    private int changeCount;
    /** 판정 전부와 대상별 결과(반영·건너뜀과 이유). */
    private String decisionsJson;
    private String model;
    private String errorCode;
    private String errorMessage;
    private LocalDateTime startedAt;
    private LocalDateTime finishedAt;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
    /** 잠가 읽을 때 DB 시각으로 계산한 "임대가 아직 살아 있나"(lockRun만 채운다). */
    private Boolean leaseAlive;
}
