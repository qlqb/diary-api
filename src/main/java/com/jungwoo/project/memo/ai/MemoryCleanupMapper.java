package com.jungwoo.project.memo.ai;

import com.jungwoo.project.memo.ai.domain.MemoryCleanupRun;
import com.jungwoo.project.memo.ai.domain.UserContext;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;

/**
 * 백그라운드 기억 정리(설계 22번 §11)의 대상 고르기와 실행 기록. 시각 비교는 모두 DB 시각(NOW())으로 한다 — 여러 서버가 같은 DB를
 * 봐도 임대·대기 판단이 같다.
 *
 * <p>정리 대상 = 살아 있는(ACTIVE·STALE) 상담 자동 저장(CONSULT_AUTO) 기억 중 과목 사실(진도·시험 범위·막힘·해결)이 아닌 것으로,
 * 정리가 마지막으로 본 판과 지금 판이 다른 것(cleanup_checked_version IS NULL OR cleanup_checked_version &lt;&gt; version).
 */
@Mapper
public interface MemoryCleanupMapper {

    /**
     * 정리할 때가 된 사용자: 대상이 있고, 대상의 마지막 변경이 quietMinutes 전이고, 열린 실행·최근 실패가 없고, 오늘 실행이 한도
     * 미만. 오래 기다린 사용자부터.
     */
    List<Long> findDueUsers(@Param("quietMinutes") int quietMinutes,
                            @Param("failureBackoffMinutes") int failureBackoffMinutes,
                            @Param("dailyLimit") int dailyLimit, @Param("limit") int limit);

    /** 열린(RUNNING) 실행 수. */
    int countOpenRuns(@Param("userId") Long userId);

    /** 최근 minutes분 안에 끝난 실패 실행 수. */
    int countRecentFailures(@Param("userId") Long userId, @Param("minutes") int minutes);

    /** 오늘(DB 날짜) 시작한 실행 수 — 실패도 센다. */
    int countRunsToday(@Param("userId") Long userId);

    /** 최근 quietMinutes분 안에 바뀐 대상 수(대화가 이어지는 동안에는 기다린다). */
    int countRecentlyChangedTargets(@Param("userId") Long userId, @Param("quietMinutes") int quietMinutes);

    /** 대상(번호순). */
    List<UserContext> findTargets(@Param("userId") Long userId, @Param("limit") int limit);

    /**
     * 참고 목록: 대상이 아닌 정리 가능 기억. 교체의 옛 기억으로만 쓴다. 최근에 말한 것부터. 이미 본 판뿐 아니라 이번 대상 60개에 들지
     * 못한 새 기억도 들어간다 — 첫 실행처럼 대상이 많을 때도 모델이 전체를 보고 판정한다(그 기억 자신은 다음 실행에서 대상이 된다).
     */
    List<UserContext> findReferences(@Param("userId") Long userId,
                                     @Param("excludeIds") Collection<Long> excludeIds,
                                     @Param("limit") int limit);

    /** 실행 시작. 임대 기한은 DB 시각 + leaseSeconds. */
    void insertRun(@Param("run") MemoryCleanupRun run, @Param("leaseSeconds") int leaseSeconds);

    /** 반영 직전에 실행 행을 잠근다. leaseAlive는 DB 시각으로 계산한다. */
    MemoryCleanupRun lockRun(@Param("runId") Long runId, @Param("userId") Long userId);

    /** 실행을 닫는다 — RUNNING이고 토큰이 같을 때만(1행). */
    int finishRun(@Param("runId") Long runId, @Param("userId") Long userId, @Param("leaseToken") Long leaseToken,
                  @Param("status") String status, @Param("changeCount") int changeCount,
                  @Param("decisionsJson") String decisionsJson, @Param("errorCode") String errorCode,
                  @Param("errorMessage") String errorMessage);

    /** 임대 기한이 지난 RUNNING 실행을 FAILED(LEASE_EXPIRED)로 닫고 토큰을 올린다. 닫은 수. */
    int expireLeases();

    MemoryCleanupRun findRun(@Param("runId") Long runId, @Param("userId") Long userId);

    /** 사용자의 최근 실행(검토·진단). */
    List<MemoryCleanupRun> findRecentRuns(@Param("userId") Long userId, @Param("limit") int limit);

    /** 출처 대화 한 조각: 그 메시지와 같은 대화의 앞 before개·뒤 after개(메시지 번호순). */
    List<SourceLine> findMessagesAround(@Param("userId") Long userId, @Param("messageId") Long messageId,
                                        @Param("before") int before, @Param("after") int after);

    /** 출처 대화의 한 줄. */
    record SourceLine(Long messageId, String role, String content, LocalDateTime createdAt) {
    }
}
