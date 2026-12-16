package com.clipaclip.api;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import org.junit.jupiter.api.Test;

class ApiRateLimiterTest {
    @Test
    void allowsOnlyTheConfiguredNumberOfRequestsInAWindow() {
        ApiRateLimiter limiter = new ApiRateLimiter();

        assertTrue(limiter.allow("client", 2, Duration.ofMinutes(1)));
        assertTrue(limiter.allow("client", 2, Duration.ofMinutes(1)));
        assertFalse(limiter.allow("client", 2, Duration.ofMinutes(1)));
    }
}
