package com.jungwoo.project.memo.ai;

import com.jungwoo.project.memo.execution.ExecutionItemMapper;
import com.jungwoo.project.memo.execution.domain.ExecutionItem;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.TextStyle;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * [일정표에서 고른 일정] — 사용자가 일정 탭의 일정표에서 끌어서·눌러서 고른 실행 항목들을 상담 프롬프트에 싣는다.
 *
 * <p>화면은 입력창에 "고른 일정 12개를 12/6까지 다시 배치해줘"라고만 적는다. 그 "12개"가 무엇인지는 화면만 안다 — 화면이 턴 요청에
 * 실어 보낸 id 목록(AiMessageRequest.selectedExecutionItemIds)과 기간 끝(replanUntilDate)으로 한 블록을 만든다. 이게 없으면 도구
 * 단계가 find_tasks로 대상을 다시 짐작해야 하고, 고르지 않은 일정까지 건드리거나 고른 것을 빠뜨린다.
 *
 * <p>모델을 부르지 않고 아무것도 쓰지 않는다. 화면이 보낸 id는 믿지 않는다 — 요청한 사용자의 지우지 않은 항목만 싣고, 나머지는
 * 몇 개가 빠졌는지만 적는다. 실을 것이 하나도 없으면 블록이 없다(상담은 계속된다).
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class SelectedExecutionItemsContext {

    static final String HEADER = "[일정표에서 고른 일정]";

    /** 한 번에 싣는 항목 수의 상한. 넘는 것은 싣지 못한 개수로만 적는다. */
    static final int MAX_ITEMS = 60;

    private final ExecutionItemMapper executionItemMapper;

    /** (2026-12-08) 항목에 걸린 관계를 항목 줄에 적는다(설계 23번). 없으면(단위 테스트) 적지 않는다. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.jungwoo.project.memo.relation.ScheduleRelationService scheduleRelationService;

    /**
     * @param ids   화면이 보낸 항목 id들. 없으면 빈 문자열
     * @param until 다시 배치할 기간의 끝(포함). 없으면 그 줄을 적지 않는다
     * @param now   이 턴의 "지금"(사용자 시간대). 예정 시간이 지난 항목인지 표시하는 데 쓴다
     * @return 블록 문자열(줄바꿈으로 끝난다). 실을 수 없으면 빈 문자열
     */
    public String block(Long userId, List<Long> ids, LocalDate until, LocalDateTime now) {
        if (ids == null || ids.isEmpty()) {
            return "";
        }
        try {
            List<ExecutionItem> items = new ArrayList<>();
            int dropped = 0;
            for (Long id : new LinkedHashSet<>(ids)) {
                if (id == null) {
                    continue;
                }
                if (items.size() >= MAX_ITEMS) {
                    dropped++;
                    continue;
                }
                // 소유 확인은 조회 조건(user_id)이 한다. 남의 항목은 여기서 없는 것으로 나온다.
                ExecutionItem item = executionItemMapper.findByIdAndUserId(id, userId);
                if (item == null || Boolean.TRUE.equals(item.getIsDeleted())) {
                    dropped++;
                    continue;
                }
                items.add(item);
            }
            if (items.isEmpty()) {
                log.debug("고른 일정 블록 생략: 실을 항목이 없다. userId={}, 요청 {}개", userId, ids.size());
                return "";
            }
            return render(items, dropped, until, now,
                    AiWorkspaceContextBuilder.relationNotes(scheduleRelationService, userId, items, now));
        } catch (RuntimeException e) {
            log.warn("고른 일정 블록 생략: userId={}, {}", userId, e.getClass().getSimpleName());
            return "";
        }
    }

    static String render(List<ExecutionItem> items, int dropped, LocalDate until, LocalDateTime now) {
        return render(items, dropped, until, now, Map.of());
    }

    /** @param relationNotes (2026-12-08) 항목별 관계 한 줄. 비어 있으면 적지 않는다 */
    static String render(List<ExecutionItem> items, int dropped, LocalDate until, LocalDateTime now,
                         Map<Long, String> relationNotes) {
        List<ExecutionItem> sorted = new ArrayList<>(items);
        sorted.sort(Comparator
                .comparing(ExecutionItem::getScheduledDate, Comparator.nullsLast(Comparator.naturalOrder()))
                .thenComparing(ExecutionItem::getScheduledStartAt, Comparator.nullsLast(Comparator.naturalOrder()))
                .thenComparing(ExecutionItem::getExecutionItemId));
        int minutes = sorted.stream().mapToInt(i -> i.getExpectedMinutes() == null ? 0 : i.getExpectedMinutes()).sum();

        StringBuilder sb = new StringBuilder(HEADER)
                .append(" 사용자가 일정표에서 직접 고른 할 일 ").append(sorted.size()).append("개(합계 ").append(minutes)
                .append("분)다. 요청의 \"고른 일정\"은 이 항목들이다 — 다시 찾지 않고 #번호(executionItemId)로 가리킨다. ")
                .append("고르지 않은 일정은 그대로 둔다.\n");
        if (until != null) {
            sb.append("다시 배치할 기간: 지금부터 ").append(until).append('(')
                    .append(until.getDayOfWeek().getDisplayName(TextStyle.SHORT, Locale.KOREAN)).append(") 끝까지.\n");
        }
        for (ExecutionItem item : sorted) {
            sb.append(AiWorkspaceContextBuilder.renderExecutionLine(item, null, now,
                    relationNotes == null ? null : relationNotes.get(item.getExecutionItemId())));
        }
        if (dropped > 0) {
            sb.append("(화면이 보낸 것 중 ").append(dropped).append("개는 지워졌거나 찾을 수 없어 싣지 못했다)\n");
        }
        return sb.toString();
    }
}
