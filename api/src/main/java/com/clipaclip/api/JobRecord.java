package com.clipaclip.api;

import java.time.Instant;
import java.util.List;
import java.util.Map;

public record JobRecord(
        String jobId,
        String videoPath,
        String outputDirectory,
        Settings settings,
        Instant createdAt,
        Instant updatedAt,
        Instant expiresAt,
        String status,
        String stage,
        String error,
        List<Map<String, Object>> clips,
        Map<Integer, Review> reviews,
        String ownerLabel,
        String audioWarning) {

    public record Settings(
            String shape,
            int length,
            int top,
            String facecam,
            boolean autoFacecam,
            boolean captions,
            int captionSize,
            String captionColor,
            String captionHighlightColor,
            String captionFont,
            String audioPreset,
            boolean normalizeAudio,
            String manualTimes) {}

    public record Review(boolean kept, String note) {}
}
