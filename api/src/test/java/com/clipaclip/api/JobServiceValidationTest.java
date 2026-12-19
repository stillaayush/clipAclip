package com.clipaclip.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.zip.ZipInputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.web.MockMultipartFile;

class JobServiceValidationTest {
    @TempDir
    Path tempDirectory;

    private final JobService jobService = new JobService(new ObjectMapper(), Runnable::run);

    @Test
    void rejectsUnsupportedVideoExtensionsBeforeCreatingAJob() {
        MockMultipartFile video =
                new MockMultipartFile("file", "recording.avi", "video/avi", new byte[] {1});

        assertThrows(IllegalArgumentException.class, () -> createJob(video, null, null));
    }

    @Test
    void rejectsNonFontFilesAndMalformedManualTimestamps() {
        MockMultipartFile video =
                new MockMultipartFile("file", "recording.mp4", "video/mp4", new byte[] {1});
        MockMultipartFile font =
                new MockMultipartFile("captionFont", "font.woff2", "font/woff2", new byte[] {1});

        assertThrows(IllegalArgumentException.class, () -> createJob(video, font, null));
        assertThrows(
                IllegalArgumentException.class,
                () -> createJob(video, null, "00:60 15"));
    }

    @Test
    void jobResponseIncludesConfiguredExpiryAndQueuedStage() throws Exception {
        JobService queuedService = new JobService(new ObjectMapper(), task -> {});
        MockMultipartFile video =
                new MockMultipartFile("file", "recording.mp4", "video/mp4", new byte[] {1});
        Instant before = Instant.now();
        JobService.JobResponse response = queuedService.createJob(
                video, null, "vertical", 30, 2, null, false, false, 52,
                "#FFFFFF", "#9AF25C", "Off", false, null);
        try {
            assertEquals("QUEUED", response.stage());
            assertNotNull(response.expiresAt());
            assertTrue(response.expiresAt().isAfter(before.plus(Duration.ofHours(71))));
            assertTrue(response.expiresAt().isBefore(before.plus(Duration.ofHours(73))));
        } finally {
            deleteJobFolder(response.jobId());
        }
    }

    @Test
    void writesClipFilesIntoAZipArchive() throws Exception {
        Path clip = tempDirectory.resolve("kept.mp4");
        Files.writeString(clip, "clip-bytes");
        ByteArrayOutputStream archiveBytes = new ByteArrayOutputStream();

        jobService.writeClipsZip(List.of(clip), archiveBytes);

        try (ZipInputStream archive =
                new ZipInputStream(new ByteArrayInputStream(archiveBytes.toByteArray()))) {
            assertEquals("clip-01-kept.mp4", archive.getNextEntry().getName());
            assertEquals("clip-bytes", new String(archive.readAllBytes()));
        }
    }

    private JobService.JobResponse createJob(
            MockMultipartFile video, MockMultipartFile font, String manualTimes) throws Exception {
        return jobService.createJob(
                video, font, "vertical", 30, 2, null, false, false, 52,
                "#FFFFFF", "#9AF25C", "Off", false, manualTimes);
    }

    private static void deleteJobFolder(String jobId) throws IOException {
        Path root = Path.of("").toAbsolutePath().normalize();
        while (root != null
                && !Files.isRegularFile(root.resolve(Path.of("worker", "pipeline.py")))) {
            root = root.getParent();
        }
        if (root == null) {
            return;
        }
        Path directory = root.resolve("uploads").resolve(jobId);
        if (Files.exists(directory)) {
            try (var paths = Files.walk(directory)) {
                for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
                    Files.deleteIfExists(path);
                }
            }
        }
    }
}
