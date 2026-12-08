package com.jungwoo.project.memo.ai;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.jungwoo.project.memo.ai.domain.UsageResultStatus;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 백그라운드 기억 정리 한 번(설계 22번 §11): 시작(DB) → 출처 대화 읽기 → 모델 호출(트랜잭션 밖) → 반영(DB). 모델 오류·응답 해석 실패는
 * 실행을 FAILED로 닫고 아무것도 바꾸지 않는다 — 30분 뒤 다시 한다(호출마다 하루 한도에 센다).
 *
 * <p>사용량은 호출마다 {@code ai_usage_logs}(feature {@value #FEATURE})에 남는다. 상담 한도에는 세지 않는다 — 사용자가 부른 호출이
 * 아니고, 실행 수는 정리의 하루 한도가 막는다.
 */
@Slf4j
@Component
public class MemoryCleanupRunner {

    public static final String FEATURE = "MEMORY_CLEANUP";

    public enum Result {
        /** 시작하지 않았다(대상 없음, 대기 중, 한도). */
        NOTHING,
        DONE,
        FAILED,
        /** 임대를 잃어 결과를 버렸다. */
        LOST
    }

    private final MemoryCleanupService service;
    private final AiConsultationClient aiClient;
    private final AiUsageLimitService usage;
    private final ObjectMapper objectMapper = new ObjectMapper();

    /** 정리에 쓸 모델. 비우면 전역 모델(spring.ai.openai.chat.model). */
    @Value("${ai.memory.cleanup-model:}")
    String model = "";

    @Value("${spring.ai.openai.chat.model:gpt-5.6-luna}")
    String defaultModel = "gpt-5.6-luna";

    /** 출력 한도. 추론 모델은 생각에도 이 한도를 쓴다 — 대상 60개의 판정이 잘리지 않게 넉넉히. */
    @Value("${ai.memory.cleanup-max-completion-tokens:16000}")
    int maxCompletionTokens = 16000;

    /** 모델 호출 제한 시간. 임대(memory.cleanup.lease-seconds)보다 짧아야 한다. */
    @Value("${ai.memory.cleanup-timeout-seconds:300}")
    int timeoutSeconds = 300;

    @Value("${ai.context.default-time-zone:Asia/Seoul}")
    String timeZone = "Asia/Seoul";

    public MemoryCleanupRunner(MemoryCleanupService service, AiConsultationClient aiClient,
                               AiUsageLimitService usage) {
        this.service = service;
        this.aiClient = aiClient;
        this.usage = usage;
    }

    /** 한 사용자를 한 번 정리한다. */
    public Result run(Long userId, String owner) {
        String modelName = modelName();
        MemoryCleanupService.Snapshot snap = service.start(userId, owner, modelName);
        if (snap == null) {
            return Result.NOTHING;
        }
        String prompt;
        try {
            prompt = MemoryCleanupPrompt.user(snap, service.loadSources(snap), today());
        } catch (Exception e) {
            log.warn("기억 정리: 입력을 만들지 못했다. userId={}, runId={}, {}", userId, snap.runId(),
                    e.getClass().getSimpleName());
            safeFail(snap, "INPUT", e.getClass().getSimpleName());
            return Result.FAILED;
        }
        List<MemoryCleanupService.Decision> decisions;
        try {
            decisions = call(userId, snap.runId(), prompt, modelName);
        } catch (CleanupFailure f) {
            log.warn("기억 정리 실패: userId={}, runId={}, {}", userId, snap.runId(), f.getMessage());
            safeFail(snap, f.code, f.getMessage());
            return Result.FAILED;
        }
        try {
            MemoryCleanupService.Applied applied = service.apply(snap, decisions);
            return applied.lost() ? Result.LOST : Result.DONE;
        } catch (Exception e) {
            // 반영 트랜잭션은 통째로 되돌려졌다. 실행만 실패로 닫는다.
            log.error("기억 정리: 반영 중 오류 — 아무것도 바꾸지 않았다. userId={}, runId={}", userId, snap.runId(), e);
            safeFail(snap, "APPLY", e.getClass().getSimpleName());
            return Result.FAILED;
        }
    }

    private void safeFail(MemoryCleanupService.Snapshot snap, String code, String message) {
        try {
            service.fail(snap, code, message);
        } catch (Exception e) {
            // 닫지 못한 실행은 임대가 지나면 다음 확인이 닫는다.
            log.warn("기억 정리: 실패 기록을 남기지 못했다. runId={}, {}", snap.runId(), e.getClass().getSimpleName());
        }
    }

    /** 모델을 한 번 부르고 판정을 읽는다. 사용량은 성공·실패 모두 남긴다. */
    List<MemoryCleanupService.Decision> call(Long userId, Long runId, String prompt, String modelName) {
        StringBuilder text = new StringBuilder();
        AtomicReference<Usage> lastUsage = new AtomicReference<>();
        AtomicReference<String> finishReason = new AtomicReference<>();
        long startedAt = System.currentTimeMillis();
        try {
            aiClient.streamTurn(MemoryCleanupPrompt.SYSTEM, prompt, maxCompletionTokens, override())
                    .timeout(Duration.ofSeconds(timeoutSeconds))
                    .doOnNext(r -> {
                        String t = AiChatResponseUtils.extractText(r);
                        if (t != null) {
                            text.append(t);
                        }
                        Usage u = AiChatResponseUtils.extractUsage(r);
                        if (u != null) {
                            lastUsage.set(u);
                        }
                        String reason = AiChatResponseUtils.extractFinishReason(r);
                        if (reason != null) {
                            finishReason.set(reason);
                        }
                    })
                    .blockLast(Duration.ofSeconds(timeoutSeconds + 5L));
        } catch (Exception e) {
            record(userId, runId, modelName, lastUsage.get(), UsageResultStatus.FAILED, e.getClass().getSimpleName(),
                    startedAt);
            throw new CleanupFailure("MODEL_ERROR", "모델 호출 실패: " + e.getClass().getSimpleName());
        }
        if (AiChatResponseUtils.isTruncatedByTokenLimit(finishReason.get())) {
            record(userId, runId, modelName, lastUsage.get(), UsageResultStatus.FAILED, "TRUNCATED", startedAt);
            throw new CleanupFailure("TRUNCATED", "응답이 출력 한도에서 잘렸다");
        }
        List<MemoryCleanupService.Decision> decisions = MemoryCleanupPrompt.parse(text.toString(), objectMapper);
        if (decisions == null) {
            record(userId, runId, modelName, lastUsage.get(), UsageResultStatus.FAILED, "BAD_JSON", startedAt);
            throw new CleanupFailure("BAD_JSON", "판정 응답을 읽지 못했다");
        }
        record(userId, runId, modelName, lastUsage.get(), UsageResultStatus.SUCCESS, null, startedAt);
        return decisions;
    }

    /** 사용량 기록. 기록이 실패해도 정리는 그대로 이어 가거나 실패로 닫는다(실행이 임대 기한까지 열린 채 남지 않게). */
    private void record(Long userId, Long runId, String modelName, Usage u, UsageResultStatus status, String errorCode,
                        long startedAt) {
        try {
            usage.record(userId, null, null, modelName,
                    AiChatResponseUtils.safeTokenCount(u, true), null, AiChatResponseUtils.safeTokenCount(u, false),
                    status, errorCode == null ? null : MemoryCleanupService.cut(errorCode, 20), FEATURE, null,
                    "memory-cleanup-" + runId,
                    (int) Math.min(Integer.MAX_VALUE, System.currentTimeMillis() - startedAt));
        } catch (Exception e) {
            log.warn("기억 정리: 사용량을 기록하지 못했다. runId={}, {}", runId, e.getClass().getSimpleName());
        }
    }

    private String override() {
        return model == null || model.isBlank() ? null : model.strip();
    }

    String modelName() {
        String o = override();
        return o != null ? o : defaultModel;
    }

    LocalDate today() {
        try {
            return LocalDate.now(ZoneId.of(timeZone));
        } catch (Exception e) {
            return LocalDate.now(ZoneId.of("Asia/Seoul"));
        }
    }

    /** 모델 호출·응답 해석 실패. 실행을 FAILED로 닫는다. */
    static final class CleanupFailure extends RuntimeException {

        final String code;

        CleanupFailure(String code, String message) {
            super(message);
            this.code = code;
        }
    }
}
