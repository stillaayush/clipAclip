package com.clipaclip.api;

import java.time.Duration;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import org.springframework.stereotype.Component;

@Component
public class ApiRateLimiter {
    private final ConcurrentMap<String, Window> windows = new ConcurrentHashMap<>();

    public boolean allow(String key, int limit, Duration duration) {
        long now = System.nanoTime();
        long windowNanos = duration.toNanos();
        Window window = windows.compute(key, (ignored, current) -> {
            if (current == null || now - current.startedAt >= windowNanos) {
                return new Window(now, 1);
            }
            return new Window(current.startedAt, current.count + 1);
        });
        if (windows.size() > 10_000) {
            windows.entrySet().removeIf(entry -> now - entry.getValue().startedAt >= windowNanos);
        }
        return window.count <= limit;
    }

    private record Window(long startedAt, int count) {}
}
