package com.jungwoo.project.memo.ai;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 백그라운드 기억 정리 폴러(설계 22번 §11). 1분마다 임대가 지난 실행을 닫고, 정리할 때가 된 사용자를 골라 전용 실행기에 넘긴다.
 *
 * <p>"정리할 때"는 DB가 정한다: 대상이 있고, 대상의 마지막 변경이 30분 지났고, 실행 중인 정리·30분 안의 실패가 없고, 오늘 30번 미만.
 * 같은 판단을 시작 트랜잭션이 사용자 잠금 아래에서 다시 하므로 여러 서버가 같은 DB를 봐도 중복 실행·한도 초과가 없다.
 *
 * <p>실행기는 자료 분석·프로젝트 정리와 나누어 쓴다 — 기억 정리의 긴 모델 호출이 사용자가 기다리는 정리 작업의 자리를 차지하지 않게.
 */
@Slf4j
@Component
public class MemoryCleanupScheduler {

    private final MemoryCleanupService service;
    private final MemoryCleanupRunner runner;
    private final AiConsultationClient aiClient;
    private final ThreadPoolTaskExecutor executor;

    @Value("${memory.cleanup.worker.enabled:true}")
    boolean enabled = true;

    @Value("${memory.cleanup.worker.concurrency:1}")
    int concurrency = 1;

    private final AtomicInteger inFlight = new AtomicInteger();
    private final Set<Long> running = ConcurrentHashMap.newKeySet();
    private final String owner = "memory-cleanup-" + UUID.randomUUID().toString().substring(0, 8);

    public MemoryCleanupScheduler(MemoryCleanupService service, MemoryCleanupRunner runner,
                                  AiConsultationClient aiClient,
                                  @Qualifier("memoryCleanupExecutor") ThreadPoolTaskExecutor executor) {
        this.service = service;
        this.runner = runner;
        this.aiClient = aiClient;
        this.executor = executor;
    }

    @Scheduled(fixedDelayString = "${memory.cleanup.worker.poll-ms:60000}",
            initialDelayString = "${memory.cleanup.worker.initial-delay-ms:45000}")
    public void tick() {
        if (!enabled || !aiClient.isConfigured()) {
            return;
        }
        try {
            int closed = service.expireLeases();
            if (closed > 0) {
                log.info("기억 정리: 임대가 지난 실행 {}개를 닫았다", closed);
            }
        } catch (Exception e) {
            log.warn("기억 정리: 임대 확인 실패 — {}", e.getClass().getSimpleName());
        }
        int free = Math.max(1, concurrency) - inFlight.get();
        if (free <= 0) {
            return;
        }
        List<Long> due;
        try {
            due = service.dueUsers(free);
        } catch (Exception e) {
            log.warn("기억 정리: 대상 사용자 조회 실패 — {}", e.getClass().getSimpleName());
            return;
        }
        for (Long userId : due) {
            if (inFlight.get() >= Math.max(1, concurrency) || !running.add(userId)) {
                continue;
            }
            inFlight.incrementAndGet();
            try {
                executor.execute(() -> {
                    try {
                        MemoryCleanupRunner.Result result = runner.run(userId, owner);
                        if (result != MemoryCleanupRunner.Result.NOTHING) {
                            log.info("기억 정리: userId={}, 결과={}", userId, result);
                        }
                    } catch (Exception e) {
                        log.error("기억 정리 실행 중 처리되지 않은 예외: userId={}", userId, e);
                    } finally {
                        running.remove(userId);
                        inFlight.decrementAndGet();
                    }
                });
            } catch (RejectedExecutionException e) {
                // 스레드가 다 찼다. 다음 확인이 다시 고른다(아직 실행 행을 만들지 않았다).
                running.remove(userId);
                inFlight.decrementAndGet();
            }
        }
    }

    /** 테스트·진단용. */
    public int inFlight() {
        return inFlight.get();
    }

    /**
     * 기억 정리 전용 실행기. 큐는 0 — 대기열은 DB(정리할 때가 된 사용자)가 맡는다. 스레드가 비었을 때만 넘긴다.
     */
    @Configuration
    static class WorkerConfig {

        @Bean(name = "memoryCleanupExecutor")
        ThreadPoolTaskExecutor memoryCleanupExecutor(@Value("${memory.cleanup.worker.concurrency:1}") int concurrency) {
            ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
            executor.setCorePoolSize(Math.max(1, concurrency));
            executor.setMaxPoolSize(Math.max(1, concurrency));
            executor.setQueueCapacity(0);
            executor.setThreadNamePrefix("memory-cleanup-");
            executor.setWaitForTasksToCompleteOnShutdown(false);
            executor.setAwaitTerminationSeconds(5);
            executor.initialize();
            return executor;
        }
    }
}
