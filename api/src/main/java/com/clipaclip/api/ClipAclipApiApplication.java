package com.clipaclip.api;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.core.task.TaskExecutor;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableScheduling
public class ClipAclipApiApplication {

    public static void main(String[] args) {
        SpringApplication.run(ClipAclipApiApplication.class, args);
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
