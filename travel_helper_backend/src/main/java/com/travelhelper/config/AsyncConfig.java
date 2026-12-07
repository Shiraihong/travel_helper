package com.travelhelper.config;

import java.util.concurrent.Executor;
import java.util.concurrent.ThreadPoolExecutor;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

/**
 * 异步任务线程池。
 *
 * <p>只给「聊天后抽取偏好」用：小池子、有界队列、队列满时丢最旧的任务，
 * 保证抽取是 best-effort，绝不阻塞或拖慢聊天请求。
 */
@Configuration
@EnableAsync
public class AsyncConfig {

    public static final String PREFERENCE_EXTRACTION_EXECUTOR = "preferenceExtractionExecutor";

    @Bean(name = PREFERENCE_EXTRACTION_EXECUTOR)
    public Executor preferenceExtractionExecutor() {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(1);
        executor.setMaxPoolSize(2);
        executor.setQueueCapacity(200);
        executor.setThreadNamePrefix("pref-extract-");
        executor.setRejectedExecutionHandler(new ThreadPoolExecutor.DiscardOldestPolicy());
        executor.setWaitForTasksToCompleteOnShutdown(true);
        executor.setAwaitTerminationSeconds(10);
        executor.initialize();
        return executor;
    }
}
