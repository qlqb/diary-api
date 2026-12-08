package com.jungwoo.project.memo.ai;

import com.jungwoo.project.memo.ai.domain.UserContext;
import com.jungwoo.project.memo.ai.domain.UserContextStatus;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.time.LocalDateTime;
import java.util.List;

@Mapper
public interface UserContextMapper {

    int retargetPhotoTopic(@Param("userId") Long userId, @Param("photoId") Long photoId, @Param("topicId") Long topicId);

    void insert(UserContext context);

    /**
     * (2026-12-07, 설계 22번 §7) 한 사용자의 기억 변경을 줄 세운다(users 행 FOR UPDATE). 기억을 바꾸는 트랜잭션의 첫 문장으로
     * 부른다 — 순서는 사용자 → 과목 → 기억.
     */
    Long lockUser(@Param("userId") Long userId);

    /** 상담 [장기 컨텍스트]: 기간이 끝나지 않은 살아 있는 기억, 말한 날짜 최신순(22번 §9). */
    List<UserContext> findCurrentForConsult(@Param("userId") Long userId, @Param("today") java.time.LocalDate today,
                                            @Param("excludeIds") java.util.Collection<Long> excludeIds,
                                            @Param("limit") int limit);

    /** 상담 [장기 컨텍스트]의 "지난 기간": 기간이 끝난 살아 있는 기억, 말한 날짜 최신순. */
    List<UserContext> findExpiredForConsult(@Param("userId") Long userId, @Param("today") java.time.LocalDate today,
                                            @Param("excludeIds") java.util.Collection<Long> excludeIds,
                                            @Param("limit") int limit);

    /** 계획 입력의 상시 기준(22번 §8): 기간·과목 없는 사용자의 말 중 선호·제약이거나 사용자가 승인·확인·고친 것. */
    List<UserContext> findPersistentForPlan(@Param("userId") Long userId, @Param("limit") int limit);

    /** 계획 입력의 나머지: {@link #findActiveAndStaleForPlan}과 같되 excludeIds(상시 기준에 실은 것)를 빼고 센다. */
    List<UserContext> findRelevantForPlan(@Param("userId") Long userId,
                                          @Param("courseIds") java.util.Collection<Long> courseIds,
                                          @Param("start") java.time.LocalDate start,
                                          @Param("end") java.time.LocalDate end,
                                          @Param("excludeIds") java.util.Collection<Long> excludeIds,
                                          @Param("limit") int limit);

    /** 살아 있는 행을 toStatus(SUPERSEDED·ARCHIVED)로. expectedVersion이 있으면 그 판일 때만. */
    int updateStatusIfVersion(@Param("contextId") Long contextId, @Param("userId") Long userId,
                              @Param("toStatus") UserContextStatus toStatus,
                              @Param("expectedVersion") Integer expectedVersion);

    /** 되돌리기: 교체·보관·철회된 행을 toStatus(ACTIVE·STALE)로, 그 판일 때만. 철회 막음도 풀린다. */
    int restoreStatus(@Param("contextId") Long contextId, @Param("userId") Long userId,
                      @Param("toStatus") UserContextStatus toStatus, @Param("expectedVersion") Integer expectedVersion);

    /** 살아 있는 행의 기간을 바꾼다(정리의 SCOPE·되돌리기), 그 판일 때만. */
    int updateScopeIfVersion(@Param("contextId") Long contextId, @Param("userId") Long userId,
                             @Param("scopeStart") java.time.LocalDate scopeStart,
                             @Param("scopeEnd") java.time.LocalDate scopeEnd,
                             @Param("expectedVersion") Integer expectedVersion);

    /** 정리가 이 판을 봤다(판·갱신 시각은 그대로). 행의 판이 version일 때만 1행. */
    int markCleanupChecked(@Param("contextId") Long contextId, @Param("userId") Long userId,
                           @Param("version") Integer version);

    UserContext findByIdAndUserId(@Param("contextId") Long contextId, @Param("userId") Long userId);

