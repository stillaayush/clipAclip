package com.clipaclip.api;

import java.io.IOException;
import java.time.Duration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
public class JobCleanupScheduler {
    private static final Logger LOGGER = LoggerFactory.getLogger(JobCleanupScheduler.class);

    private final JobService jobService;
    private final long retentionHours;

    public JobCleanupScheduler(
            JobService jobService,
            @Value("${clipaclip.cleanup.retention-hours:24}") long retentionHours) {
        if (retentionHours < 1) {
            throw new IllegalArgumentException("Job cleanup retention must be at least one hour.");
        }
        this.jobService = jobService;
        this.retentionHours = retentionHours;
    }

    @Scheduled(fixedDelayString = "${clipaclip.cleanup.interval-ms:3600000}")
    public void cleanupExpiredJobs() throws IOException {
        int removed = jobService.cleanExpiredJobs(Duration.ofHours(retentionHours));
        if (removed > 0) {
            LOGGER.info("Removed {} expired clipAclip job folder(s).", removed);
        }
    }
}
