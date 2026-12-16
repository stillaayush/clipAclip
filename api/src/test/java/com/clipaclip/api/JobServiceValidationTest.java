package com.clipaclip.api;

import static org.junit.jupiter.api.Assertions.assertThrows;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;

class JobServiceValidationTest {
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

    private JobService.JobResponse createJob(
            MockMultipartFile video, MockMultipartFile font, String manualTimes) throws Exception {
        return jobService.createJob(
                video, font, "vertical", 30, 2, null, false, false, 52,
                "#FFFFFF", "#9AF25C", "Off", false, manualTimes);
    }
}