    /** 여러 행을 한 번에(기억 변경 이력 화면). 남의 행은 빠진다. 비어 있으면 호출하지 않는다. */
    List<UserContext> findByIdsAndUserId(@Param("userId") Long userId,
                                         @Param("ids") java.util.Collection<Long> ids);

    /** apply 트랜잭션에서 행 잠금을 건다. */
    UserContext findByIdAndUserIdForUpdate(@Param("contextId") Long contextId, @Param("userId") Long userId);

    /**
     * ACTIVE/STALE만 조회한다(SUPERSEDED/ARCHIVED는 상담 프롬프트·조회 API 어디에도 노출하지
     * 않는다). limit이 null이면 전체를 반환한다(GET /api/contexts). limit이 있으면 최근
     * updated_at 순으로 그만큼만 반환한다(ContextSnapshotService 토큰 예산용).
     */
    List<UserContext> findActiveAndStaleByUserId(@Param("userId") Long userId, @Param("limit") Integer limit);

    /**
     * 계획 생성용(2026-10-18): 대상 프로젝트(또는 프로젝트 없음)이고 기간이 [start, end]와 겹치는(또는 기간 없음) 맥락만, 최근 순
     * limit개. 거른 뒤에 자른다.
     */
    List<UserContext> findActiveAndStaleForPlan(@Param("userId") Long userId,
                                                @Param("courseIds") java.util.Collection<Long> courseIds,
                                                @Param("start") java.time.LocalDate start,
                                                @Param("end") java.time.LocalDate end,
                                                @Param("limit") int limit);

    /**
     * fromStatuses에 포함될 때만 toStatus로 바꾼다(가드된 전이). 이미 다른 상태로 바뀌었으면
     * 0을 반환한다 — 호출부가 conflict로 처리한다.
     */
    int updateStatusIfIn(@Param("contextId") Long contextId, @Param("userId") Long userId,
                          @Param("fromStatuses") List<String> fromStatuses,
                          @Param("toStatus") UserContextStatus toStatus);

    /** CONFIRM 전용: STALE일 때만 ACTIVE로 바꾸고 confirmed_at을 채운다. */
    List<UserContext> findWithdrawnByUserId(@Param("userId") Long userId, @Param("limit") int limit);

    int withdraw(@Param("contextId") Long contextId, @Param("userId") Long userId,
                 @Param("withdrawnAt") LocalDateTime withdrawnAt);

    int confirmInferred(@Param("contextId") Long contextId, @Param("userId") Long userId,
                        @Param("confirmedAt") LocalDateTime confirmedAt);

    List<UserContext> findActiveSelfChecks(@Param("userId") Long userId, @Param("courseId") Long courseId);

    int confirmIfStale(@Param("contextId") Long contextId, @Param("userId") Long userId,
                        @Param("confirmedAt") LocalDateTime confirmedAt);

    List<UserContext> findActiveAndStaleByCourse(@Param("userId") Long userId, @Param("courseId") Long courseId);

    int countWithdrawnByKey(@Param("userId") Long userId, @Param("courseId") Long courseId,
                            @Param("topicId") Long topicId, @Param("contentKey") String contentKey);

    List<UserContext> findLegacyWithdrawnByUserId(@Param("userId") Long userId);

    /** 같은 말을 같은 범위로 다시 했다 — 발화 시각·마지막 출처만 새로 한다(범위는 그대로, 22번 §6). */
    int touchSaid(@Param("contextId") Long contextId, @Param("userId") Long userId,
                  @Param("saidAt") LocalDateTime saidAt, @Param("sourceMessageId") Long sourceMessageId);

    List<Long> findRecentFactCourseIds(@Param("userId") Long userId, @Param("limit") int limit);

    int supersede(@Param("contextId") Long contextId, @Param("userId") Long userId);

    int promoteToStated(@Param("contextId") Long contextId, @Param("userId") Long userId,
                        @Param("saidAt") LocalDateTime saidAt, @Param("sourceMessageId") Long sourceMessageId);
}
