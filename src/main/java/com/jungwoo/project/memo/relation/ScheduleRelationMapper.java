package com.jungwoo.project.memo.relation;

import com.jungwoo.project.memo.relation.domain.ScheduleRelation;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.Collection;
import java.util.List;

@Mapper
public interface ScheduleRelationMapper {

    /** 같은 (항목, 앞/뒤, 대상)이 이미 있으면 건너뛴다(재시도·재확정에도 중복 행이 생기지 않는다). */
    int insertIgnore(ScheduleRelation relation);

    List<ScheduleRelation> findByItemIds(@Param("userId") Long userId, @Param("itemIds") Collection<Long> itemIds);

    /** [그대로 두기](3단계): 관계 하나에 그때의 경계를 적는다. 사용자·항목이 맞지 않으면 0. */
    int acknowledge(@Param("userId") Long userId, @Param("executionItemId") Long executionItemId,
                    @Param("relationId") Long relationId, @Param("boundAt") java.time.LocalDateTime boundAt,
                    @Param("acknowledgedAt") java.time.LocalDateTime acknowledgedAt);

    /** 한 항목의 관계를 다른 항목으로 복사한다(일부 수행 뒤 남은 분량). 같은 사용자 안에서만. */
    int copyToItem(@Param("userId") Long userId, @Param("fromItemId") Long fromItemId, @Param("toItemId") Long toItemId);
}
