package com.pickeat.backend.global.config;

import java.util.concurrent.Executor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

@Slf4j
@Configuration
@EnableAsync
public class AsyncConfig {

    public static final String SSE_NOTIFICATION_EXECUTOR = "sseNotificationExecutor";

    private static final int CORE_POOL_SIZE = 2;
    private static final int MAX_POOL_SIZE = 4;
    private static final int QUEUE_CAPACITY = 500;
    private static final int AWAIT_TERMINATION_SECONDS = 10;

    @Bean(SSE_NOTIFICATION_EXECUTOR)
    public Executor sseNotificationExecutor() {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(CORE_POOL_SIZE);
        executor.setMaxPoolSize(MAX_POOL_SIZE);
        executor.setQueueCapacity(QUEUE_CAPACITY);
        executor.setThreadNamePrefix("sse-notify-");
        executor.setWaitForTasksToCompleteOnShutdown(true);
        executor.setAwaitTerminationSeconds(AWAIT_TERMINATION_SECONDS);

        // 큐가 가득 차면 알림을 버린다.
        // 기본 정책(AbortPolicy)은 제출 스레드인 커밋 스레드로 예외를 던져, 비동기로 분리한 의미가 사라진다.
        executor.setRejectedExecutionHandler((task, rejectingExecutor) ->
                log.warn("식당 갱신 알림 큐가 가득 차 알림을 폐기합니다. queueCapacity={}", QUEUE_CAPACITY));

        executor.initialize();
        return executor;
    }
}
