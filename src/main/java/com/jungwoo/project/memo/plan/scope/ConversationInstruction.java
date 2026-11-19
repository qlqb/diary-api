package com.jungwoo.project.memo.plan.scope;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 대화에서 계획을 요청할 때 계획 생성기에 넘기는 지시문 — 사용자가 직접 한 말의 묶음.
 *
 * <p>범위 추출(SCOPE)·자료 선택(SELECTION)·계획(PLAN) 세 단계가 <b>같은 이 지시문</b>을 받는다. 한 번 만들어 요청 맥락
 * (plan_request_json)에 그대로 저장되고, 다시 만들 때도 같은 것을 쓴다.
 *
 * <p>(2026-11-19) 예전에는 "최근 사용자 발언 8개"로 잘랐다. 대화가 길어지면 범위를 말한 발언이 창 밖으로 밀려나, 사용자가
 * "JSTL부터 역순으로"라고 했는데도 각 과목의 맨 앞 단원으로 초안이 나왔다(대화 2170). 지금은 개수가 아니라 글자 예산으로,
 * 최근 발언부터 담는다. 예산을 넘겨 빠진 발언과 길이 때문에 뒤가 잘린 발언이 있으면 그 수를 머리말에 적는다 — 생성기가
 * 그것을 읽어 초안에 "앞선 대화 일부를 보지 못했다"고 알린다. 조용히 잘라 놓고 다 본 것처럼 만들지 않는다.
 *
 * <p>형식은 {@link PlanScopeExtractor#CONVERSATION_HEADER}로 시작하는 머리말과, 발언마다 "- "로 시작하는 줄이다
 * ({@link PlanScopeExtractor#appendUtterance}). 인용 검증({@link PlanScopeExtractor#utteranceLines})이 이 형식에 기댄다.
 * 손실 안내는 첫 "- " 줄 앞의 머리말에만 쓴다 — 사용자 글은 "- " 줄과 그 아래 들여 쓴 줄에만 들어가므로, 사용자가 같은
 * 문장을 써도 서버 안내로 읽히지 않는다.
 */
public final class ConversationInstruction {

    /** 머리말의 둘째 문장. */
    static final String RULE = "여기서 정한 우선순위·제외 조건·집중할 과목을 따른다.";

    /** 잘린 발언 끝에 붙이는 표시. 원문에 없는 글이라 인용 근거가 되지 않는다(인용은 남은 앞부분에서만 맞는다). */
    static final String CUT_MARK = " …(뒤 생략)";

    private static final Pattern LOSS_LINE = Pattern.compile(
            "^\\(서버 안내: 앞선 발언 (\\d+)개는 길이 제한으로 싣지 않았고, (\\d+)개는 뒷부분을 잘랐다\\.\\)$");

    private ConversationInstruction() {
    }

    /**
     * 지시문에 담지 못한 것.
     *
     * @param omitted   예산 때문에 통째로 빠진 발언 수(오래된 쪽)
     * @param truncated 길이 상한 때문에 뒷부분이 잘린 발언 수
     */
    public record Loss(int omitted, int truncated) {
        public static final Loss NONE = new Loss(0, 0);

        public boolean any() {
            return omitted > 0 || truncated > 0;
        }
    }

    /** 만든 지시문과 그때의 손실. 발언이 하나도 없으면 text가 null이다. */
    public record Built(String text, Loss loss) {
    }

    /**
     * @param utterances        사용자가 직접 한 말, 오래된 것부터(버튼 자리표시·실패한 메시지는 이미 걸러진 목록)
     * @param budgetChars       발언 글자 수 합의 상한. 가장 최근 발언 하나는 이 예산을 넘어도 담는다
     * @param perUtteranceChars 발언 하나의 상한. 넘으면 앞부분을 남기고 뒤를 자른다
     */
    public static Built build(List<String> utterances, int budgetChars, int perUtteranceChars) {
        return build(utterances, budgetChars, perUtteranceChars, 0);
    }

    /**
     * @param earlierOmitted 이 목록에 들어오기도 전에 빠진 발언 수(대화를 읽는 조회 상한 밖). 예산으로 빠진 수에 더해 알린다 —
     *                       조회 상한 때문에 못 본 것도 "보지 못한 발언"이다
     */
    public static Built build(List<String> utterances, int budgetChars, int perUtteranceChars, int earlierOmitted) {
        List<String> said = utterances == null ? List.of()
                : utterances.stream().filter(u -> u != null && !u.isBlank()).map(String::strip).toList();
        if (said.isEmpty()) {
            if (earlierOmitted <= 0) {
                return new Built(null, Loss.NONE);
            }
            // 읽은 범위에는 발언이 없지만 조회 상한 밖에 발언이 있다 — 발언 없는 지시문으로라도 "보지 못했다"를 남긴다.
            Loss unseen = new Loss(earlierOmitted, 0);
            return new Built(new StringBuilder(PlanScopeExtractor.CONVERSATION_HEADER).append(RULE).append('\n')
                    .append("(서버 안내: 앞선 발언 ").append(earlierOmitted).append("개는 길이 제한으로 싣지 않았고, 0개는 뒷부분을 잘랐다.)\n")
                    .toString(), unseen);
        }
        int cap = Math.max(1, perUtteranceChars);
        List<String> kept = new ArrayList<>();
        int used = 0;
        int truncated = 0;
        int omitted = 0;
        for (int i = said.size() - 1; i >= 0; i--) {
            String text = said.get(i);
            boolean cut = text.length() > cap;
            String line = cut ? text.substring(0, cap).stripTrailing() + CUT_MARK : text;
            int length = Math.min(text.length(), cap);
            if (!kept.isEmpty() && used + length > budgetChars) {
                omitted = i + 1;
                break;
            }
            kept.add(0, line);
            used += length;
            if (cut) {
                truncated++;
            }
        }
        omitted += Math.max(0, earlierOmitted);
        Loss loss = new Loss(omitted, truncated);
        StringBuilder sb = new StringBuilder(PlanScopeExtractor.CONVERSATION_HEADER).append(RULE).append('\n');
        if (loss.any()) {
            sb.append("(서버 안내: 앞선 발언 ").append(omitted).append("개는 길이 제한으로 싣지 않았고, ")
                    .append(truncated).append("개는 뒷부분을 잘랐다.)\n");
        }
        for (String line : kept) {
            PlanScopeExtractor.appendUtterance(sb, line);
        }
        return new Built(sb.toString(), loss);
    }

    /**
     * 저장된 지시문에서 손실을 되읽는다. 대화 지시문이 아니거나(화면에서 쓴 글) 안내 줄이 없으면 손실 없음이다.
     * 안내는 첫 발언 줄("- ") 앞의 머리말에서만 찾는다.
     */
    public static Loss lossOf(String instruction) {
        if (instruction == null || !instruction.strip().startsWith(PlanScopeExtractor.CONVERSATION_HEADER.strip())) {
            return Loss.NONE;
        }
        for (String raw : instruction.split("\\R")) {
            if (raw.startsWith("- ")) {
                break;
            }
            Matcher m = LOSS_LINE.matcher(raw.strip());
            if (m.matches()) {
                try {
                    return new Loss(Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2)));
                } catch (NumberFormatException e) {
                    return Loss.NONE;
                }
            }
        }
        return Loss.NONE;
    }
}
