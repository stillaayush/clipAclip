package com.clipaclip.api;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.task.TaskExecutor;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

@SpringBootApplication
@EnableScheduling
public class ClipAclipApiApplication {
    private static final Logger LOGGER =
            LoggerFactory.getLogger(ClipAclipApiApplication.class);

    public static void main(String[] args) {
        ConfigurableApplicationContext context =
                SpringApplication.run(ClipAclipApiApplication.class, args);
        if ("CLIP2026".equals(context.getEnvironment().getProperty("clipaclip.access-code"))) {
            LOGGER.warn(
                    "CLIPACLIP_ACCESS_CODE is using the default value CLIP2026. "
                            + "Set a private access code before exposing the studio.");
        }
    }

    @Bean("jobExecutor")
    TaskExecutor jobExecutor(
            @Value("${clipaclip.jobs.max-concurrent:1}") int maxConcurrent,
            @Value("${clipaclip.jobs.queue-capacity:50}") int queueCapacity) {
        if (maxConcurrent < 1 || queueCapacity < 1) {
            throw new IllegalArgumentException("Job concurrency and queue capacity must be at least one.");
        }
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(maxConcurrent);
        executor.setMaxPoolSize(maxConcurrent);
        executor.setQueueCapacity(queueCapacity);
        executor.setThreadNamePrefix("clipaclip-job-");
        executor.setWaitForTasksToCompleteOnShutdown(true);
        return executor;
    }
}
