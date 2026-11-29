package com.jungwoo.project.memo.ai;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 계획 proposal item을 만드는 두 경로(전용 계획 생성 PlanDraftService, 대화 경로
 * OpenAiConsultationClient.SYSTEM_PROMPT)가 같은 항목 품질 규칙을 실어야 한다는 계약.
 *
 * 여기서 보는 것은 규칙 문구가 최종 프롬프트에 실렸는지까지다. 모델이 그 규칙을 지키는지는
 * 단위 테스트로 단정하지 않는다 — 서버 재기동 후 기존 요청으로 수동 비교한다.
 *
 * 조각은 줄바꿈을 타지 않게 골랐다. 두 프롬프트의 들여쓰기가 달라도 같은 자리에서 줄이
 * 접히도록 원문을 맞춰 두었으므로, 한쪽만 고치면 이 테스트가 깨진다 — 그게 의도다.
 */
public final class PlanItemPromptRules {

    private PlanItemPromptRules() {
    }

    public static final List<String> SHARED_PHRASES = List.of(
            // 구체적인 행동
            "앉아서 바로 시작할 수 있는 학습 행동이어야",
            "과목·대상·행동이 드러나야 하고",
            // 확인 가능한 완료 기준(형식까지)
            "확인 가능한 완료 기준을 \"행동 · 완료: 기준\" 형식으로 적는다",
            // 다시 판단하게 만드는 표현 금지
            "\"복습 및 실습\"처럼 무엇을 할지 사용자가 다시 판단해야",
            "나쁜 예: 제목 \"자료구조 핵심 복습\", description \"교재 진도 정리\"",
            "좋은 예: 제목 \"자료구조 · 반복문 코드의 Big-O 판단\"",
            // 근거 없는 출처 표현 금지
            "자료 파일명·교재 장·쪽수·\"같은 출처\"처럼 거기 없는 출처 표현을 만들지 않는다",
            "근거가 없으면 출처를 적지 않는다",
            // 요청하지 않은 관리 작업 금지
            "\"전체 학습 구조 설계\", \"기본 학습목록 만들기\", \"커리큘럼 정리\"",
            "관리 작업은 사용자가",
            "요청했을 때만 만든다",
            "계획 요청은 학습 실행 항목을 달라는 뜻이다"
    );

    public static void assertCarriesRules(String prompt) {
        for (String phrase : SHARED_PHRASES) {
            assertThat(prompt).as("프롬프트에 규칙 조각이 있어야 한다: %s", phrase).contains(phrase);
        }
    }

    /**
     * 소요 시간 규칙. 결과가 60·90분에 몰린 원인은 "목표 시간 합이 목표 근처가 되게 하라"와
     * "잘게 쪼개지 마라"가 합쳐져 적은 개수로 목표를 채우게 한 데 있었다(5개 × 60분 = 목표
     * 300분). 목표를 예산으로 읽게 하고, 작업 성격별 참고 범위와 15분 우선을 준다.
     * 5~120분 서버 검증(AiProposalService)은 그대로다.
     * (2026-11-28) 예전에는 "목표 시간은 소진할 할당량이 아니라 예산 — 목표를 채우려고 항목 시간을 늘리지 않는다"를 실었다.
     * 강도별로 분량을 채우는 계획(fb4bedf)과 반대라 지웠다. 이제는 "더 채워야 하면 한 항목을 늘리지 말고 항목을 더한다"를 본다.
     */
    public static final List<String> DURATION_PHRASES = List.of(
            "항목 길이는 실제 행동과 완료 기준에 필요한 시간으로 정한다",
            // 분량은 한 항목을 늘리지 않고 항목을 더해 채운다
            "분량을 더 채워야 하면 한 항목의 시간을",
            "서로 다른 행동의 항목을 더한다",
            // 의미 없는 쪼개기·억지 합치기 금지
            "같은 행동을 의미 없이 쪼개 항목 수만 늘리지 않고",
            "한 항목에 합치지도 않는다",
            // 다양한 참고 범위
            "짧은 회수·환경 확인 15~30분",
            "수업 직후 핵심 복습 20~40분",
            "실습 30~45분, 개념 이해와 문제 풀이 45~90분",
            // 15분 우선
            "15분을 우선한다",
            "15분 미만은 사용자가 명시했거나 작업상 필요한 경우에만 쓴다"
    );

    /**
     * (2026-11-28) 기간 계획 생성 프롬프트는 대화 경로와 갈라졌다. 상위 모델(sol)로 바꾸면서 생성을 막던 규칙("지어내지 마라",
     * 관리 작업 금지, 소형 모델용 길이 참고표)을 계획 경로에서만 걷어냈다 — 대화 경로는 위 SHARED_PHRASES를 그대로 지킨다.
     * 계획 경로가 지켜야 하는 것은 아래다: 구체적인 행동과 완료 기준, 원문에 없는 출처·문제를 지어내지 않는 정직성, 그리고
     * 모델이 날짜·시각을 직접 정하되 빈 시간·겹침·생활 조건(사용자가 말한 것 우선)을 지키는 것.
     */
    public static final List<String> PLAN_PHRASES = List.of(
            // 구체적인 행동과 완료 기준
            "앉아서 바로 시작할 수 있는 구체적인 학습 행동이다",
            "\"행동 1~3개 · 완료: 확인 가능한 기준\" 형식이다",
            "\"개념 정리\", \"복습\"처럼 무엇을 할지",
            // 정직성: 원문에 없는 출처·문제를 지어내지 않는다
            "쪽수·문제 번호·예제를 자료에 있는 것처럼 쓰지 않는다",
            "읽지 않은 자료를 읽은 척하지 않는다",
            // 자료가 없어도 비우지 않고, 추정은 밝힌다
            "자료가 없거나 부족해도 계획을 비우지 않는다",
            "assumptions에",
            // 날짜·시각을 직접 정한다
            "모든 새 항목에 scheduledDate와 startTime을 넣는다",
            "항목끼리 겹치지 않게",
            "30분 이상 뒤부터",
            "첫날에 몰지 않는다",
            // 언제 할지는 사용자가 말한 것을 따르고, 가정은 밝힌다 (2026-11-29 문구 변경)
            "언제 할지 사용자가 말한 것",
            "시간에 대해 가정한 것",
            "\"timeReason\""
    );

    /** 계획 경로에서 걷어낸 생성 억제 문구. 다시 들어오면 빈 계정에서 계획이 0개가 된다(2026-11-28 실험: sol 0개). */
    public static final List<String> PLAN_REMOVED_PHRASES = List.of(
            "학습 항목에 없는 것을 지어내지 마라",
            "억지로 채우지 말고 적게 제안하라",
            "대부분은 null로 두어라 — 날짜는 나중에 배치된다",
            "만들 학습 행동이 정말 하나도 없을 때만 items를 비우고"
    );

    public static void assertCarriesPlanRules(String systemPrompt) {
        for (String phrase : PLAN_PHRASES) {
            assertThat(systemPrompt).as("계획 프롬프트에 규칙 조각이 있어야 한다: %s", phrase).contains(phrase);
        }
    }

    public static void assertCarriesDurationRules(String prompt) {
        for (String phrase : DURATION_PHRASES) {
            assertThat(prompt).as("프롬프트에 소요 시간 규칙 조각이 있어야 한다: %s", phrase).contains(phrase);
        }
    }
}
