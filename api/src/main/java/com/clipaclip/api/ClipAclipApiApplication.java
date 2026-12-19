package com.clipaclip.api;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;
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
    TaskExecutor jobExecutor() {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(2);
        executor.setMaxPoolSize(4);
        executor.setQueueCapacity(50);
        executor.setThreadNamePrefix("clipaclip-job-");
        executor.setWaitForTasksToCompleteOnShutdown(true);
        return executor;
    }
}
