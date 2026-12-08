package com.jungwoo.project.memo.execution;

import com.jungwoo.project.memo.execution.dto.ExecutionRecordResponse;
import com.jungwoo.project.memo.execution.dto.SlotHistoryRow;
import com.jungwoo.project.memo.execution.domain.ExecutionRecord;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

@Mapper
public interface ExecutionRecordMapper {

    void insert(ExecutionRecord record);

    ExecutionRecord findByIdAndUserId(@Param("executionRecordId") Long executionRecordId, @Param("userId") Long userId);

    /** 같은 행을 잠가 읽는다(회고 수정). */
    ExecutionRecord lockByIdAndUserId(@Param("executionRecordId") Long executionRecordId, @Param("userId") Long userId);

    int updateReflection(@Param("executionRecordId") Long executionRecordId, @Param("userId") Long userId,
                         @Param("supportLevel") String supportLevel, @Param("stuckStep") String stuckStep,
                         @Param("blockerKind") String blockerKind, @Param("note") String note);

    /**
     * 기록 화면용 조회. 기록 자체에는 제목이 없으므로(무엇을 했는지는 실행 조각이 안다)
     * execution_items를 조인해 제목·날짜·프로젝트를 함께 내려준다. 계획 밖 결과
     * (execution_item_id IS NULL)도 빠지지 않도록 LEFT JOIN을 쓴다.
     */
    List<ExecutionRecordResponse> findByUserIdAndDateRange(@Param("userId") Long userId,
                                                            @Param("startDate") LocalDate startDate,
                                                            @Param("endDate") LocalDate endDate);

    /**
     * 주어진 실행 조각들의 기록 전체. 회고가 항목별로 recorded_at DESC 최신 1건을 고르고
     * 건수(recordCount)도 함께 내려주기 위해 전량을 가져온다 — 항목 수가 계획 하나 분량
     * (최대 30개)이므로 SQL에서 윈도우 함수로 1건만 뽑는 복잡도를 들일 이유가 없다.
     */
    List<ExecutionRecord> findByExecutionItemIds(
            @Param("userId") Long userId,
            @Param("executionItemIds") List<Long> executionItemIds
    );

    /**
     * 자리 기록(분량 사실층)의 원재료. 주어진 과목들의, 시각이 정해져 있던 실행 조각 중 기간 안에 시작한 것을
     * 기록 전부와 함께 돌려준다(최신 1건 고르기와 쓸 수 있는 기록인지 판단은 서비스가 한다). 요일·시간대도 서비스가 거른다 —
     * 지난 4주 한 사용자 분량이라 SQL에서 요일 함수를 쓸 이유가 없다(DB 방언에도 묶이지 않는다).
     */
    List<SlotHistoryRow> findSlotHistoryRows(
            @Param("userId") Long userId,
            @Param("courseIds") List<Long> courseIds,
            @Param("fromInclusive") LocalDateTime fromInclusive,
            @Param("toExclusive") LocalDateTime toExclusive
    );
}
