package com.jungwoo.project.memo.ai;

import com.jungwoo.project.memo.ai.domain.UserContextChange;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;

/** 기억 변경 이력(user_context_changes, 설계 22번 §7). 행은 지우지 않는다. 모든 조회는 user_id 조건을 건다. */
@Mapper
public interface UserContextChangeMapper {

    void insert(UserContextChange change);

    UserContextChange findByIdAndUserId(@Param("changeId") Long changeId, @Param("userId") Long userId);

    /** 되돌리기 트랜잭션에서 행 잠금(사용자 잠금 뒤에 잡는다). */
    UserContextChange findByIdAndUserIdForUpdate(@Param("changeId") Long changeId, @Param("userId") Long userId);

    /** 최근 변경(since 이후, 새것부터). */
    List<UserContextChange> findRecentByUserId(@Param("userId") Long userId, @Param("since") LocalDateTime since,
                                               @Param("limit") int limit);

    /**
     * 이 변경(묶음이면 묶음의 첫 변경) 뒤에 같은 기억(옛 것 또는 새 것)을 건드린 변경의 수(되돌린 것 포함). 함께 되돌릴 묶음의
     * 변경(excludeChangeIds)은 세지 않는다. 0일 때만 되돌릴 수 있다 — 되돌리기는 그 기억의 마지막 변경에만 한다.
     */
    int countLater(@Param("userId") Long userId, @Param("afterChangeId") Long afterChangeId,
                   @Param("contextIds") Collection<Long> contextIds,
                   @Param("excludeChangeIds") Collection<Long> excludeChangeIds);

    /**
     * 이 새 기억을 만들며 한 교체 전부(REPLACED·new_created = 1, 되돌린 것 포함, 번호순). 한 새 기억이 같은 턴(한 고치기)에 여러
     * 기억을 바꿨으면 여럿이다 — 되살리기는 이 묶음을 함께 되살린다.
     */
    List<UserContextChange> findCreatedGroup(@Param("userId") Long userId, @Param("newContextId") Long newContextId);

    /**
     * 이번 턴에 적은 교체 이력의 "새 기억 판"을 턴이 끝난 뒤의 판으로 맞춘다. 같은 턴의 다음 줄이 같은 결과 행의 근거를 올리면 그 행의
     * 판이 오르는데, 앞 줄의 이력은 그 전 판을 적었다 — 되살리기는 턴이 끝난 뒤의 판과 비교한다(22번 §7). 맞춘 수.
     */
    int refreshNewVersions(@Param("userId") Long userId, @Param("changeIds") Collection<Long> changeIds);

    /** 아직 되돌리지 않은 것만 되돌림으로 표시한다(동시 요청은 한쪽만 1행). */
    int markUndone(@Param("changeId") Long changeId, @Param("userId") Long userId,
                   @Param("undoneAt") LocalDateTime undoneAt);

    /** 정리 실행 하나가 바꾼 것(검토용). */
    List<UserContextChange> findByRunId(@Param("userId") Long userId, @Param("runId") Long runId);
}
