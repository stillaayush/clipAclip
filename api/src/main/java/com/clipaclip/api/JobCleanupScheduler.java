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
    private final UploadService uploadService;
    private final long retentionHours;

    public JobCleanupScheduler(
            JobService jobService,
            UploadService uploadService,
            @Value("${clipaclip.cleanup.retention-hours:72}") long retentionHours) {
        if (retentionHours < 1) {
            throw new IllegalArgumentException("Job cleanup retention must be at least one hour.");
        }
        this.jobService = jobService;
        this.uploadService = uploadService;
        this.retentionHours = retentionHours;
    }

    @Scheduled(fixedDelayString = "${clipaclip.cleanup.interval-ms:3600000}")
    public void cleanupExpiredJobs() throws IOException {
        int removed = jobService.cleanExpiredJobs(Duration.ofHours(retentionHours));
        int abandoned = uploadService.cleanAbandoned(Duration.ofHours(retentionHours));
        if (removed + abandoned > 0) {
            LOGGER.info(
                    "Removed {} expired clipAclip job folder(s) and {} abandoned upload(s).",
                    removed,
                    abandoned);
        }
    }
}
