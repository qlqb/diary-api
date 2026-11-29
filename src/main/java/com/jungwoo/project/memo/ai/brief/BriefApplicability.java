package com.jungwoo.project.memo.ai.brief;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Objects;

/**
 * "이번 초안"(THIS_DRAFT) 합의가 지금 만드는 초안에 적용되는가 — 순수 판정.
 *
 * <p>(2026-11-19) 예전에는 합의가 묶인 초안 흐름(처음 만든 초안 id)과 지금 초안의 흐름이 같을 때만 적용했다. 그래서 대화에서
 * "다시 만들어줘"로 만든 초안, 초안을 버리고 다시 요청한 초안은 새 흐름이라 합의를 받지 못했고, 사용자가 말한 범위가 빠진
 * 초안이 나왔다(대화 2170). 합의는 특정 초안의 속성이 아니라 <b>그 계획에 대한 사용자의 뜻</b>이다. 그래서 같은 대화에서
 * 같은 기간을 대상으로 만드는 초안에는 흐름이 달라도 적용한다.
 *
 * <p>정책: 한 대화에서 같은 기간을 대상으로 만드는 초안들은 같은 계획으로 본다. 같은 대화·같은 기간에 서로 독립인 계획 두 개는
 * 지원하지 않는다(합의를 공유한다). 다른 기간의 계획에는 적용하지 않는다 — "이번 주만 영어 제외"가 다음 주 계획으로 넘어가던
 * 문제(13번 11.1)는 그대로 막힌다.
 *
 * <pre>
 * 1. 아직 어떤 초안에도 묶이지 않은 합의(flowProposalId 없음)
 *      말한 지 unboundMaxAgeDays일 이내            → 적용(다음 초안이 묶는다)
 *      그보다 오래됨                               → 적용 안 함(오래된 미결 합의가 엉뚱한 계획에 섞이지 않게)
 * 2. 같은 흐름에 묶인 합의                         → 적용(화면의 다시 만들기)
 * 3. 다른 흐름에 묶인 합의 — 그 흐름의 계획 기간을 안다
 *      요청 기간을 전부 덮는다                      → 적용
 *      일부만 겹친다                               → 적용 + "원래 …에만 적용" 꼬리표
 *      겹치지 않지만 다음 날 하루짜리 요청이고,
 *      지금이 그 다음 날 00:00 이후·경계 시각 전이다  → 적용 + 꼬리표(자정을 넘겨 이어지는 같은 계획)
 *      그 밖                                      → 적용 안 함
 * 4. 다른 흐름에 묶였는데 그 흐름의 기간을 모른다    → 적용 안 함(예전 규칙 그대로)
 * </pre>
 *
 * <p>경계 시각(cutoff)은 호출부가 정한다: 그 계획에서 말한 공부 시간이 자정을 넘으면 그 끝, 아니면 다음 날 새벽의 고정 시각.
 * 경계는 배타다 — 정확히 그 시각이면 새 날이다. 지금 시각(now)은 3번의 "자정을 넘겨 이어지는 계획"과 1번의 오래됨 판정에만
 * 쓴다. 과거·미래 기간을 요청해도 겹침만으로 판정하며, 지금 시각으로 합의를 만료시키지 않는다.
 */
public final class BriefApplicability {

    public enum Verdict { APPLY, APPLY_WITH_NOTE, SKIP }

    /** 건너뛴 이유(로그 요약용). 적용했으면 null. */
    public static final String SKIP_STALE_UNBOUND = "STALE_UNBOUND";
    public static final String SKIP_OTHER_FLOW = "OTHER_FLOW";
    public static final String SKIP_OTHER_PERIOD = "OTHER_PERIOD";

    /**
     * @param note   일부만 해당할 때 모델과 사용자에게 보일 꼬리표. 전부 해당하면 null
     * @param reason 적용하지 않은 이유. 적용했으면 null
     */
    public record Decision(Verdict verdict, String note, String reason) {
        public static final Decision APPLY = new Decision(Verdict.APPLY, null, null);

        public static Decision note(String note) {
            return new Decision(Verdict.APPLY_WITH_NOTE, note, null);
        }

        public static Decision skip(String reason) {
            return new Decision(Verdict.SKIP, null, reason);
        }

