package com.jungwoo.project.memo.ai.change;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.List;
import java.util.Map;

/**
 * 화면(카드)과 재접속 복원이 쓰는 묶음 모양. 저장된 행에서 만든다 — 도구 호출을 다시 실행하지 않는다.
 *
 * @param blocked            기대는 항목이 선택에서 빠져 이 항목만으로는 적용할 수 없다
 * @param replacedBundleIds  이 묶음이 대체해 닫은 이전 묶음(만든 직후에만 채운다). 화면이 그 카드를 내린다
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record ChangeBundleView(Long bundleId, Long conversationId, Long sourceMessageId, String status, int revision,
                               List<Item> items, Map<String, Object> applyResult, List<Long> replacedBundleIds) {

    public ChangeBundleView(Long bundleId, Long conversationId, Long sourceMessageId, String status, int revision,
                            List<Item> items, Map<String, Object> applyResult) {
        this(bundleId, conversationId, sourceMessageId, status, revision, items, applyResult, null);
    }

    public ChangeBundleView withReplaced(List<Long> replaced) {
        return new ChangeBundleView(bundleId, conversationId, sourceMessageId, status, revision, items, applyResult,
                replaced == null || replaced.isEmpty() ? null : List.copyOf(replaced));
    }

    /**
     * @param move 옮기기 항목이면 원래 자리와 새 자리(2026-12-05). 화면이 날짜별로 묶고 일정표에 겹쳐 그리는 데 쓴다. 다른 변경은 null
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Item(Long itemId, int seq, String opType, String targetKey, String summary, List<Integer> dependsOn,
                       String origin, boolean selected, String status, String checkCode, String checkMessage,
                       boolean blocked, Map<String, Object> result, Move move) {
    }

    /** 할 일 옮기기의 원래 자리(검토 당시) → 새 자리. 적용한 뒤에도 그대로 남는다(검토 당시 값이라). */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Move(Long executionItemId, String title, Long courseId, Slot from, Slot to, String relationWarning) {

        public Move(Long executionItemId, String title, Long courseId, Slot from, Slot to) {
            this(executionItemId, title, courseId, from, to, null);
        }

        /**
         * (2026-12-08) 새 자리가 이 항목의 관계를 어기면 그 문장("자료구조 시험(12/8 화 14:00) 뒤예요", 설계 23번). 막지 않는다 —
         * 카드가 경고 한 줄로 보여 준다. 어기지 않으면 null(JSON에서 빠진다).
         */
        public Move withRelationWarning(String warning) {
            return new Move(executionItemId, title, courseId, from, to, warning);
        }
    }

    /**
     * @param date      yyyy-MM-dd
     * @param startTime HH:mm. 시각 미정이면 null
     * @param endTime   HH:mm. 자정에 끝나면 00:00
     * @param minutes   그 자리의 분량(모르면 null)
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Slot(String date, String startTime, String endTime, Integer minutes) {
    }

    public List<Long> selectedIds() {
        return items.stream().filter(Item::selected).map(Item::itemId).toList();
    }
}
