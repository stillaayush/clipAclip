package com.clipaclip.api;

import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class HealthController {
    private final JobService jobService;

    public HealthController(JobService jobService) {
        this.jobService = jobService;
    }

    @GetMapping("/api/health")
    public Map<String, Object> health() {
        return jobService.health();
    }
}