        public boolean applies() {
            return verdict != Verdict.SKIP;
        }
    }

    /** 합의가 묶인 초안 흐름의 계획 기간. */
    public record Period(LocalDate start, LocalDate end) {
        public boolean known() {
            return start != null && end != null && !end.isBefore(start);
        }
    }

    private BriefApplicability() {
    }

    /**
     * @param flowRoot          지금 만드는 초안 흐름의 처음 초안 id. 새 초안이면 null
     * @param boundPeriod       합의가 묶인 흐름의 계획 기간. 모르면 null
     * @param from              요청 기간의 첫날
     * @param to                요청 기간의 마지막 날
     * @param now               지금(사용자 시간대). 모르면 null — 그때는 시각이 필요한 판정을 하지 않는다
     * @param cutoff            합의한 계획의 "하루"가 끝나는 시각(배타). 모르면 null
     * @param unboundMaxAgeDays 묶이지 않은 합의를 적용하는 최대 일수
     */
    public static Decision thisDraft(PlanBriefItem item, Long flowRoot, Period boundPeriod, LocalDate from, LocalDate to,
                                     LocalDateTime now, LocalDateTime cutoff, int unboundMaxAgeDays) {
        if (item.flowProposalId() == null) {
            // 말한 날을 모르거나(옛 항목) 미래로 적혀 있으면 오래됐다고 볼 근거가 없다 — 적용한다.
            if (now != null && item.saidOn() != null
                    && item.saidOn().isBefore(now.toLocalDate().minusDays(Math.max(0, unboundMaxAgeDays)))) {
                return Decision.skip(SKIP_STALE_UNBOUND);
            }
            return Decision.APPLY;
        }
        if (item.flowProposalId() != null && Objects.equals(item.flowProposalId(), flowRoot)) {
            return Decision.APPLY;
        }
        if (boundPeriod == null || !boundPeriod.known() || from == null || to == null) {
            return Decision.skip(SKIP_OTHER_FLOW);
        }
        boolean overlaps = !boundPeriod.end().isBefore(from) && !boundPeriod.start().isAfter(to);
        if (overlaps) {
            boolean covers = !boundPeriod.start().isAfter(from) && !boundPeriod.end().isBefore(to);
            return covers ? Decision.APPLY : Decision.note(originalRange(boundPeriod) + "에만 적용");
        }
        LocalDate nextDay = boundPeriod.end().plusDays(1);
        boolean nextDayOnly = from.equals(to) && from.equals(nextDay);
        if (nextDayOnly && now != null && cutoff != null
                && !now.isBefore(nextDay.atStartOfDay()) && now.isBefore(cutoff)) {
            return Decision.note(originalRange(boundPeriod) + "에 적용 — 자정을 넘겨 이어서 하는 계획");
        }
        return Decision.skip(SKIP_OTHER_PERIOD);
    }

    /**
     * 계획 만들기 버튼으로 생긴 약한 승인이 이 초안에 해당하는가.
     *
     * <p>말로 받아들인 합의보다 좁게 본다. 사용자가 본 것은 그 카드의 계획 하나이므로 <b>요청 기간이 승인한 카드의 기간과 정확히
     * 같을 때만</b> 적용한다 — 더 넓은 기간, 더 좁은 기간, 일부만 겹치는 기간의 계획에는 넘어가지 않는다. 자정을 넘겨 이어서
     * 하는 다음 날 계획에도 넘기지 않는다: 그 요청이 정말 같은 계획의 연속인지 서버가 알 수 없고, 연속이라면 그날의 제안 카드가
     * 전제를 다시 보여 줘 사용자가 다시 누르게 된다.
     *
     * @param approved 누른 카드의 계획 기간
     */
    public static Decision implicit(Period approved, LocalDate from, LocalDate to) {
        if (approved != null && approved.known() && approved.start().equals(from) && approved.end().equals(to)) {
            return Decision.APPLY;
        }
        return Decision.skip(SKIP_OTHER_PERIOD);
    }

    /** 꼬리표의 날짜는 구조 그대로(ISO) 적는다 — 모델이 어느 날짜에만 해당하는지 헷갈리지 않게. */
    static String originalRange(Period period) {
        return "원래 " + period.start() + "~" + period.end();
    }
}
